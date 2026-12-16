package com.northcity.dialog.session

import com.northcity.dialog.compat.PlatformHooks
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.render.MoneyHudRenderer
import com.northcity.dialog.theme.FreezeMode
import com.northcity.dialog.util.SafeStorage
import io.papermc.paper.event.player.AsyncChatEvent
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityPickupItemEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerItemHeldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import org.bukkit.event.player.PlayerToggleSneakEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.scheduler.BukkitTask
import java.io.File
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private data class DialogHotbarStash(
    val originalHeldSlot: Int,
    val slotItems: Map<Int, ItemStack?> // Slots 3, 4, 5 (Left-of-Center, Center, Right-of-Center)
)

object DialogManager : Listener {
    private val CENTER_SLOTS = listOf(3, 4, 5)
    private const val CENTER_LOCKED_SLOT = 4

    private val sessions = ConcurrentHashMap<UUID, DialogSession>()
    private val hotbarStashes = ConcurrentHashMap<UUID, DialogHotbarStash>()
    private val slownessApplied = ConcurrentHashMap.newKeySet<UUID>()

    private lateinit var recoveryFile: File
    private var tickTask: BukkitTask? = null
    private var moneyTickCounter: Int = 0

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.recoveryFile = File(plugin.dataFolder, "dialog_stash_recovery.yml")
        Bukkit.getPluginManager().registerEvents(this, plugin)

        for (player in Bukkit.getOnlinePlayers()) {
            recoverStashedHotbarIfNeeded(player)
            MoneyEffectManager.seedPlayer(player)
        }

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            for (session in sessions.values.toList()) {
                session.tick()
            }

            val dirtyMoneyPlayers = MoneyEffectManager.tickAndPoll()
            for (uuid in dirtyMoneyPlayers) {
                val player = Bukkit.getPlayer(uuid) ?: continue
                if (com.northcity.dialog.steal.StealManager.isStealing(uuid) || com.northcity.dialog.phone.AerialMapManager.isInAerialMap(uuid)) continue
                val activeSession = sessions[uuid]
                if (activeSession != null) {
                    activeSession.forceRefresh()
                } else if (!isBedrockSkipped(player)) {
                    player.sendActionBar(MoneyHudRenderer.composeFor(player))
                }
            }

