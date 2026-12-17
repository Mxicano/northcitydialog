package com.northcity.dialog.farming

import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.util.SafeStorage
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Display
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import org.bukkit.util.Transformation
import org.joml.AxisAngle4f
import org.joml.Vector3f
import java.io.File
import java.util.Random
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

data class GrowPotRecord(
    val key: String,
    val worldName: String,
    val x: Int,
    val y: Int,
    val z: Int,
    var yaw: Float = 0f,
    var isGrowTent: Boolean = false,
    var soilType: SoilType? = null,
    var soilUsesRemaining: Int = 0,
    var hasFertilizer: Boolean = false,
    var hasPgr: Boolean = false,
    var hasSpeedGrow: Boolean = false,
    var watered: Boolean = false,
    var strain: StrainType? = null,
    var seedRarity: ProductRarity = ProductRarity.STANDARD,
    var growthProgress: Double = 0.0,
    var lastUpdatedMs: Long = System.currentTimeMillis(),
    var potDisplayUuid: UUID? = null,
    var plantDisplayUuid: UUID? = null,
    var tentDisplayUuid: UUID? = null,
    var renderedPotKey: String = "",
    var renderedPlantKey: String = ""
) {
    val hasSoil: Boolean get() = soilUsesRemaining > 0 && soilType != null

    fun blockLocation(): Location? {
        val w = Bukkit.getWorld(worldName) ?: return null
        return Location(w, x.toDouble(), y.toDouble(), z.toDouble())
    }

    fun isMature(): Boolean = strain != null && growthProgress >= 1.0

    fun currentStage(): Int {
        if (strain == null) return 0
        return when {
            growthProgress >= 1.0 -> 5
            growthProgress >= 0.75 -> 4
            growthProgress >= 0.45 -> 3
            growthProgress >= 0.20 -> 2
            else -> 1
        }
    }
}

private data class PotHoloPrompt(
    val potKey: String,
    val display: TextDisplay
)

object FarmingManager : Listener {
    private val pots = ConcurrentHashMap<String, GrowPotRecord>()
    private val playerPrompts = ConcurrentHashMap<UUID, PotHoloPrompt>()
    private val rng = Random()

