package com.northcity.dialog.steal

import com.destroystokyo.paper.event.player.PlayerJumpEvent
import com.northcity.dialog.compat.FancyNpcsHook
import com.northcity.dialog.compat.ManagedFancyNpc
import com.northcity.dialog.compat.ManagedNpcRole
import com.northcity.dialog.compat.PlatformHooks
import com.northcity.dialog.compat.StealableFancyTarget
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.jobs.JobRegistry
import com.northcity.dialog.npc.NpcLifeManager
import com.northcity.dialog.npc.NpcVoiceManager
import com.northcity.dialog.police.PoliceWantedManager
import com.northcity.dialog.police.WantedPhase
import com.northcity.dialog.render.StealHudRenderer
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.MoneyEffectManager
import com.northcity.dialog.util.SafeStorage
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
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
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
    COMMON("Common", TextColor.color(0xA8B5C8), '', 28, 3.8),
    UNCOMMON("Uncommon", TextColor.color(0x5BFF82), '', 20, 4.9),
    RARE("Rare", TextColor.color(0x56B4FF), '', 13, 6.1),
    EPIC("High Value", TextColor.color(0xFCC860), '', 8, 7.4)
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
                lore.add(Component.text("Police Sidearm (Disarms Officer Today!)", TextColor.color(0x56B4FF)).decoration(TextDecoration.ITALIC, false))
            } else if (isPoliceAmmo) {
                lore.add(Component.text("Police Ammo Mag", TextColor.color(0x56B4FF)).decoration(TextDecoration.ITALIC, false))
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
            }
        }
        return stack
    }
}

class NpcPocketHolder(
    val playerUuid: UUID,
    val target: StealableFancyTarget,
    val dayKey: Long
) : InventoryHolder {
    lateinit var inv: Inventory
    override fun getInventory(): Inventory = inv
}

private data class StealAttempt(
    val player: Player,
    val target: StealableFancyTarget,
    val dayKey: Long,
    val slotIndex: Int,
    val loot: PocketLootItem,
    val greenStartPx: Int,
    var cursorPos: Double = 0.0,
    var direction: Double = 1.0,
    var ticksElapsed: Int = 0
)

private data class ActivePrompt(
    val npcUuid: UUID,
    val display: TextDisplay
)

private data class PoliceCallState(
    val npcKey: String,
    val npcUuid: UUID,
    val npcName: String,
    val npcLocation: Location,
    val targetPlayerUuid: UUID,
    val display: TextDisplay,
    var remainingTicks: Int
)

private data class KnifeAssaultState(
    val npcKey: String,
    val npcUuid: UUID,
    val npcName: String,
    val targetPlayerUuid: UUID,
    var remainingTicks: Int,
    var attackCooldownTicks: Int = 0
)

object StealManager : Listener {
    private val activePrompts = ConcurrentHashMap<UUID, ActivePrompt>()
    private val activeAttempts = ConcurrentHashMap<UUID, StealAttempt>()
    private val activePoliceCalls = ConcurrentHashMap<UUID, PoliceCallState>()
    private val activeKnifeAssaults = ConcurrentHashMap<UUID, KnifeAssaultState>()
    private val dailyPockets = ConcurrentHashMap<String, Array<PocketLootItem?>>()

    private lateinit var plugin: Plugin
    lateinit var stealableKey: NamespacedKey
        private set

    private var tickTask: BukkitTask? = null
    private var promptTickCounter: Int = 0
    private var spawnedCitizenCounter: Int = 0

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.stealableKey = NamespacedKey(plugin, "nc_stealable_npc")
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

    fun isStealableNpc(entity: LivingEntity): Boolean = false // Zero Villagers — all NPCs use FancyNpcs!

    /**
     * Spawns a human-skinned FancyNpc Citizen or Homeless NPC (zero Villagers!).
     */
    fun spawnTestCitizen(location: Location, name: String = "North City Citizen", jobId: String = "citizen", skin: String = ""): ManagedFancyNpc {
        spawnedCitizenCounter++
        val cleanKey = "nc_${jobId.lowercase()}_${spawnedCitizenCounter}_${location.blockX}_${location.blockZ}".replace("-", "n")
        val colHex = if (jobId.equals("homeless", true)) "#94A3B8" else "#FCC860"
        return FancyNpcsHook.spawnManagedNpc(
            key = cleanKey,
            role = ManagedNpcRole.CITIZEN,
            refId = cleanKey,
            displayName = name,
            miniMessageName = "<$colHex>$name",
            jobId = jobId.lowercase(),
            location = location,
            skin = skin,
            stealable = true,
            turnToPlayer = false
        )
    }