            moneyTickCounter++
            if (moneyTickCounter >= 18) {
                moneyTickCounter = 0
                refreshIdleMoneyHuds(skipUuids = dirtyMoneyPlayers)
            }
        }, 1L, 1L)
    }

    fun refreshIdleMoneyHuds(skipUuids: Set<UUID> = emptySet()) {
        val cfg = DialogConfig.moneyHud
        if (!cfg.enabled) return
        for (player in Bukkit.getOnlinePlayers()) {
            if (player.uniqueId in skipUuids) continue
            if (sessions.containsKey(player.uniqueId) ||
                com.northcity.dialog.steal.StealManager.isStealing(player.uniqueId) ||
                com.northcity.dialog.phone.AerialMapManager.isInAerialMap(player.uniqueId)
            ) continue
            if (isBedrockSkipped(player)) continue
            player.sendActionBar(MoneyHudRenderer.composeFor(player))
        }
    }

    fun refreshPlayerNow(player: Player) {
        if (com.northcity.dialog.phone.AerialMapManager.isInAerialMap(player.uniqueId)) return
        val activeSession = sessions[player.uniqueId]
        if (activeSession != null) {
            activeSession.forceRefresh()
        } else if (DialogConfig.moneyHud.enabled && !isBedrockSkipped(player)) {
            player.sendActionBar(MoneyHudRenderer.composeFor(player))
        }
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        MoneyEffectManager.clearAll()
        for ((uuid, session) in sessions.toMap()) {
            session.clearHud()
            Bukkit.getPlayer(uuid)?.let { p ->
                restoreCenterHotbar(p)
                removeSlownessIfApplied(p)
            }
        }
        // Extra safety pass in case any stash remained without a session
        for (uuid in hotbarStashes.keys.toList()) {
            Bukkit.getPlayer(uuid)?.let { restoreCenterHotbar(it) }
        }
        for (player in Bukkit.getOnlinePlayers()) {
            player.sendActionBar(Component.empty())
        }
        sessions.clear()
        hotbarStashes.clear()
        slownessApplied.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun start(session: DialogSession) {
        val player = session.player
        val uuid = player.uniqueId
        val previous = sessions.put(uuid, session)
        if (previous != null && previous !== session) {
            removeSlownessIfApplied(player)
        }
        stashCenterHotbar(player)
        applyFreezeEffect(player, session.theme.freezeMode)
        session.startDisplay()
    }

    fun end(playerId: UUID, expectedSession: DialogSession? = null, clearVisuals: Boolean = true) {
        val current = sessions[playerId] ?: return
        if (expectedSession != null && current !== expectedSession) return

        if (sessions.remove(playerId, current)) {
            Bukkit.getPlayer(playerId)?.let { p ->
                restoreCenterHotbar(p)
                removeSlownessIfApplied(p)
            }
            if (clearVisuals) current.clearHud()
        }
    }

    fun activeCount(): Int = sessions.size

    fun get(playerId: UUID): DialogSession? = sessions[playerId]

    // ==========================================================
    // Glitch-Proof Center-3 Hotbar Stash (Slots 3, 4, 5) + Crash Recovery
    // ==========================================================
    private fun stashCenterHotbar(player: Player) {
        val uuid = player.uniqueId
        // Never overwrite an already-active stash (protects chained multi-page dialogues!)
        if (hotbarStashes.containsKey(uuid)) {
            if (player.inventory.heldItemSlot != CENTER_LOCKED_SLOT) {
                player.inventory.heldItemSlot = CENTER_LOCKED_SLOT
            }
            return
        }

        val inv = player.inventory
        val origHeld = inv.heldItemSlot
        val captured = LinkedHashMap<Int, ItemStack?>()
        for (slot in CENTER_SLOTS) {
            val item = inv.getItem(slot)
            captured[slot] = if (item != null && !item.type.isAir) item.clone() else null
        }

        val stash = DialogHotbarStash(origHeld, captured)
        hotbarStashes[uuid] = stash

        // Persist Base64 recovery snapshot BEFORE clearing slots (zero item loss even on hard crash!)
        saveStashBackup(uuid, stash)

        for (slot in CENTER_SLOTS) {
            inv.setItem(slot, null)
        }
        inv.heldItemSlot = CENTER_LOCKED_SLOT
    }

    private fun restoreCenterHotbar(player: Player) {
        val uuid = player.uniqueId
        val stash = hotbarStashes.remove(uuid) ?: return
        val inv = player.inventory

        for (slot in CENTER_SLOTS) {
            val savedItem = stash.slotItems[slot] ?: continue
            val current = inv.getItem(slot)
            if (current == null || current.type.isAir) {
                inv.setItem(slot, savedItem)
            } else {
                // Slot somehow occupied by another plugin -> return safely without overwriting!
                val leftovers = inv.addItem(savedItem)
                for (extra in leftovers.values) {
                    player.world.dropItemNaturally(player.location, extra)
                }
            }
        }
        inv.heldItemSlot = stash.originalHeldSlot.coerceIn(0, 8)
        clearStashBackup(uuid)
    }

    private fun saveStashBackup(uuid: UUID, stash: DialogHotbarStash) {
        if (!::recoveryFile.isInitialized) return
        val yaml = SafeStorage.loadYaml(recoveryFile)
        val base = "stashes.$uuid"
        yaml.set("$base.held", stash.originalHeldSlot)
        for (slot in CENTER_SLOTS) {
            val item = stash.slotItems[slot]
            if (item != null && !item.type.isAir) {
                val b64 = runCatching { Base64.getEncoder().encodeToString(item.serializeAsBytes()) }.getOrNull()
                yaml.set("$base.s$slot", b64)
            } else {
                yaml.set("$base.s$slot", null)
            }
        }
        SafeStorage.saveYamlAsync(recoveryFile, yaml)
    }

    private fun clearStashBackup(uuid: UUID) {
        if (!::recoveryFile.isInitialized) return
        val yaml = SafeStorage.loadYaml(recoveryFile)
        if (!yaml.contains("stashes.$uuid")) return
        yaml.set("stashes.$uuid", null)
        SafeStorage.saveYamlAsync(recoveryFile, yaml)
    }

    private fun recoverStashedHotbarIfNeeded(player: Player) {
        if (!::recoveryFile.isInitialized) return
        val uuid = player.uniqueId
        val yaml = SafeStorage.loadYaml(recoveryFile)
        val sec = yaml.getConfigurationSection("stashes.$uuid") ?: return

        val inv = player.inventory
        val origHeld = sec.getInt("held", 0).coerceIn(0, 8)
        for (slot in CENTER_SLOTS) {
            val b64 = sec.getString("s$slot") ?: continue
            val restored = runCatching {
                ItemStack.deserializeBytes(Base64.getDecoder().decode(b64))
            }.getOrNull() ?: continue
            val existing = inv.getItem(slot)
            if (existing == null || existing.type.isAir) {
                inv.setItem(slot, restored)
            } else {
                val leftovers = inv.addItem(restored)
                for (extra in leftovers.values) {
                    player.world.dropItemNaturally(player.location, extra)
                }
            }
        }
        inv.heldItemSlot = origHeld
        clearStashBackup(uuid)
    }

    private fun isBedrockSkipped(player: Player): Boolean =
        DialogConfig.baseTheme.bedrockFallback && PlatformHooks.isBedrockPlayer(player)

    private fun applyFreezeEffect(player: Player, mode: FreezeMode) {
        if (mode == FreezeMode.SLOWNESS) {
            slownessApplied.add(player.uniqueId)
            player.addPotionEffect(
                PotionEffect(PotionEffectType.SLOWNESS, 20 * 600, 10, false, false, false)
            )
        }
    }

    private fun removeSlownessIfApplied(player: Player) {
        if (slownessApplied.remove(player.uniqueId)) {
            player.removePotionEffect(PotionEffectType.SLOWNESS)
        }
    }

    // ==========================================================
    // Event Guards (Zero Dupes / Zero Item Interference During Dialogue)
    // ==========================================================
    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        val player = event.player
        recoverStashedHotbarIfNeeded(player)
        MoneyEffectManager.seedPlayer(player)
        if (!DialogConfig.moneyHud.enabled || isBedrockSkipped(player)) return
        player.sendActionBar(MoneyHudRenderer.composeFor(player))
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onSwapHand(event: PlayerSwapHandItemsEvent) {
        val session = sessions[event.player.uniqueId] ?: return
        event.isCancelled = true
        session.handleConfirmOrSkip()
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onHotbarChange(event: PlayerItemHeldEvent) {
        val session = sessions[event.player.uniqueId] ?: return
        // Always cancel hotbar switching while in dialogue so player stays on empty center slot 4!
        event.isCancelled = true
        if (!session.isTypingComplete || session.options.isEmpty()) return

        val prev = event.previousSlot
        val next = event.newSlot
        val diff = next - prev

        when {
            diff == 1 || diff == -8 -> session.handleScroll(+1)
            diff == -1 || diff == 8 -> session.handleScroll(-1)
            else -> session.handleDirectSlot(next)
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onSneak(event: PlayerToggleSneakEvent) {
        val session = sessions[event.player.uniqueId] ?: return
        if (event.isSneaking && session.theme.allowSneakExit) {
            session.cancel()
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onMove(event: PlayerMoveEvent) {
        val session = sessions[event.player.uniqueId] ?: return
        if (session.theme.freezeMode != FreezeMode.POSITION) return
        val from = event.from
        val to = event.to
        if (from.x != to.x || from.z != to.z) {
            event.to = Location(from.world, from.x, to.y, from.z, to.yaw, to.pitch)
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onInventoryClickInDialog(event: InventoryClickEvent) {
        val player = event.whoClicked as? Player ?: return
        if (sessions.containsKey(player.uniqueId) || hotbarStashes.containsKey(player.uniqueId)) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onInventoryDragInDialog(event: InventoryDragEvent) {
        val player = event.whoClicked as? Player ?: return
        if (sessions.containsKey(player.uniqueId) || hotbarStashes.containsKey(player.uniqueId)) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onDropInDialog(event: PlayerDropItemEvent) {
        if (sessions.containsKey(event.player.uniqueId) || hotbarStashes.containsKey(event.player.uniqueId)) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onPickupInDialog(event: EntityPickupItemEvent) {
        val player = event.entity as? Player ?: return
        if (sessions.containsKey(player.uniqueId) || hotbarStashes.containsKey(player.uniqueId)) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onInteractInDialog(event: PlayerInteractEvent) {
        if (sessions.containsKey(event.player.uniqueId)) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onDeathInDialog(event: PlayerDeathEvent) {
        val player = event.entity
        val uuid = player.uniqueId
        if (sessions.containsKey(uuid) || hotbarStashes.containsKey(uuid)) {
            sessions.remove(uuid)?.clearHud()
            // Restore stashed slots BEFORE death drops are computed (zero dupes, zero lost items!)
            restoreCenterHotbar(player)
            removeSlownessIfApplied(player)
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onChat(event: AsyncChatEvent) {
        event.viewers().removeIf { audience ->
            val uuid = (audience as? Player)?.uniqueId
            val session = uuid?.let { sessions[it] }
            session != null && session.theme.hideChat
        }
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val player = event.player
        val uuid = player.uniqueId
        sessions.remove(uuid)
        restoreCenterHotbar(player)
        MoneyEffectManager.removePlayer(uuid)
        removeSlownessIfApplied(player)
    }
}
