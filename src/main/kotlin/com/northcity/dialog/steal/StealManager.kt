package com.northcity.dialog.steal

import com.destroystokyo.paper.event.player.PlayerJumpEvent
import com.northcity.dialog.compat.PlatformHooks
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.npc.NpcLifeManager
import com.northcity.dialog.police.PoliceWantedManager
import com.northcity.dialog.police.WantedPhase
import com.northcity.dialog.render.StealHudRenderer
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.MoneyEffectManager
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.entity.Display
import org.bukkit.entity.EntityType
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.entity.Villager
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.util.Random
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

enum class StealDifficulty(
    val label: String,
    val color: TextColor,
    val greenGlyph: Char,
    val greenWidthPx: Int,
    val speedPxPerTick: Double
) {
    COMMON("Common", TextColor.color(0xA8B5C8), '\uE071', 28, 3.8),
    UNCOMMON("Uncommon", TextColor.color(0x5BFF82), '\uE072', 20, 4.9),
    RARE("Rare", TextColor.color(0x56B4FF), '\uE073', 13, 6.1),
    EPIC("High Value", TextColor.color(0xFCC860), '\uE074', 8, 7.4)
}

data class PocketLootItem(
    val displayName: String,
    val material: Material,
    val difficulty: StealDifficulty,
    val cashValue: Double = 0.0,
    val amount: Int = 1,
    val isPolicePistol: Boolean = false,
    val isPoliceAmmo: Boolean = false,
    val customModelData: Int? = null,
    val customLore: List<String> = emptyList(),
    val pluginGiveCommand: String = ""
) {
    fun toMenuItemStack(): ItemStack {
        val stack = ItemStack(material, amount)
        stack.editMeta { meta ->
            meta.displayName(Component.text(displayName, difficulty.color, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            if (customModelData != null) {
                @Suppress("DEPRECATION")
                meta.setCustomModelData(customModelData)
            }
            val lore = mutableListOf<Component>()
            lore.add(Component.text("Tier: ${difficulty.label}", difficulty.color).decoration(TextDecoration.ITALIC, false))
            for (line in customLore) {
                lore.add(Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false))
            }
            if (cashValue > 0.0) {
                lore.add(Component.text("Cash Value: $${cashValue.toInt()}", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false))
            }
            if (isPolicePistol) {
                lore.add(Component.text("Police Sidearm (Weapon Plugin Slot)", TextColor.color(0x56B4FF)).decoration(TextDecoration.ITALIC, false))
            } else if (isPoliceAmmo) {
                lore.add(Component.text("Police Ammo Mag (Weapon Plugin Slot)", TextColor.color(0x56B4FF)).decoration(TextDecoration.ITALIC, false))
            }
            lore.add(Component.empty())
            lore.add(Component.text("Click to attempt pickpocket!", TextColor.color(0xFCC860)).decoration(TextDecoration.ITALIC, false))
            meta.lore(lore)
        }
        return stack
    }

    fun toRewardItemStack(): ItemStack {
        val stack = ItemStack(material, amount)
        stack.editMeta { meta ->
            meta.displayName(Component.text(displayName, difficulty.color).decoration(TextDecoration.ITALIC, false))
            if (customModelData != null) {
                @Suppress("DEPRECATION")
                meta.setCustomModelData(customModelData)
            }
            if (customLore.isNotEmpty()) {
                meta.lore(customLore.map { Component.text(it, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false) })
            } else if (isPolicePistol || isPoliceAmmo) {
                meta.lore(
                    listOf(
                        Component.text("Ready for Weapons Plugin hook in config.yml", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false)
                    )
                )
            }
        }
        return stack
    }
}

class NpcPocketHolder(
    val playerUuid: UUID,
    val npcUuid: UUID,
    val npcName: String,
    val dayKey: Long
) : InventoryHolder {
    lateinit var inv: Inventory
    override fun getInventory(): Inventory = inv
}

private data class StealAttempt(
    val player: Player,
    val npcUuid: UUID,
    val npcName: String,
    val dayKey: Long,
    val slotIndex: Int,
    val loot: PocketLootItem,
    val greenStartPx: Int,
    var cursorPos: Double = 2.0,
    var direction: Double = 1.0,
    var ticksElapsed: Int = 0
)

private data class ActivePrompt(
    val npcUuid: UUID,
    val display: TextDisplay
)

private data class PoliceCallEventState(
    val npcUuid: UUID,
    val targetPlayerUuid: UUID,
    val display: TextDisplay,
    val totalTicks: Int,
    var remainingTicks: Int
)

private data class KnifeAssaultState(
    val npcUuid: UUID,
    val targetPlayerUuid: UUID,
    var remainingTicks: Int,
    var attackCooldown: Int = 0
)

object StealManager : Listener {
    private val dailyPockets = ConcurrentHashMap<String, Array<PocketLootItem?>>()
    private val activePrompts = ConcurrentHashMap<UUID, ActivePrompt>()
    private val activeAttempts = ConcurrentHashMap<UUID, StealAttempt>()
    private val activePoliceCalls = ConcurrentHashMap<UUID, PoliceCallEventState>()
    private val activeKnifeAssaults = ConcurrentHashMap<UUID, KnifeAssaultState>()

    private lateinit var plugin: Plugin
    lateinit var stealableKey: NamespacedKey
        private set

    private var tickTask: BukkitTask? = null
    private var promptTickCounter: Int = 0

    @Volatile
    private var registered = false

    private val CITIZEN_LOOT_POOL = listOf(
        PocketLootItem("Loose Change ($20)", Material.PAPER, StealDifficulty.COMMON, cashValue = 20.0),
        PocketLootItem("Crumpled Bills ($45)", Material.PAPER, StealDifficulty.COMMON, cashValue = 45.0),
        PocketLootItem("Energy Drink", Material.POTION, StealDifficulty.COMMON),
        PocketLootItem("Bandage Roll", Material.WHITE_WOOL, StealDifficulty.COMMON),
        PocketLootItem("Pocket Lighter", Material.FLINT_AND_STEEL, StealDifficulty.COMMON),
        PocketLootItem("Cash Stack ($90)", Material.EMERALD, StealDifficulty.UNCOMMON, cashValue = 90.0),
        PocketLootItem("Clinic Medkit", Material.GOLDEN_APPLE, StealDifficulty.UNCOMMON),
        PocketLootItem("Burner Phone", Material.IRON_INGOT, StealDifficulty.UNCOMMON),
        PocketLootItem("Cash Bundle ($160)", Material.EMERALD, StealDifficulty.RARE, cashValue = 160.0),
        PocketLootItem("Sewer Service Key", Material.TRIPWIRE_HOOK, StealDifficulty.RARE),
        PocketLootItem("Gold Watch", Material.CLOCK, StealDifficulty.RARE),
        PocketLootItem("Thick Cash Wad ($280)", Material.GOLD_INGOT, StealDifficulty.EPIC, cashValue = 280.0),
        PocketLootItem("Master Access Card", Material.AMETHYST_SHARD, StealDifficulty.EPIC)
    )

    private val COP_EXTRA_POOL = listOf(
        PocketLootItem("Police Radio", Material.COMPASS, StealDifficulty.UNCOMMON),
        PocketLootItem("Handcuff Key", Material.TRIPWIRE_HOOK, StealDifficulty.RARE),
        PocketLootItem("Officer Cash ($65)", Material.PAPER, StealDifficulty.COMMON, cashValue = 65.0),
        PocketLootItem("Tactical Flashlight", Material.SPYGLASS, StealDifficulty.COMMON)
    )

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.stealableKey = NamespacedKey(plugin, "npc_stealable")
        Bukkit.getPluginManager().registerEvents(this, plugin)

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickStealAttempts()
            tickPoliceCalls()
            tickKnifeAssaults()

            promptTickCounter++
            if (promptTickCounter >= 3) {
                promptTickCounter = 0
                tickBehindPrompts()
            }
        }, 1L, 1L)
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        activePrompts.values.forEach { runCatching { it.display.remove() } }
        activePrompts.clear()
        activePoliceCalls.values.forEach { runCatching { it.display.remove() } }
        activePoliceCalls.clear()
        activeKnifeAssaults.clear()
        activeAttempts.clear()
        dailyPockets.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun clearStaleDays(currentDay: Long) {
        dailyPockets.keys.removeIf { !it.startsWith("$currentDay:") }
    }

    fun isStealing(uuid: UUID): Boolean = activeAttempts.containsKey(uuid)

    fun isNpcBusy(npcUuid: UUID): Boolean =
        activePoliceCalls.containsKey(npcUuid) || activeKnifeAssaults.containsKey(npcUuid)

    // Both Citizens AND Police Officers are stealable full NPCs!
    fun isStealableNpc(entity: LivingEntity): Boolean {
        if (entity is Player || entity.isDead) return false
        if (com.northcity.dialog.shop.ShopManager.isShopNpc(entity)) return false
        if (com.northcity.dialog.sales.DealerManager.isDealerNpc(entity)) return false
        if (com.northcity.dialog.phone.SupplierManager.isMeetupSupplierNpc(entity)) return false
        if (com.northcity.dialog.phone.CustomerOrderManager.isOrderNpc(entity)) return false
        if (entity.persistentDataContainer.has(stealableKey, PersistentDataType.BYTE)) return true
        if (PoliceWantedManager.isCop(entity)) return true
        if (entity.hasMetadata("NPC")) return true
        return entity is Villager
    }

    fun spawnTestCitizen(location: Location, name: String = "North City Citizen", jobId: String = "citizen"): LivingEntity {
        val npc = location.world.spawnEntity(location, EntityType.VILLAGER) as Villager
        npc.profession = Villager.Profession.NONE
        npc.customName(Component.text(name, TextColor.color(0xFCC860)))
        npc.isCustomNameVisible = true
        npc.isPersistent = true
        npc.removeWhenFarAway = false
        npc.persistentDataContainer.set(stealableKey, PersistentDataType.BYTE, 1.toByte())
        npc.persistentDataContainer.set(NpcLifeManager.jobIdKey, PersistentDataType.STRING, jobId.lowercase())
        return npc
    }

    private fun isBehindNpc(player: Player, npc: LivingEntity, maxDist: Double): Boolean {
        if (player.world != npc.world) return false
        val pLoc = player.location
        val nLoc = npc.location
        if (pLoc.distanceSquared(nLoc) > maxDist * maxDist) return false

        val npcForward = nLoc.direction.clone().setY(0.0)
        if (npcForward.lengthSquared() < 0.0001) return true
        npcForward.normalize()

        val toPlayer = pLoc.toVector().subtract(nLoc.toVector()).setY(0.0)
        if (toPlayer.lengthSquared() < 0.0001) return true
        toPlayer.normalize()

        return npcForward.dot(toPlayer) < -0.15
    }

    private fun findBestBehindNpc(player: Player): LivingEntity? {
        val dist = DialogConfig.steal.behindDistance
        var best: LivingEntity? = null
        var bestDistSq = Double.MAX_VALUE

        for (ent in player.getNearbyEntities(dist, 2.0, dist)) {
            val living = ent as? LivingEntity ?: continue
            if (!isStealableNpc(living)) continue
            if (isNpcBusy(living.uniqueId)) continue
            if (!isBehindNpc(player, living, dist)) continue

            val dSq = player.location.distanceSquared(living.location)
            if (dSq < bestDistSq) {
                bestDistSq = dSq
                best = living
            }
        }
        return best
    }

    private fun tickBehindPrompts() {
        val cfg = DialogConfig.steal
        if (!cfg.enabled) {
            activePrompts.values.forEach { runCatching { it.display.remove() } }
            activePrompts.clear()
            return
        }

        for (player in Bukkit.getOnlinePlayers()) {
            val uuid = player.uniqueId
            val existing = activePrompts[uuid]

            if (!player.isSneaking || isStealing(uuid) || DialogManager.get(uuid) != null || player.openInventory.topInventory.holder is NpcPocketHolder) {
                if (existing != null) {
                    runCatching { existing.display.remove() }
                    activePrompts.remove(uuid)
                }
                continue
            }

            val target = findBestBehindNpc(player)
            if (target == null) {
                if (existing != null) {
                    runCatching { existing.display.remove() }
                    activePrompts.remove(uuid)
                }
                continue
            }

            val backDir = target.location.direction.clone().setY(0.0)
            if (backDir.lengthSquared() > 0.001) backDir.normalize()
            val holoLoc = target.location.clone()
                .subtract(backDir.multiply(0.55))
                .add(0.0, 1.45, 0.0)

            val isCop = PoliceWantedManager.isCop(target)
            val labelCol = if (isCop) TextColor.color(0x56B4FF) else TextColor.color(0xFCC860)

            if (existing != null && existing.npcUuid == target.uniqueId && existing.display.isValid) {
                existing.display.teleport(holoLoc)
            } else {
                existing?.let { runCatching { it.display.remove() } }
                val disp = target.world.spawn(holoLoc, TextDisplay::class.java) { td ->
                    td.isVisibleByDefault = false
                    td.billboard = Display.Billboard.CENTER
                    td.isShadowed = true
                    td.backgroundColor = Color.fromARGB(175, 12, 15, 22)
                    td.text(
                        Component.text("[SHIFT + RIGHT CLICK] ", labelCol, TextDecoration.BOLD)
                            .append(Component.text("STEAL", NamedTextColor.WHITE, TextDecoration.BOLD))
                    )
                }
                player.showEntity(plugin, disp)
                activePrompts[uuid] = ActivePrompt(target.uniqueId, disp)
            }
        }
    }

    private fun pocketKey(day: Long, playerUuid: UUID, npcUuid: UUID): String = "$day:$playerUuid:$npcUuid"

    private fun getOrGenerateDailyPockets(player: Player, npc: LivingEntity, day: Long): Array<PocketLootItem?> {
        val key = pocketKey(day, player.uniqueId, npc.uniqueId)
        val pockets = dailyPockets.computeIfAbsent(key) {
            if (dailyPockets.size > 2000) clearStaleDays(day)
            val seed = day * 31L + player.uniqueId.mostSignificantBits xor npc.uniqueId.leastSignificantBits
            val rng = Random(seed)
            val jobId = NpcLifeManager.getJobId(npc)
            val disarmed = PoliceWantedManager.isCop(npc) && NpcLifeManager.isCopDisarmed(npc)
            com.northcity.dialog.jobs.JobRegistry.generatePocketSlots(jobId, disarmed, rng)
        }

        // Dynamic safety check: if this cop was disarmed after pockets were cached, ensure pistol is removed!
        if (PoliceWantedManager.isCop(npc) && NpcLifeManager.isCopDisarmed(npc)) {
            for (i in 0 until 5) {
                if (pockets[i]?.isPolicePistol == true) {
                    pockets[i] = null
                }
            }
        }
        return pockets
    }

    private fun pickWeightedCitizenLoot(rng: Random): PocketLootItem {
        val roll = rng.nextDouble()
        val tier = when {
            roll < 0.48 -> StealDifficulty.COMMON
            roll < 0.78 -> StealDifficulty.UNCOMMON
            roll < 0.94 -> StealDifficulty.RARE
            else -> StealDifficulty.EPIC
        }
        val pool = CITIZEN_LOOT_POOL.filter { it.difficulty == tier }
        return pool[rng.nextInt(pool.size)]
    }

    private fun openNpcPockets(player: Player, npc: LivingEntity, day: Long) {
        activePrompts.remove(player.uniqueId)?.let { runCatching { it.display.remove() } }

        val npcName = npc.customName()?.let {
            net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(it)
        } ?: "Citizen"

        val pockets = getOrGenerateDailyPockets(player, npc, day)
        val holder = NpcPocketHolder(player.uniqueId, npc.uniqueId, npcName, day)
        val titleCol = if (PoliceWantedManager.isCop(npc)) TextColor.color(0x56B4FF) else TextColor.color(0xFCC860)
        val inv = Bukkit.createInventory(
            holder,
            InventoryType.HOPPER,
            Component.text("$npcName's Bag", titleCol)
        )
        holder.inv = inv

        for (i in 0 until 5) {
            val loot = pockets[i]
            if (loot != null) {
                inv.setItem(i, loot.toMenuItemStack())
            }
        }
        player.openInventory(inv)
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onInteractNpc(event: PlayerInteractEntityEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        if (!DialogConfig.steal.enabled) return
        val player = event.player
        if (!player.isSneaking || isStealing(player.uniqueId)) return

        val npc = event.rightClicked as? LivingEntity ?: return
        if (!isStealableNpc(npc)) return
        if (isNpcBusy(npc.uniqueId)) return
        if (!isBehindNpc(player, npc, DialogConfig.steal.behindDistance + 0.4)) return

        event.isCancelled = true
        val day = player.world.fullTime / 24_000L
        openNpcPockets(player, npc, day)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onHopperClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? NpcPocketHolder ?: return
        val player = event.whoClicked as? Player ?: return
        event.isCancelled = true

        if (event.clickedInventory != event.view.topInventory) return
        val slot = event.slot
        if (slot !in 0..4) return

        val key = pocketKey(holder.dayKey, player.uniqueId, holder.npcUuid)
        val pockets = dailyPockets[key] ?: return
        val loot = pockets[slot] ?: return

        player.closeInventory()
        startStealAttempt(player, holder.npcUuid, holder.npcName, holder.dayKey, slot, loot)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onHopperDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is NpcPocketHolder) {
            event.isCancelled = true
        }
    }

    private fun startStealAttempt(
        player: Player,
        npcUuid: UUID,
        npcName: String,
        dayKey: Long,
        slotIndex: Int,
        loot: PocketLootItem
    ) {
        val greenW = loot.difficulty.greenWidthPx
        val rng = Random()
        val margin = 14
        val maxStart = (StealHudRenderer.TRACK_WIDTH - greenW - margin).coerceAtLeast(margin)
        val greenStart = margin + rng.nextInt((maxStart - margin).coerceAtLeast(1))

        val attempt = StealAttempt(
            player = player,
            npcUuid = npcUuid,
            npcName = npcName,
            dayKey = dayKey,
            slotIndex = slotIndex,
            loot = loot,
            greenStartPx = greenStart,
            cursorPos = 2.0,
            direction = 1.0
        )
        activeAttempts[player.uniqueId] = attempt
        renderAttempt(attempt)
    }

    private fun tickStealAttempts() {
        val timeout = DialogConfig.steal.timeoutTicks
        for (attempt in activeAttempts.values.toList()) {
            val player = attempt.player
            if (!player.isOnline || player.isDead) {
                activeAttempts.remove(player.uniqueId)
                continue
            }

            attempt.ticksElapsed++
            if (attempt.ticksElapsed >= timeout) {
                activeAttempts.remove(player.uniqueId)
                handleStealFail(attempt)
                continue
            }

            val speed = attempt.loot.difficulty.speedPxPerTick
            attempt.cursorPos += speed * attempt.direction
            val maxPx = (StealHudRenderer.TRACK_WIDTH - 2).toDouble()
            if (attempt.cursorPos >= maxPx) {
                attempt.cursorPos = maxPx
                attempt.direction = -1.0
            } else if (attempt.cursorPos <= 1.0) {
                attempt.cursorPos = 1.0
                attempt.direction = 1.0
            }

            renderAttempt(attempt)
        }
    }

    private fun renderAttempt(attempt: StealAttempt) {
        val player = attempt.player
        if (DialogConfig.baseTheme.bedrockFallback && PlatformHooks.isBedrockPlayer(player)) {
            val pos = attempt.cursorPos.roundToInt()
            val hit = pos in attempt.greenStartPx..(attempt.greenStartPx + attempt.loot.difficulty.greenWidthPx)
            val col = if (hit) NamedTextColor.GREEN else NamedTextColor.RED
            player.sendActionBar(Component.text("[JUMP/SPACE] STEAL ${attempt.loot.displayName} ${if (hit) ">>> NOW! <<<" else "..."}", col, TextDecoration.BOLD))
            return
        }

        val comp = StealHudRenderer.compose(
            player = player,
            itemName = attempt.loot.displayName,
            difficulty = attempt.loot.difficulty,
            greenStartPx = attempt.greenStartPx,
            cursorPx = attempt.cursorPos.roundToInt()
        )
        player.sendActionBar(comp)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onSpacePress(event: PlayerJumpEvent) {
        val attempt = activeAttempts.remove(event.player.uniqueId) ?: return
        event.isCancelled = true
        evaluateAttempt(attempt)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onSwapPress(event: PlayerSwapHandItemsEvent) {
        val attempt = activeAttempts.remove(event.player.uniqueId) ?: return
        event.isCancelled = true
        evaluateAttempt(attempt)
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onMoveDuringSteal(event: PlayerMoveEvent) {
        if (!activeAttempts.containsKey(event.player.uniqueId)) return
        val from = event.from
        val to = event.to
        if (from.x != to.x || from.z != to.z) {
            event.to = Location(from.world, from.x, to.y, from.z, to.yaw, to.pitch)
        }
    }

    private fun evaluateAttempt(attempt: StealAttempt) {
        val cursorPx = attempt.cursorPos.roundToInt()
        val greenEnd = attempt.greenStartPx + attempt.loot.difficulty.greenWidthPx
        val success = cursorPx in attempt.greenStartPx..greenEnd

        DialogManager.refreshPlayerNow(attempt.player)

        if (success) {
            handleStealSuccess(attempt)
        } else {
            handleStealFail(attempt)
        }
    }

    private fun handleStealSuccess(attempt: StealAttempt) {
        val player = attempt.player
        val key = pocketKey(attempt.dayKey, player.uniqueId, attempt.npcUuid)
        val pockets = dailyPockets[key]
        if (pockets != null && attempt.slotIndex in 0..4) {
            pockets[attempt.slotIndex] = null
        }

        val npc = Bukkit.getEntity(attempt.npcUuid) as? LivingEntity

        // If player stole a Police Pistol, disarm that officer for the rest of today!
        if (attempt.loot.isPolicePistol && npc != null) {
            NpcLifeManager.disarmCopUntilDay(npc, attempt.dayKey + 1L)
        }

        // Grant Cash, Weapons Plugin Hook Command, or ItemStack!
        when {
            attempt.loot.cashValue > 0.0 -> {
                MoneyEffectManager.depositCashWithEffect(player, attempt.loot.cashValue)
                DialogManager.refreshPlayerNow(player)
            }
            attempt.loot.pluginGiveCommand.isNotBlank() -> {
                val cmd = PlatformHooks.resolvePlaceholders(player, attempt.loot.pluginGiveCommand).removePrefix("/").trim()
                if (cmd.isNotEmpty()) {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd)
                }
            }
            else -> {
                val leftovers = player.inventory.addItem(attempt.loot.toRewardItemStack())
                for (item in leftovers.values) {
                    player.world.dropItemNaturally(player.location, item)
                }
            }
        }

        runCatching {
            val s = Sound.sound(Key.key("minecraft:entity.experience_orb.pickup"), Sound.Source.MASTER, 0.7f, 1.55f)
            player.playSound(s, Sound.Emitter.self())
        }

        val hasMore = pockets?.any { it != null } == true
        if (hasMore && npc != null && !npc.isDead && player.isOnline) {
            Bukkit.getScheduler().runTaskLater(plugin, Runnable {
                if (player.isOnline && !npc.isDead && !isStealing(player.uniqueId)) {
                    openNpcPockets(player, npc, attempt.dayKey)
                }
            }, 4L)
        } else {
            player.sendMessage(
                Component.text("[Steal] ", TextColor.color(0x5BFF82), TextDecoration.BOLD)
                    .append(Component.text("Cleared all items from ${attempt.npcName}'s bag!", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
            )
        }
    }

    private fun handleStealFail(attempt: StealAttempt) {
        val player = attempt.player
        runCatching {
            val s = Sound.sound(Key.key("minecraft:entity.villager.no"), Sound.Source.MASTER, 0.85f, 0.9f)
            player.playSound(s, Sound.Emitter.self())
        }

        val npc = Bukkit.getEntity(attempt.npcUuid) as? LivingEntity
        if (npc == null || npc.isDead) {
            PoliceWantedManager.triggerInvestigating(player)
            return
        }

        // Drop player's trust with this NPC if managed
        NpcLifeManager.getProfileId(npc)?.let { pid ->
            NpcLifeManager.addTrust(player.uniqueId, pid, -25)
        }

        // Turn NPC to stare directly at the thief
        val lookDir = player.location.toVector().subtract(npc.location.toVector())
        val rotLoc = npc.location.clone().setDirection(lookDir)
        npc.setRotation(rotLoc.yaw, rotLoc.pitch)

        // If caught pickpocketing a Police Officer -> immediate UNDER ARREST (5 units)!
        if (PoliceWantedManager.isCop(npc)) {
            player.sendMessage(
                Component.text("[${attempt.npcName}] ", TextColor.color(0x56B4FF), TextDecoration.BOLD)
                    .append(Component.text("Did you just reach for my belt?! You're under arrest!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            PoliceWantedManager.setPhase(player, WantedPhase.UNDER_ARREST, announce = true)
            return
        }

        // Citizen reaction respects their individual YAML personality traits!
        val profile = NpcLifeManager.getProfileId(npc)?.let { NpcLifeManager.getProfile(it) }
        val knifeChance = profile?.personality?.knifeChanceOverride ?: DialogConfig.steal.knifeAttackChance

        if (Math.random() < knifeChance) {
            startKnifeAssault(npc, player, attempt.npcName)
        } else {
            startPolicePhoneCall(npc, player, attempt.npcName)
        }
    }

    private fun startKnifeAssault(npc: LivingEntity, player: Player, npcName: String) {
        val knife = ItemStack(Material.IRON_SWORD).apply {
            editMeta { meta -> meta.displayName(Component.text("Pocket Knife", NamedTextColor.RED)) }
        }
        npc.equipment?.setItemInMainHand(knife)

        player.sendMessage(
            Component.text("[$npcName] ", TextColor.color(0xFF5E5E), TextDecoration.BOLD)
                .append(Component.text("Caught you in my pockets! You're dead!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
        )
        runCatching {
            val s = Sound.sound(Key.key("minecraft:item.armor.equip_iron"), Sound.Source.MASTER, 0.85f, 1.3f)
            player.playSound(s, Sound.Emitter.self())
        }

        activeKnifeAssaults[npc.uniqueId] = KnifeAssaultState(
            npcUuid = npc.uniqueId,
            targetPlayerUuid = player.uniqueId,
            remainingTicks = DialogConfig.steal.knifeChaseSeconds * 20
        )
    }

    private fun startPolicePhoneCall(npc: LivingEntity, player: Player, npcName: String) {
        val phone = ItemStack(Material.IRON_INGOT).apply {
            editMeta { meta -> meta.displayName(Component.text("Smartphone", TextColor.color(0x56B4FF))) }
        }
        npc.equipment?.setItemInMainHand(phone)

        player.sendMessage(
            Component.text("[$npcName] ", TextColor.color(0xFCC860), TextDecoration.BOLD)
                .append(Component.text("Hey! Stop right there — I'm calling the police!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
        )

        val totalTicks = (DialogConfig.police.copCallCountdownSeconds * 20.0).toInt().coerceAtLeast(40)
        val holoLoc = npc.eyeLocation.clone().add(0.0, 0.65, 0.0)
        val disp = npc.world.spawn(holoLoc, TextDisplay::class.java) { td ->
            td.billboard = Display.Billboard.CENTER
            td.isShadowed = true
            td.backgroundColor = Color.fromARGB(195, 16, 18, 26)
            td.text(buildPhoneBarComponent(1.0, DialogConfig.police.copCallCountdownSeconds))
        }

        activePoliceCalls[npc.uniqueId] = PoliceCallEventState(
            npcUuid = npc.uniqueId,
            targetPlayerUuid = player.uniqueId,
            display = disp,
            totalTicks = totalTicks,
            remainingTicks = totalTicks
        )
    }

    private fun tickPoliceCalls() {
        val iter = activePoliceCalls.entries.iterator()
        while (iter.hasNext()) {
            val (_, call) = iter.next()
            val npc = Bukkit.getEntity(call.npcUuid) as? LivingEntity
            val player = Bukkit.getPlayer(call.targetPlayerUuid)

            if (npc == null || npc.isDead || player == null || !player.isOnline) {
                runCatching { call.display.remove() }
                iter.remove()
                continue
            }

            val dir = player.location.toVector().subtract(npc.location.toVector())
            val rot = npc.location.clone().setDirection(dir)
            npc.setRotation(rot.yaw, rot.pitch)
            call.display.teleport(npc.eyeLocation.clone().add(0.0, 0.65, 0.0))

            call.remainingTicks--
            if (call.remainingTicks % 20 == 0 && call.remainingTicks > 0) {
                runCatching {
                    val s = Sound.sound(Key.key("minecraft:block.note_block.bit"), Sound.Source.MASTER, 0.55f, 1.8f)
                    player.playSound(s, Sound.Emitter.self())
                }
            }

            val ratio = (call.remainingTicks.toDouble() / call.totalTicks.toDouble()).coerceIn(0.0, 1.0)
            val secs = (call.remainingTicks / 20.0).coerceAtLeast(0.0)
            call.display.text(buildPhoneBarComponent(ratio, secs))

            if (call.remainingTicks <= 0) {
                runCatching { call.display.remove() }
                npc.equipment?.setItemInMainHand(ItemStack(Material.AIR))
                iter.remove()
                PoliceWantedManager.triggerInvestigating(player)
            }
        }
    }

    private fun buildPhoneBarComponent(ratio: Double, secondsLeft: Double): Component {
        val filled = (ratio * 10.0).roundToInt().coerceIn(0, 10)
        val empty = 10 - filled
        val secStr = String.format(java.util.Locale.US, "%.1fs", secondsLeft)
        return Component.text("☎ CALLING POLICE ", TextColor.color(0xFF5E5E), TextDecoration.BOLD)
            .append(Component.text(secStr, TextColor.color(0xFCC860), TextDecoration.BOLD))
            .append(Component.newline())
            .append(Component.text("█".repeat(filled), TextColor.color(0xFF5E5E)))
            .append(Component.text("░".repeat(empty), TextColor.color(0x475569)))
    }

    private fun tickKnifeAssaults() {
        val dmg = DialogConfig.steal.knifeDamage
        val iter = activeKnifeAssaults.entries.iterator()
        while (iter.hasNext()) {
            val (_, state) = iter.next()
            val npc = Bukkit.getEntity(state.npcUuid) as? LivingEntity
            val player = Bukkit.getPlayer(state.targetPlayerUuid)

            if (npc == null || npc.isDead || player == null || !player.isOnline || player.isDead || npc.world != player.world) {
                npc?.equipment?.setItemInMainHand(ItemStack(Material.AIR))
                iter.remove()
                continue
            }

            state.remainingTicks--
            if (state.remainingTicks <= 0 || npc.location.distanceSquared(player.location) > 26.0 * 26.0) {
                npc.equipment?.setItemInMainHand(ItemStack(Material.AIR))
                iter.remove()
                continue
            }

            val delta = player.location.toVector().subtract(npc.location.toVector())
            val distSq = delta.lengthSquared()
            val rot = npc.location.clone().setDirection(delta)
            npc.setRotation(rot.yaw, rot.pitch)

            if (distSq > 2.2 * 2.2) {
                val step = delta.clone().setY(0.0)
                if (step.lengthSquared() > 0.001) {
                    val v = step.normalize().multiply(0.30)
                    npc.velocity = org.bukkit.util.Vector(v.x, npc.velocity.y, v.z)
                }
            } else {
                if (state.attackCooldown <= 0) {
                    state.attackCooldown = 20
                    npc.swingMainHand()
                    player.damage(dmg, npc)
                }
            }
            if (state.attackCooldown > 0) state.attackCooldown--
        }
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val uuid = event.player.uniqueId
        activeAttempts.remove(uuid)
        activePrompts.remove(uuid)?.let { runCatching { it.display.remove() } }
    }
}