    private fun isBehindLocation(player: Player, npcLoc: Location, maxDist: Double): Boolean {
        if (player.world != npcLoc.world) return false
        val pLoc = player.location
        if (pLoc.distanceSquared(npcLoc) > maxDist * maxDist) return false

        val npcForward = npcLoc.direction.clone().setY(0.0)
        if (npcForward.lengthSquared() < 0.0001) return true
        npcForward.normalize()

        val toPlayer = pLoc.toVector().subtract(npcLoc.toVector()).setY(0.0)
        if (toPlayer.lengthSquared() < 0.0001) return true
        toPlayer.normalize()

        return npcForward.dot(toPlayer) < -0.15
    }

    private fun findBestBehindFancyNpc(player: Player): StealableFancyTarget? {
        val dist = DialogConfig.steal.behindDistance
        var best: StealableFancyTarget? = null
        var bestDistSq = Double.MAX_VALUE

        for (target in FancyNpcsHook.allStealableTargets(player.world.name)) {
            if (isNpcBusy(target.uuid)) continue
            if (!isBehindLocation(player, target.location, dist)) continue

            val dSq = player.location.distanceSquared(target.location)
            if (dSq < bestDistSq) {
                bestDistSq = dSq
                best = target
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

            val target = findBestBehindFancyNpc(player)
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

            val labelCol = if (target.isCop) TextColor.color(0x56B4FF) else TextColor.color(0xFCC860)

            if (existing != null && existing.npcUuid == target.uuid && existing.display.isValid) {
                existing.display.teleport(holoLoc)
            } else {
                existing?.let { runCatching { it.display.remove() } }
                val disp = target.location.world.spawn(holoLoc, TextDisplay::class.java) { td ->
                    SafeStorage.tagManagedDisplay(td)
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
                activePrompts[uuid] = ActivePrompt(target.uuid, disp)
            }
        }
    }

    /**
     * Triggered by FancyNpcsHook when a sneaking player right-clicks any stealable FancyNpc!
     */
    fun tryStartFancySteal(player: Player, target: StealableFancyTarget): Boolean {
        if (!DialogConfig.steal.enabled) return false
        if (!player.isSneaking || isStealing(player.uniqueId)) return false
        if (isNpcBusy(target.uuid)) return false

        if (!isBehindLocation(player, target.location, DialogConfig.steal.behindDistance + 0.6)) {
            player.sendMessage(
                Component.text("[Steal] ", TextColor.color(0xFCC860), TextDecoration.BOLD)
                    .append(Component.text("You must sneak directly BEHIND ${target.displayName} to pickpocket them!", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
            )
            return false
        }

        val day = player.world.fullTime / 24_000L
        openFancyNpcPockets(player, target, day)
        return true
    }

    private fun pocketKey(day: Long, playerUuid: UUID, npcUuid: UUID): String = "$day:$playerUuid:$npcUuid"

    private fun isTargetDisarmed(target: StealableFancyTarget, day: Long): Boolean {
        if (!target.isCop) return false
        val managed = FancyNpcsHook.getManagedByKey(target.key)
        if (managed != null && managed.disarmedUntilDay > day) return true
        if (target.profileId != null && NpcLifeManager.isProfileDisarmed(target.profileId, day)) return true
        return false
    }

    private fun getOrGenerateDailyPockets(player: Player, target: StealableFancyTarget, day: Long): Array<PocketLootItem?> {
        val key = pocketKey(day, player.uniqueId, target.uuid)
        val disarmed = isTargetDisarmed(target, day)
        val pockets = dailyPockets.computeIfAbsent(key) {
            if (dailyPockets.size > 2000) clearStaleDays(day)
            val seed = day * 31L + (player.uniqueId.mostSignificantBits xor target.uuid.leastSignificantBits)
            val rng = Random(seed)
            JobRegistry.generatePocketSlots(target.jobId, disarmed, rng)
        }

        if (disarmed) {
            for (i in 0 until 5) {
                if (pockets[i]?.isPolicePistol == true) pockets[i] = null
            }
        }
        return pockets
    }

    private fun openFancyNpcPockets(player: Player, target: StealableFancyTarget, day: Long) {
        activePrompts.remove(player.uniqueId)?.let { runCatching { it.display.remove() } }

        val pockets = getOrGenerateDailyPockets(player, target, day)
        val holder = NpcPocketHolder(player.uniqueId, target, day)
        val titleCol = if (target.isCop) TextColor.color(0x56B4FF) else TextColor.color(0xFCC860)
        val inv = Bukkit.createInventory(
            holder,
            InventoryType.HOPPER,
            Component.text("${target.displayName}'s Bag", titleCol)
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

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onHopperClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? NpcPocketHolder ?: return
        val player = event.whoClicked as? Player ?: return
        event.isCancelled = true

        if (event.clickedInventory != event.view.topInventory) return
        val slot = event.slot
        if (slot !in 0..4) return

        val key = pocketKey(holder.dayKey, player.uniqueId, holder.target.uuid)
        val pockets = dailyPockets[key] ?: return
        val loot = pockets[slot] ?: return

        player.closeInventory()
        startStealAttempt(player, holder.target, holder.dayKey, slot, loot)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onHopperDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is NpcPocketHolder) {
            event.isCancelled = true
        }
    }

    private fun startStealAttempt(
        player: Player,
        target: StealableFancyTarget,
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
            target = target,
            dayKey = dayKey,
            slotIndex = slotIndex,
            loot = loot,
            greenStartPx = greenStart
        )
        activeAttempts[player.uniqueId] = attempt
        renderAttempt(attempt)
    }

    private fun tickStealAttempts() {
        val iter = activeAttempts.entries.iterator()
        while (iter.hasNext()) {
            val (_, attempt) = iter.next()
            val player = attempt.player
            if (!player.isOnline || player.isDead) {
                iter.remove()
                continue
            }

            attempt.ticksElapsed++
            if (attempt.ticksElapsed > 20 * 14) {
                iter.remove()
                handleStealFail(attempt)
                continue
            }

            attempt.cursorPos += attempt.direction * attempt.loot.difficulty.speedPxPerTick
            val maxPos = (StealHudRenderer.TRACK_WIDTH - 4).toDouble()
            if (attempt.cursorPos >= maxPos) {
                attempt.cursorPos = maxPos
                attempt.direction = -1.0
            } else if (attempt.cursorPos <= 0.0) {
                attempt.cursorPos = 0.0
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
        if (success) handleStealSuccess(attempt) else handleStealFail(attempt)
    }

    private fun handleStealSuccess(attempt: StealAttempt) {
        val player = attempt.player
        val target = attempt.target
        val key = pocketKey(attempt.dayKey, player.uniqueId, target.uuid)
        val pockets = dailyPockets[key]
        if (pockets != null && attempt.slotIndex in 0..4) {
            pockets[attempt.slotIndex] = null
        }

        // If player stole a Police Pistol, disarm this FancyNpc Officer for the rest of today!
        if (attempt.loot.isPolicePistol) {
            FancyNpcsHook.getManagedByKey(target.key)?.let { it.disarmedUntilDay = attempt.dayKey + 1L }
            target.profileId?.let { NpcLifeManager.disarmProfileUntilDay(it, attempt.dayKey + 1L) }
        }

        when {
            attempt.loot.cashValue > 0.0 -> {
                MoneyEffectManager.depositCashWithEffect(player, attempt.loot.cashValue)
                DialogManager.refreshPlayerNow(player)
            }
            attempt.loot.pluginGiveCommand.isNotBlank() -> {
                val cmd = PlatformHooks.resolvePlaceholders(player, attempt.loot.pluginGiveCommand).removePrefix("/").trim()
                if (cmd.isNotEmpty()) Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd)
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
        if (hasMore && player.isOnline) {
            Bukkit.getScheduler().runTaskLater(plugin, Runnable {
                if (player.isOnline && !isStealing(player.uniqueId)) {
                    openFancyNpcPockets(player, target, attempt.dayKey)
                }
            }, 4L)
        } else {
            player.sendMessage(
                Component.text("[Steal] ", TextColor.color(0x5BFF82), TextDecoration.BOLD)
                    .append(Component.text("Cleared all items from ${target.displayName}'s bag!", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
            )
        }
    }

    private fun handleStealFail(attempt: StealAttempt) {
        val player = attempt.player
        val target = attempt.target
        runCatching {
            val s = Sound.sound(Key.key("minecraft:entity.villager.no"), Sound.Source.MASTER, 0.85f, 0.9f)
            player.playSound(s, Sound.Emitter.self())
        }

        target.profileId?.let { pid -> NpcLifeManager.addTrust(player.uniqueId, pid, -25) }
        FancyNpcsHook.faceTowards(target.key, player.location)
        NpcVoiceManager.speakForJob(player, target.jobId, target.displayName, target.location)

        if (target.isCop) {
            player.sendMessage(
                Component.text("[${target.displayName}] ", TextColor.color(0x56B4FF), TextDecoration.BOLD)
                    .append(Component.text("Did you just reach for my belt?! You're under arrest!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            PoliceWantedManager.setPhase(player, WantedPhase.UNDER_ARREST, announce = true)
            return
        }

        val profile = target.profileId?.let { NpcLifeManager.getProfile(it) }
        val knifeChance = profile?.personality?.knifeChanceOverride ?: DialogConfig.steal.knifeAttackChance
        val canChase = FancyNpcsHook.getManagedByKey(target.key) != null

        if (canChase && Math.random() < knifeChance) {
            startKnifeAssault(target, player)
        } else {
            startPolicePhoneCall(target, player)
        }
    }

    private fun startKnifeAssault(target: StealableFancyTarget, player: Player) {
        player.sendMessage(
            Component.text("[${target.displayName}] ", TextColor.color(0xFF5E5E), TextDecoration.BOLD)
                .append(Component.text("Caught you in my pockets! You're dead!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
        )
        runCatching {
            val s = Sound.sound(Key.key("minecraft:item.armor.equip_iron"), Sound.Source.MASTER, 0.85f, 1.3f)
            player.playSound(s, Sound.Emitter.self())
        }
        activeKnifeAssaults[target.uuid] = KnifeAssaultState(
            npcKey = target.key,
            npcUuid = target.uuid,
            npcName = target.displayName,
            targetPlayerUuid = player.uniqueId,
            remainingTicks = DialogConfig.steal.knifeChaseSeconds * 20
        )
    }

    private fun startPolicePhoneCall(target: StealableFancyTarget, player: Player) {
        val loc = FancyNpcsHook.getManagedByKey(target.key)?.location ?: target.location
        val holo = loc.world.spawn(loc.clone().add(0.0, 2.35, 0.0), TextDisplay::class.java) { td ->
            SafeStorage.tagManagedDisplay(td)
            td.billboard = Display.Billboard.CENTER
            td.isShadowed = true
            td.backgroundColor = Color.fromARGB(190, 28, 12, 12)
            td.text(Component.text("☎ CALLING POLICE...", TextColor.color(0xFF5E5E), TextDecoration.BOLD))
        }
        player.sendMessage(
            Component.text("[${target.displayName}] ", TextColor.color(0xFCC860), TextDecoration.BOLD)
                .append(Component.text("Thief!! I'm calling North City PD right now!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
        )
        activePoliceCalls[target.uuid] = PoliceCallState(
            npcKey = target.key,
            npcUuid = target.uuid,
            npcName = target.displayName,
            npcLocation = loc.clone(),
            targetPlayerUuid = player.uniqueId,
            display = holo,
            remainingTicks = DialogConfig.steal.policeCallSeconds * 20
        )
    }

    private fun tickPoliceCalls() {
        val iter = activePoliceCalls.entries.iterator()
        while (iter.hasNext()) {
            val (_, call) = iter.next()
            val target = Bukkit.getPlayer(call.targetPlayerUuid)
            if (target == null || !target.isOnline || target.isDead) {
                runCatching { call.display.remove() }
                iter.remove()
                continue
            }

            call.remainingTicks--
            val liveLoc = FancyNpcsHook.getManagedByKey(call.npcKey)?.location ?: call.npcLocation
            FancyNpcsHook.faceTowards(call.npcKey, target.location)
            if (call.display.isValid) {
                val secs = ((call.remainingTicks + 19) / 20).coerceAtLeast(1)
                call.display.teleport(liveLoc.clone().add(0.0, 2.35, 0.0))
                call.display.text(Component.text("☎ CALLING POLICE (${secs}s)", TextColor.color(0xFF5E5E), TextDecoration.BOLD))
            }

            if (call.remainingTicks <= 0) {
                runCatching { call.display.remove() }
                iter.remove()
                PoliceWantedManager.triggerInvestigating(target)
            }
        }
    }

    private fun tickKnifeAssaults() {
        val iter = activeKnifeAssaults.entries.iterator()
        while (iter.hasNext()) {
            val (_, chase) = iter.next()
            val managed = FancyNpcsHook.getManagedByKey(chase.npcKey)
            val target = Bukkit.getPlayer(chase.targetPlayerUuid)
            if (managed == null || target == null || !target.isOnline || target.isDead || managed.location.world != target.world) {
                iter.remove()
                continue
            }

            chase.remainingTicks--
            if (chase.remainingTicks <= 0) {
                iter.remove()
                continue
            }

            val distSq = managed.location.distanceSquared(target.location)
            if (distSq > 26.0 * 26.0) {
                iter.remove()
                continue
            }

            if (distSq > 1.8 * 1.8) {
                FancyNpcsHook.stepMoveTowards(chase.npcKey, target.location, 0.25)
            } else {
                FancyNpcsHook.faceTowards(chase.npcKey, target.location)
            }

            if (chase.attackCooldownTicks > 0) {
                chase.attackCooldownTicks--
            } else if (distSq <= 2.3 * 2.3) {
                chase.attackCooldownTicks = 18
                target.damage(DialogConfig.steal.knifeDamage)
                runCatching {
                    val s = Sound.sound(Key.key("minecraft:entity.player.attack.crit"), Sound.Source.MASTER, 0.8f, 1.15f)
                    target.playSound(s, Sound.Emitter.self())
                }
            }
        }
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val uuid = event.player.uniqueId
        activeAttempts.remove(uuid)
        activePrompts.remove(uuid)?.let { runCatching { it.display.remove() } }
    }
}