    private lateinit var plugin: Plugin
    private lateinit var saveFile: File
    private var tickTask: BukkitTask? = null
    private var tickCounter: Int = 0

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.saveFile = File(plugin.dataFolder, "farming_pots.yml")
        FarmingItems.init(plugin)
        loadPots()
        Bukkit.getPluginManager().registerEvents(this, plugin)

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickCounter++
            if (tickCounter % 4 == 0) {
                tickContextualHolograms()
            }
            if (tickCounter % 20 == 0) {
                tickGrowthAndVisuals()
            }
        }, 1L, 1L)
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        savePots()
        playerPrompts.values.forEach { runCatching { it.display.remove() } }
        playerPrompts.clear()
        for (pot in pots.values) {
            removeAllDisplays(pot)
        }
        pots.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun potCount(): Int = pots.size

    fun getPotAt(worldName: String, x: Int, y: Int, z: Int): GrowPotRecord? =
        pots[keyOf(worldName, x, y, z)]

    fun waterPotFromAutomation(pot: GrowPotRecord): Boolean {
        if (!pot.hasSoil || pot.watered) return false
        pot.watered = true
        pot.lastUpdatedMs = System.currentTimeMillis()
        updateDisplays(pot)
        savePots()
        pot.blockLocation()?.let { loc ->
            loc.world.spawnParticle(Particle.SPLASH, loc.clone().add(0.5, 1.1, 0.5), 10, 0.25, 0.1, 0.25)
        }
        return true
    }

    fun fillSoilFromAutomation(pot: GrowPotRecord, soilType: SoilType): Boolean {
        if (pot.hasSoil) return false
        pot.soilType = soilType
        pot.soilUsesRemaining = soilType.maxUses
        updateDisplays(pot)
        savePots()
        pot.blockLocation()?.let { loc ->
            loc.world.spawnParticle(Particle.COMPOSTER, loc.clone().add(0.5, 1.05, 0.5), 8, 0.22, 0.1, 0.22)
        }
        return true
    }

    private fun keyOf(worldName: String, x: Int, y: Int, z: Int): String = "$worldName:$x:$y:$z"

    private fun snapYaw90(rawYaw: Float): Float {
        val norm = ((rawYaw % 360f) + 360f) % 360f
        return (Math.round(norm / 90f) * 90f) % 360f
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onPlacePot(event: BlockPlaceEvent) {
        if (!DialogConfig.farming.enabled) return
        val kind = FarmingItems.getKind(event.itemInHand)
        if (kind != CustomItemKind.GROW_POT && kind != CustomItemKind.GROW_TENT) return
        val player = event.player

        if (DialogConfig.farming.onlyInProperties &&
            !player.world.name.equals(DialogConfig.properties.worldName, ignoreCase = true) &&
            !(com.northcity.dialog.util.AdminPermissions.isAdmin(player, com.northcity.dialog.util.AdminPermissions.BYPASS) && player.isSneaking)
        ) {
            event.isCancelled = true
            player.sendMessage(Component.text("[Farming] Grow Pots & Grow Tents can only be placed inside your property!", TextColor.color(0xFF5E5E)))
            return
        }

        val block = event.blockPlaced
        val k = keyOf(block.world.name, block.x, block.y, block.z)
        val facingYaw = snapYaw90(player.location.yaw + 180f)
        val isTent = (kind == CustomItemKind.GROW_TENT)

        val record = GrowPotRecord(
            key = k,
            worldName = block.world.name,
            x = block.x,
            y = block.y,
            z = block.z,
            yaw = facingYaw,
            isGrowTent = isTent
        )
        pots[k] = record

        Bukkit.getScheduler().runTask(plugin, Runnable {
            block.setType(Material.BARRIER, false)
            updateDisplays(record)
        })

        savePots()
        playSound(player, if (isTent) "minecraft:block.wool.place" else "minecraft:block.wood.place", 1.0f)
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onBreakPotCreative(event: BlockBreakEvent) {
        val b = event.block
        val k = keyOf(b.world.name, b.x, b.y, b.z)
        val pot = pots.remove(k) ?: return
        removeAllDisplays(pot)
        savePots()
        event.isDropItems = false
        if (event.player.gameMode != GameMode.CREATIVE) {
            val drop = if (pot.isGrowTent) FarmingItems.createGrowTent(1) else FarmingItems.createGrowPot(1)
            b.world.dropItemNaturally(b.location.add(0.5, 0.5, 0.5), drop)
        }
    }

    private fun pickupPot(player: Player, pot: GrowPotRecord) {
        pots.remove(pot.key) ?: return
        removeAllDisplays(pot)
        pot.blockLocation()?.block?.setType(Material.AIR, false)
        savePots()

        if (player.gameMode != GameMode.CREATIVE) {
            val drop = if (pot.isGrowTent) FarmingItems.createGrowTent(1) else FarmingItems.createGrowPot(1)
            val leftovers = player.inventory.addItem(drop)
            for (extra in leftovers.values) {
                player.world.dropItemNaturally(player.location, extra)
            }
        }
        playSound(player, "minecraft:block.wood.break", 1.15f)
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onInteractPot(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        val block = event.clickedBlock ?: return
        val k = keyOf(block.world.name, block.x, block.y, block.z)
        val pot = pots[k] ?: return
        val player = event.player

        if (event.action == Action.LEFT_CLICK_BLOCK) {
            if (player.gameMode == GameMode.CREATIVE) return
            if (player.isSneaking) {
                event.isCancelled = true
                pickupPot(player, pot)
            } else {
                val label = if (pot.isGrowTent) "Grow Tent" else "Grow Pot"
                player.sendActionBar(Component.text("Hold [SHIFT] + Left-Click to pick up $label", TextColor.color(0xFCC860)))
            }
            return
        }

        if (event.action != Action.RIGHT_CLICK_BLOCK) return
        event.isCancelled = true

        val mainHand = player.inventory.itemInMainHand
        val kind = FarmingItems.getKind(mainHand)
        val nowMs = System.currentTimeMillis()
        advancePotByTimestamp(pot, nowMs)

        // A. Soil (Basic 1x / Long-Life 2x / Extra Long-Life 3x)
        val soilType = FarmingItems.getSoilType(mainHand)
        if (soilType != null) {
            if (pot.hasSoil) {
                player.sendMessage(Component.text("[Farming] This pot already has ${pot.soilType!!.displayName} (${pot.soilUsesRemaining} use(s) left)!", NamedTextColor.YELLOW))
                return
            }
            pot.soilType = soilType
            pot.soilUsesRemaining = soilType.maxUses
            consumeOne(player, mainHand)
            updateDisplays(pot)
            savePots()
            playSound(player, "minecraft:block.rooted_dirt.place", 1.1f)
            block.world.spawnParticle(Particle.HAPPY_VILLAGER, block.location.add(0.5, 1.1, 0.5), 6, 0.25, 0.1, 0.25)
            player.sendMessage(
                Component.text("[Farming] ", soilType.color, TextDecoration.BOLD)
                    .append(Component.text("Added ${soilType.displayName} (${soilType.maxUses} harvest uses).", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            return
        }

        // B. Additives (Fertilizer / PGR / Speed Grow)
        val additive = FarmingItems.getAdditiveType(mainHand)
        if (additive != null) {
            if (!pot.hasSoil) {
                player.sendMessage(Component.text("[Farming] Add Soil to the pot before applying ${additive.displayName}!", TextColor.color(0xFF5E5E)))
                playSound(player, "minecraft:entity.villager.no", 0.9f)
                return
            }
            when (additive) {
                AdditiveType.FERTILIZER -> {
                    if (pot.hasFertilizer) {
                        player.sendMessage(Component.text("[Farming] Fertilizer is already applied to this plant!", NamedTextColor.YELLOW))
                        return
                    }
                    pot.hasFertilizer = true
                    consumeOne(player, mainHand)
                    savePots()
                    playSound(player, "minecraft:item.bone_meal.use", 1.2f)
                    block.world.spawnParticle(Particle.HAPPY_VILLAGER, block.location.add(0.5, 1.25, 0.5), 12, 0.28, 0.2, 0.28)
                    player.sendMessage(Component.text("[Fertilizer] Applied! Bud Quality +1 Tier on harvest.", additive.color))
                }
                AdditiveType.PGR -> {
                    if (pot.hasPgr) {
                        player.sendMessage(Component.text("[Farming] PGR is already applied to this plant!", NamedTextColor.YELLOW))
                        return
                    }
                    pot.hasPgr = true
                    consumeOne(player, mainHand)
                    savePots()
                    playSound(player, "minecraft:block.brewing_stand.brew", 1.3f)
                    block.world.spawnParticle(Particle.WITCH, block.location.add(0.5, 1.25, 0.5), 14, 0.28, 0.2, 0.28)
                    player.sendMessage(Component.text("[PGR] Applied! Harvest Yield +4 Buds (Quality -1 Tier).", additive.color))
                }
                AdditiveType.SPEED_GROW -> {
                    if (pot.strain == null) {
                        player.sendMessage(Component.text("[Speed Grow] Plant a Seed first before using Speed Grow!", TextColor.color(0xFF5E5E)))
                        playSound(player, "minecraft:entity.villager.no", 0.9f)
                        return
                    }
                    if (pot.isMature()) {
                        player.sendMessage(Component.text("[Speed Grow] This plant is already fully grown!", NamedTextColor.YELLOW))
                        return
                    }
                    if (pot.hasSpeedGrow) {
                        player.sendMessage(Component.text("[Speed Grow] Speed Grow was already used on this plant!", NamedTextColor.YELLOW))
                        return
                    }
                    pot.hasSpeedGrow = true
                    pot.growthProgress = (pot.growthProgress + 0.50).coerceAtMost(1.0)
                    pot.lastUpdatedMs = nowMs
                    consumeOne(player, mainHand)
                    updateDisplays(pot)
                    savePots()
                    playSound(player, "minecraft:entity.illusioner.cast_spell", 1.45f)
                    block.world.spawnParticle(Particle.ELECTRIC_SPARK, block.location.add(0.5, 1.5, 0.5), 18, 0.3, 0.4, 0.3, 0.05)
                    player.sendMessage(Component.text("[Speed Grow] Boosted growth by +50% instantly! (Quality -1 Tier).", additive.color))
                }
            }
            return
        }

        // C. Watering Can
        if (kind == CustomItemKind.WATERING_CAN) {
            if (!pot.hasSoil) {
                player.sendMessage(Component.text("[Farming] Add Soil to the pot first!", TextColor.color(0xFF5E5E)))
                playSound(player, "minecraft:entity.villager.no", 0.9f)
                return
            }
            if (pot.watered) {
                player.sendMessage(Component.text("[Farming] This pot is already watered.", TextColor.color(0x38BDF8)))
                return
            }
            pot.watered = true
            pot.lastUpdatedMs = nowMs
            updateDisplays(pot)
            savePots()
            playSound(player, "minecraft:item.bucket.empty", 1.25f)
            block.world.spawnParticle(Particle.SPLASH, block.location.add(0.5, 1.1, 0.5), 14, 0.28, 0.1, 0.28)
            player.sendMessage(
                Component.text("[Farming] ", TextColor.color(0x38BDF8), TextDecoration.BOLD)
                    .append(
                        Component.text(
                            if (pot.strain != null) "Watered! Your ${pot.strain!!.displayName} is now growing."
                            else "Soil watered! Hold a Seed and right-click to plant.",
                            NamedTextColor.WHITE
                        ).decoration(TextDecoration.BOLD, false)
                    )
            )
            return
        }

        // D. Planting Seed
        if (kind == CustomItemKind.SEED) {
            if (!pot.hasSoil) {
                player.sendMessage(Component.text("[Farming] You must add Soil first before planting!", TextColor.color(0xFF5E5E)))
                playSound(player, "minecraft:entity.villager.no", 0.9f)
                return
            }
            if (pot.strain != null) {
                player.sendMessage(Component.text("[Farming] Something is already planted in this pot!", NamedTextColor.YELLOW))
                return
            }
            val strain = FarmingItems.getStrain(mainHand) ?: return
            val seedRarity = FarmingItems.getRarity(mainHand)

            pot.strain = strain
            pot.seedRarity = seedRarity
            pot.growthProgress = 0.0
            pot.lastUpdatedMs = nowMs
            consumeOne(player, mainHand)
            updateDisplays(pot)
            savePots()

            playSound(player, "minecraft:item.crop.plant", 1.15f)
            block.world.spawnParticle(Particle.COMPOSTER, block.location.add(0.5, 1.15, 0.5), 10, 0.22, 0.1, 0.22)
            if (!pot.watered) {
                player.sendMessage(
                    Component.text("[Farming] ", TextColor.color(0xFCC860), TextDecoration.BOLD)
                        .append(Component.text("Planted ${strain.displayName}! Pour water with a Watering Can (or Sprinkler) to grow.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
            }
            return
        }

        // E. Harvesting Mature Buds
        if (pot.isMature()) {
            if (kind != CustomItemKind.HARVEST_CUTTER && kind != CustomItemKind.ELECTRIC_TRIMMERS) {
                player.sendMessage(
                    Component.text("[Farming] ", TextColor.color(0xFCC860), TextDecoration.BOLD)
                        .append(Component.text("Hold Plant Trimmers (or Electric Trimmers) in your MAIN HAND to clip the buds!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
                playSound(player, "minecraft:entity.villager.no", 0.9f)
                return
            }

            if (kind == CustomItemKind.ELECTRIC_TRIMMERS) {
                var harvestedCount = 0
                val origin = block.location
                val nearbyMature = pots.values.filter { other ->
                    other.worldName == pot.worldName &&
                        other.isMature() &&
                        other.blockLocation()?.distanceSquared(origin)?.let { it <= 2.6 * 2.6 } == true
                }
                for (target in nearbyMature) {
                    harvestSinglePot(player, target, electric = true)
                    harvestedCount++
                }
                if (harvestedCount > 1) {
                    player.sendMessage(
                        Component.text("[Electric Trimmers] ", TextColor.color(0x38BDF8), TextDecoration.BOLD)
                            .append(Component.text("Swept & harvested $harvestedCount mature plants in one click!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                    )
                }
            } else {
                harvestSinglePot(player, pot, electric = false)
            }
            savePots()
            return
        }

        val statusMsg = when {
            !pot.hasSoil -> "Empty ${if (pot.isGrowTent) "Grow Tent" else "Grow Pot"} — Add Soil first."
            pot.strain == null && !pot.watered -> "${pot.soilType!!.displayName} (${pot.soilUsesRemaining} left) — Hold a Seed to plant."
            pot.strain == null && pot.watered -> "Watered ${pot.soilType!!.displayName} (${pot.soilUsesRemaining} left) — Hold a Seed to plant!"
            !pot.watered -> "${pot.strain!!.displayName} — Needs Water to grow!"
            else -> "${pot.strain!!.displayName} — Stage ${pot.currentStage()}/5 (${(pot.growthProgress * 100).roundToInt()}%)..."
        }
        player.sendMessage(Component.text("[Farming] ", TextColor.color(0xFCC860)).append(Component.text(statusMsg, NamedTextColor.GRAY)))
    }

    private fun harvestSinglePot(player: Player, pot: GrowPotRecord, electric: Boolean) {
        val strain = pot.strain ?: return
        val baseYield = strain.baseYieldMin + rng.nextInt((strain.baseYieldMax - strain.baseYieldMin + 1).coerceAtLeast(1))
        val pgrBonus = if (pot.hasPgr) 4 else 0
        val tentPenalty = if (pot.isGrowTent) -1 else 0
        val totalYield = (baseYield + pgrBonus + tentPenalty).coerceAtLeast(1)

        val qualityShift = (if (pot.hasFertilizer) 1 else 0) + (if (pot.hasPgr) -1 else 0) + (if (pot.hasSpeedGrow) -1 else 0)
        val finalRarity = pot.seedRarity.shift(qualityShift)

        val budStack = FarmingItems.createBud(strain, finalRarity, totalYield)
        val leftovers = player.inventory.addItem(budStack)
        for (extra in leftovers.values) {
            player.world.dropItemNaturally(player.location, extra)
        }

        pot.strain = null
        pot.watered = false
        pot.hasFertilizer = false
        pot.hasPgr = false
        pot.hasSpeedGrow = false
        pot.growthProgress = 0.0

        pot.soilUsesRemaining = (pot.soilUsesRemaining - 1).coerceAtLeast(0)
        if (pot.soilUsesRemaining == 0) {
            pot.soilType = null
        }

        updateDisplays(pot)
        playSound(player, if (electric) "minecraft:entity.bee.loop" else "minecraft:entity.sheep.shear", if (electric) 1.8f else 1.25f)
        pot.blockLocation()?.let { loc ->
            loc.world.spawnParticle(
                if (electric) Particle.ELECTRIC_SPARK else Particle.HAPPY_VILLAGER,
                loc.clone().add(0.5, 1.8, 0.5),
                16, 0.32, 0.32, 0.32, 0.03
            )
        }

        com.northcity.dialog.progression.RankManager.addXp(player, 15, "Harvested ${strain.displayName}")
        val soilNote = if (pot.soilUsesRemaining > 0) " (${pot.soilType!!.displayName}: ${pot.soilUsesRemaining} use(s) left!)" else " (Soil depleted)"
        player.sendMessage(
            Component.text("[Harvest] ", TextColor.color(0x5BFF82), TextDecoration.BOLD)
                .append(Component.text("Clipped ${totalYield}x ${strain.displayName} Buds ", strain.color).decoration(TextDecoration.BOLD, false))
                .append(Component.text("[${finalRarity.displayName}]", finalRarity.color, TextDecoration.BOLD))
                .append(Component.text(soilNote, NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
        )
    }

    private fun advancePotByTimestamp(pot: GrowPotRecord, nowMs: Long) {
        val strain = pot.strain ?: run {
            pot.lastUpdatedMs = nowMs
            return
        }
        if (!pot.watered || pot.growthProgress >= 1.0) {
            pot.lastUpdatedMs = nowMs
            return
        }

        val elapsedSec = ((nowMs - pot.lastUpdatedMs) / 1000.0).coerceAtLeast(0.0)
        pot.lastUpdatedMs = nowMs
        if (elapsedSec <= 0.0) return

        val tentMult = if (pot.isGrowTent) DialogConfig.farming.growTentSpeedBonus else 1.0
        val effectiveGrowSec = (strain.growSeconds / (DialogConfig.farming.growSpeedMultiplier * tentMult)).coerceAtLeast(5.0)
        pot.growthProgress = (pot.growthProgress + (elapsedSec / effectiveGrowSec)).coerceIn(0.0, 1.0)
    }

    private fun tickGrowthAndVisuals() {
        val nowMs = System.currentTimeMillis()
        var anyChanged = false

        for (pot in pots.values) {
            val loc = pot.blockLocation() ?: continue
            if (!loc.world.isChunkLoaded(pot.x shr 4, pot.z shr 4)) continue

            if (loc.block.type == Material.COMPOSTER || loc.block.type == Material.FLOWER_POT) {
                loc.block.setType(Material.BARRIER, false)
            }

            advancePotByTimestamp(pot, nowMs)

            val wantPotKey = desiredPotKey(pot)
            val wantPlantKey = desiredPlantKey(pot)
            val potValid = pot.potDisplayUuid?.let { Bukkit.getEntity(it)?.isValid } == true
            val plantNeeded = pot.strain != null
            val plantValid = !plantNeeded || (pot.plantDisplayUuid?.let { Bukkit.getEntity(it)?.isValid } == true)
            val tentValid = !pot.isGrowTent || (pot.tentDisplayUuid?.let { Bukkit.getEntity(it)?.isValid } == true)

            if (wantPotKey != pot.renderedPotKey || wantPlantKey != pot.renderedPlantKey || !potValid || !plantValid || !tentValid) {
                updateDisplays(pot)
                anyChanged = true
            }

            if (pot.isMature() && rng.nextInt(3) == 0) {
                loc.world.spawnParticle(Particle.HAPPY_VILLAGER, loc.clone().add(0.5, 2.2, 0.5), 1, 0.30, 0.25, 0.30)
            }
        }

        if (anyChanged) savePots()
    }

    private fun desiredPotKey(pot: GrowPotRecord): String = when {
        !pot.hasSoil -> "empty"
        pot.watered -> "soil_wet"
        else -> "soil_dry"
    }

    private fun desiredPlantKey(pot: GrowPotRecord): String {
        val strain = pot.strain ?: return ""
        return "${strain.id}_s${pot.currentStage()}"
    }

    private fun updateDisplays(pot: GrowPotRecord) {
        val loc = pot.blockLocation() ?: return
        if (!loc.world.isChunkLoaded(pot.x shr 4, pot.z shr 4)) return

        val potKey = desiredPotKey(pot)
        val potStack = if (!pot.hasSoil) FarmingItems.createEmptyPotDisplayStack() else FarmingItems.createSoilPotDisplayStack(pot.watered)
        val potScale = if (pot.isGrowTent) 0.72f else 1.0f
        val potY = if (pot.isGrowTent) 0.36 else 0.50

        val existingPot = pot.potDisplayUuid?.let { Bukkit.getEntity(it) as? ItemDisplay }
        if (existingPot != null && existingPot.isValid) {
            existingPot.setItemStack(potStack)
        } else {
            val spawnedPot = spawn3DDisplay(loc.clone().add(0.5, potY, 0.5), potStack, pot.yaw, potScale)
            pot.potDisplayUuid = spawnedPot.uniqueId
        }
        pot.renderedPotKey = potKey

        if (pot.isGrowTent) {
            val existingTent = pot.tentDisplayUuid?.let { Bukkit.getEntity(it) as? ItemDisplay }
            if (existingTent == null || !existingTent.isValid) {
                val tentDisp = spawn3DDisplay(loc.clone().add(0.5, 0.5, 0.5), FarmingItems.createGrowTentDisplayStack(), pot.yaw, 1.02f)
                pot.tentDisplayUuid = tentDisp.uniqueId
            }
        }

        val strain = pot.strain
        if (strain == null) {
            pot.plantDisplayUuid?.let { Bukkit.getEntity(it)?.remove() }
            pot.plantDisplayUuid = null
            pot.renderedPlantKey = ""
            return
        }

        val stage = pot.currentStage()
        val plantKey = "${strain.id}_s$stage"
        val plantStack = FarmingItems.createPlantDisplayStack(strain.cmdForStage(stage))
        val plantScale = if (pot.isGrowTent) 0.72f else 1.0f
        val plantY = if (pot.isGrowTent) 1.08 else 1.50

        val existingPlant = pot.plantDisplayUuid?.let { Bukkit.getEntity(it) as? ItemDisplay }
        if (existingPlant != null && existingPlant.isValid) {
            existingPlant.setItemStack(plantStack)
        } else {
            val spawnedPlant = spawn3DDisplay(loc.clone().add(0.5, plantY, 0.5), plantStack, pot.yaw, plantScale)
            pot.plantDisplayUuid = spawnedPlant.uniqueId
        }
        pot.renderedPlantKey = plantKey
    }

    private fun spawn3DDisplay(spawnLoc: Location, stack: ItemStack, yaw: Float, scale: Float = 1.0f): ItemDisplay {
        return spawnLoc.world.spawn(spawnLoc, ItemDisplay::class.java) { idisp ->
            idisp.setItemStack(stack)
            idisp.itemDisplayTransform = ItemDisplay.ItemDisplayTransform.NONE
            SafeStorage.tagManagedDisplay(idisp)
            idisp.transformation = Transformation(
                Vector3f(0f, 0f, 0f),
                AxisAngle4f(Math.toRadians(yaw.toDouble()).toFloat(), 0f, 1f, 0f),
                Vector3f(scale, scale, scale),
                AxisAngle4f(0f, 0f, 1f, 0f)
            )
        }
    }

    private fun removeAllDisplays(pot: GrowPotRecord) {
        pot.potDisplayUuid?.let { Bukkit.getEntity(it)?.remove() }
        pot.plantDisplayUuid?.let { Bukkit.getEntity(it)?.remove() }
        pot.tentDisplayUuid?.let { Bukkit.getEntity(it)?.remove() }
        pot.potDisplayUuid = null
        pot.plantDisplayUuid = null
        pot.tentDisplayUuid = null
        pot.renderedPotKey = ""
        pot.renderedPlantKey = ""
    }

    private fun tickContextualHolograms() {
        val maxDist = DialogConfig.farming.hologramViewDistance
        val maxDistSq = maxDist * maxDist

        for (player in Bukkit.getOnlinePlayers()) {
            val uuid = player.uniqueId
            val existing = playerPrompts[uuid]
            val targetPot = findLookedAtOrClosestPot(player, maxDist, maxDistSq)

            if (targetPot == null) {
                if (existing != null) {
                    runCatching { existing.display.remove() }
                    playerPrompts.remove(uuid)
                }
                continue
            }

            val promptText = buildPromptForPlayer(player, targetPot)
            if (promptText == null) {
                if (existing != null) {
                    runCatching { existing.display.remove() }
                    playerPrompts.remove(uuid)
                }
                continue
            }

            val stage = targetPot.currentStage()
            val holoHeight = when {
                targetPot.isGrowTent -> 2.45
                stage == 0 -> 1.45
                stage <= 2 -> 2.30
                stage <= 4 -> 2.85
                else -> 3.15
            }
            val holoLoc = targetPot.blockLocation()?.add(0.5, holoHeight, 0.5) ?: continue
            if (existing != null && existing.potKey == targetPot.key && existing.display.isValid) {
                existing.display.text(promptText)
                existing.display.teleport(holoLoc)
            } else {
                existing?.let { runCatching { it.display.remove() } }
                val disp = holoLoc.world.spawn(holoLoc, TextDisplay::class.java) { td ->
                    SafeStorage.tagManagedDisplay(td)
                    td.isVisibleByDefault = false
                    td.billboard = Display.Billboard.CENTER
                    td.isShadowed = true
                    td.backgroundColor = Color.fromARGB(180, 12, 15, 22)
                    td.text(promptText)
                }
                player.showEntity(plugin, disp)
                playerPrompts[uuid] = PotHoloPrompt(targetPot.key, disp)
            }
        }
    }

    private fun findLookedAtOrClosestPot(player: Player, maxDist: Double, maxDistSq: Double): GrowPotRecord? {
        val targetBlock = player.getTargetBlockExact(maxDist.toInt().coerceAtLeast(4))
        if (targetBlock != null) {
            pots[keyOf(targetBlock.world.name, targetBlock.x, targetBlock.y, targetBlock.z)]?.let { return it }
        }

        val pLoc = player.location
        val wName = pLoc.world.name
        var best: GrowPotRecord? = null
        var bestSq = minOf(maxDistSq, 3.2 * 3.2)
        for (pot in pots.values) {
            if (pot.worldName != wName) continue
            val dx = (pot.x + 0.5) - pLoc.x
            val dy = (pot.y + 0.5) - pLoc.y
            val dz = (pot.z + 0.5) - pLoc.z
            val dSq = dx * dx + dy * dy + dz * dz
            if (dSq < bestSq) {
                bestSq = dSq
                best = pot
            }
        }
        return best
    }

    private fun additivesTag(pot: GrowPotRecord): String {
        val parts = mutableListOf<String>()
        if (pot.isGrowTent) parts.add("⚡Tent")
        if (pot.hasFertilizer) parts.add("+Fert")
        if (pot.hasPgr) parts.add("+PGR")
        if (pot.hasSpeedGrow) parts.add("+Speed")
        return if (parts.isEmpty()) "" else " [${parts.joinToString(" ")}]"
    }

    private fun buildPromptForPlayer(player: Player, pot: GrowPotRecord): Component? {
        val mainHand = player.inventory.itemInMainHand
        val kind = FarmingItems.getKind(mainHand)
        val unitLabel = if (pot.isGrowTent) "Grow Tent" else "Grow Pot"

        if (kind == CustomItemKind.SEED) {
            if (!pot.hasSoil) {
                return Component.text("Add Soil First!", TextColor.color(0xFF5E5E), TextDecoration.BOLD)
            }
            if (pot.strain == null) {
                val strain = FarmingItems.getStrain(mainHand)
                val label = strain?.displayName ?: "Seed"
                return Component.text("Right-Click to plant", TextColor.color(0x5BFF82), TextDecoration.BOLD)
                    .append(Component.newline())
                    .append(Component.text(label, strain?.color ?: NamedTextColor.WHITE))
            }
        }

        val heldAdditive = FarmingItems.getAdditiveType(mainHand)
        if (heldAdditive != null && pot.hasSoil && !pot.isMature()) {
            return Component.text("Right-Click to apply ${heldAdditive.displayName}", heldAdditive.color, TextDecoration.BOLD)
        }

        if (!pot.hasSoil) {
            val heldSoil = FarmingItems.getSoilType(mainHand)
            return if (heldSoil != null) {
                Component.text("Right-Click to add ${heldSoil.displayName}", heldSoil.color, TextDecoration.BOLD)
            } else {
                Component.text("$unitLabel (Empty)", NamedTextColor.GRAY)
                    .append(Component.newline())
                    .append(Component.text("Needs Soil (Basic / Long-Life / Extra)", TextColor.color(0xFCC860)))
            }
        }

        val soilBadge = "${pot.soilType!!.displayName} (${pot.soilUsesRemaining}/${pot.soilType!!.maxUses})"
        if (pot.strain == null) {
            val waterLine = if (pot.watered) {
                Component.text("Watered ✓ • Hold a Seed to plant", TextColor.color(0x38BDF8))
            } else {
                Component.text("Hold Seed to plant (Water optional now)", NamedTextColor.GRAY)
            }
            return Component.text("$soilBadge${additivesTag(pot)}", TextColor.color(0xFCC860), TextDecoration.BOLD)
                .append(Component.newline())
                .append(waterLine)
        }

        val strain = pot.strain!!
        if (pot.isMature()) {
            return if (kind == CustomItemKind.HARVEST_CUTTER || kind == CustomItemKind.ELECTRIC_TRIMMERS) {
                Component.text("✔ BUDS READY — Right-Click to Trim!", TextColor.color(0x5BFF82), TextDecoration.BOLD)
                    .append(Component.newline())
                    .append(Component.text("${strain.displayName}${additivesTag(pot)}", strain.color))
            } else {
                Component.text("✔ BUDS GROWN (${strain.displayName})", strain.color, TextDecoration.BOLD)
                    .append(Component.newline())
                    .append(Component.text("Hold Plant Trimmers in main hand!", TextColor.color(0xFCC860)))
            }
        }

        if (!pot.watered) {
            return Component.text("${strain.displayName}${additivesTag(pot)}", strain.color, TextDecoration.BOLD)
                .append(Component.newline())
                .append(Component.text("💧 Needs Water to grow!", TextColor.color(0x38BDF8), TextDecoration.BOLD))
        }

        val pct = (pot.growthProgress * 100.0).roundToInt().coerceIn(0, 99)
        val filled = (pct / 10).coerceIn(0, 10)
        return Component.text("${strain.displayName} ", strain.color, TextDecoration.BOLD)
            .append(Component.text("S${pot.currentStage()}/5 ($pct%)${additivesTag(pot)}", TextColor.color(0xFCC860), TextDecoration.BOLD))
            .append(Component.newline())
            .append(Component.text("█".repeat(filled), TextColor.color(0x5BFF82)))
            .append(Component.text("░".repeat(10 - filled), TextColor.color(0x475569)))
    }

    private fun consumeOne(player: Player, stack: ItemStack) {
        if (player.gameMode == GameMode.CREATIVE) return
        if (stack.amount <= 1) {
            player.inventory.setItemInMainHand(null)
        } else {
            stack.amount -= 1
        }
    }

    private fun playSound(player: Player, id: String, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key(id), Sound.Source.MASTER, 0.7f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        playerPrompts.remove(event.player.uniqueId)?.let { runCatching { it.display.remove() } }
    }

    private fun loadPots() {
        pots.clear()
        val yaml = SafeStorage.loadYaml(saveFile)
        val sec = yaml.getConfigurationSection("pots") ?: return
        for (k in sec.getKeys(false)) {
            val s = sec.getConfigurationSection(k) ?: continue
            val w = s.getString("world") ?: continue
            val x = s.getInt("x")
            val y = s.getInt("y")
            val z = s.getInt("z")
            val fullKey = keyOf(w, x, y, z)

            val savedSoil = SoilType.parse(s.getString("soil-type"))
                ?: if (s.getBoolean("has-soil", false)) SoilType.BASIC else null
            val savedUses = if (s.contains("soil-uses")) s.getInt("soil-uses", 0) else (savedSoil?.maxUses ?: 0)
            val savedFert = s.getBoolean("has-fertilizer", s.getBoolean("premium-soil", false))

            pots[fullKey] = GrowPotRecord(
                key = fullKey,
                worldName = w,
                x = x, y = y, z = z,
                yaw = s.getDouble("yaw", 0.0).toFloat(),
                isGrowTent = s.getBoolean("is-grow-tent", false),
                soilType = savedSoil,
                soilUsesRemaining = savedUses,
                hasFertilizer = savedFert,
                hasPgr = s.getBoolean("has-pgr", false),
                hasSpeedGrow = s.getBoolean("has-speed-grow", false),
                watered = s.getBoolean("watered", false),
                strain = StrainType.parse(s.getString("strain")),
                seedRarity = ProductRarity.parse(s.getString("rarity")),
                growthProgress = s.getDouble("progress", 0.0).coerceIn(0.0, 1.0),
                lastUpdatedMs = s.getLong("last-updated-ms", System.currentTimeMillis())
            )
        }
    }

    fun savePots() {
        val yaml = YamlConfiguration()
        for ((k, pot) in pots) {
            val safe = k.replace(":", "__")
            val p = "pots.$safe"
            yaml.set("$p.world", pot.worldName)
            yaml.set("$p.x", pot.x)
            yaml.set("$p.y", pot.y)
            yaml.set("$p.z", pot.z)
            yaml.set("$p.yaw", pot.yaw.toDouble())
            yaml.set("$p.is-grow-tent", pot.isGrowTent)
            yaml.set("$p.soil-type", pot.soilType?.id)
            yaml.set("$p.soil-uses", pot.soilUsesRemaining)
            yaml.set("$p.has-fertilizer", pot.hasFertilizer)
            yaml.set("$p.has-pgr", pot.hasPgr)
            yaml.set("$p.has-speed-grow", pot.hasSpeedGrow)
            yaml.set("$p.watered", pot.watered)
            yaml.set("$p.strain", pot.strain?.id)
            yaml.set("$p.rarity", pot.seedRarity.id)
            yaml.set("$p.progress", pot.growthProgress)
            yaml.set("$p.last-updated-ms", pot.lastUpdatedMs)
        }
        SafeStorage.saveYamlAsync(saveFile, yaml)
    }
}
