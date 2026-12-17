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
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Directional
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Display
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
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class AutoUnitType(
    val id: String,
    val displayName: String,
    val color: TextColor,
    val itemKind: CustomItemKind
) {
    POT_SPRINKLER("pot_sprinkler", "Pot Sprinkler", TextColor.color(0x38BDF8), CustomItemKind.POT_SPRINKLER),
    BIG_SPRINKLER("big_sprinkler", "Big Sprinkler", TextColor.color(0xFACC15), CustomItemKind.BIG_SPRINKLER),
    SOIL_POURER("soil_pourer", "Soil Pourer", TextColor.color(0xFCC860), CustomItemKind.SOIL_POURER);

    companion object {
        fun fromKind(kind: CustomItemKind?): AutoUnitType? = entries.firstOrNull { it.itemKind == kind }
        fun parse(raw: String?): AutoUnitType? = entries.firstOrNull { it.id.equals(raw, ignoreCase = true) }
    }
}

data class PlacedAutoUnit(
    val key: String,
    val type: AutoUnitType,
    val worldName: String,
    val x: Int,
    val y: Int,
    val z: Int,
    var storedSoilType: SoilType? = null,
    var storedSoilCount: Int = 0,
    var lastPulseMs: Long = 0L,
    var holoUuid: UUID? = null
) {
    fun blockLocation(): Location? {
        val w = Bukkit.getWorld(worldName) ?: return null
        return Location(w, x.toDouble(), y.toDouble(), z.toDouble())
    }
}

object FarmingAutomationManager : Listener {
    private const val MAX_POURER_SOIL = 30
    private val CARDINAL_OFFSETS = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
    private val SURROUND_8_OFFSETS = listOf(
        1 to 0, -1 to 0, 0 to 1, 0 to -1,
        1 to 1, 1 to -1, -1 to 1, -1 to -1
    )

    private val units = ConcurrentHashMap<String, PlacedAutoUnit>()
    private lateinit var plugin: Plugin
    private lateinit var saveFile: File
    private var tickTask: BukkitTask? = null

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.saveFile = File(plugin.dataFolder, "farming_automation.yml")
        loadAll()
        Bukkit.getPluginManager().registerEvents(this, plugin)

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickAutomation()
        }, 20L, 20L)
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        saveAll()
        for (u in units.values) {
            u.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
            u.holoUuid = null
        }
        units.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun count(): Int = units.size
    fun hasUnitAt(worldName: String, x: Int, y: Int, z: Int): Boolean = units.containsKey(keyOf(worldName, x, y, z))

    private fun keyOf(w: String, x: Int, y: Int, z: Int): String = "$w:$x:$y:$z"

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onPlace(event: BlockPlaceEvent) {
        if (!DialogConfig.farming.enabled) return
        val unitType = AutoUnitType.fromKind(FarmingItems.getKind(event.itemInHand)) ?: return
        val player = event.player

        if (DialogConfig.farming.onlyInProperties &&
            !player.world.name.equals(DialogConfig.properties.worldName, ignoreCase = true) &&
            !(com.northcity.dialog.util.AdminPermissions.isAdmin(player, com.northcity.dialog.util.AdminPermissions.BYPASS) && player.isSneaking)
        ) {
            event.isCancelled = true
            player.sendMessage(Component.text("[Farming] Place farming automation units inside your property!", TextColor.color(0xFF5E5E)))
            return
        }

        val b = event.blockPlaced
        val k = keyOf(b.world.name, b.x, b.y, b.z)

        Bukkit.getScheduler().runTask(plugin, Runnable {
            if (unitType == AutoUnitType.SOIL_POURER) {
                b.setType(Material.HOPPER, false)
            } else {
                b.setType(Material.DISPENSER, false)
                (b.blockData as? Directional)?.let { dir ->
                    dir.facing = BlockFace.UP
                    b.setBlockData(dir, false)
                }
            }
        })

        val rec = PlacedAutoUnit(k, unitType, b.world.name, b.x, b.y, b.z)
        units[k] = rec
        updateHologram(rec)
        saveAll()
        playSound(player, "minecraft:block.copper.place", 1.25f)
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onBreak(event: BlockBreakEvent) {
        val b = event.block
        val k = keyOf(b.world.name, b.x, b.y, b.z)
        val unit = units.remove(k) ?: return

        unit.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
        saveAll()
        event.isDropItems = false

        val dropItem = when (unit.type) {
            AutoUnitType.POT_SPRINKLER -> FarmingItems.createPotSprinkler(1)
            AutoUnitType.BIG_SPRINKLER -> FarmingItems.createBigSprinkler(1)
            AutoUnitType.SOIL_POURER -> FarmingItems.createSoilPourer(1)
        }
        val loc = b.location.add(0.5, 0.5, 0.5)
        b.world.dropItemNaturally(loc, dropItem)
        if (unit.storedSoilType != null && unit.storedSoilCount > 0) {
            b.world.dropItemNaturally(loc, FarmingItems.createSoil(unit.storedSoilType!!, unit.storedSoilCount))
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onInteract(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        if (event.action != Action.RIGHT_CLICK_BLOCK) return
        val b = event.clickedBlock ?: return
        val k = keyOf(b.world.name, b.x, b.y, b.z)
        val unit = units[k] ?: return

        event.isCancelled = true
        val player = event.player

        if (unit.type == AutoUnitType.SOIL_POURER) {
            val hand = player.inventory.itemInMainHand
            val heldSoil = FarmingItems.getSoilType(hand)
            if (heldSoil != null) {
                if (unit.storedSoilCount > 0 && unit.storedSoilType != null && unit.storedSoilType != heldSoil) {
                    player.sendMessage(Component.text("[Soil Pourer] Already loaded with ${unit.storedSoilType!!.displayName}. Wait until it empties first.", NamedTextColor.YELLOW))
                    return
                }
                val spaceLeft = MAX_POURER_SOIL - unit.storedSoilCount
                if (spaceLeft <= 0) {
                    player.sendMessage(Component.text("[Soil Pourer] Hopper is full ($MAX_POURER_SOIL/$MAX_POURER_SOIL)!", NamedTextColor.YELLOW))
                    return
                }
                val toLoad = hand.amount.coerceAtMost(spaceLeft)
                consumeAmount(player, hand, toLoad)
                unit.storedSoilType = heldSoil
                unit.storedSoilCount += toLoad
                updateHologram(unit)
                saveAll()
                playSound(player, "minecraft:block.rooted_dirt.place", 1.2f)
                player.sendMessage(Component.text("[Soil Pourer] Loaded ${toLoad}x ${heldSoil.displayName} (${unit.storedSoilCount}/$MAX_POURER_SOIL).", heldSoil.color))
                triggerPourerPulse(unit)
                return
            }

            val filled = triggerPourerPulse(unit)
            if (filled > 0) {
                playSound(player, "minecraft:block.rooted_dirt.place", 1.1f)
                player.sendMessage(Component.text("[Soil Pourer] Refilled $filled adjacent pot(s)!", NamedTextColor.GREEN))
            } else {
                player.sendMessage(Component.text("[Soil Pourer] Right-click with Soil bags to load (${unit.storedSoilCount}/$MAX_POURER_SOIL).", NamedTextColor.GRAY))
            }
            return
        }

        val watered = triggerSprinklerPulse(unit)
        playSound(player, "minecraft:weather.rain", 1.4f)
        player.sendMessage(
            Component.text("[${unit.type.displayName}] ", unit.type.color, TextDecoration.BOLD)
                .append(
                    Component.text(
                        if (watered > 0) "Watered $watered surrounding pot(s)!" else "Sprayed area (all nearby pots are already watered or empty).",
                        NamedTextColor.WHITE
                    ).decoration(TextDecoration.BOLD, false)
                )
        )
    }

    private fun tickAutomation() {
        val nowMs = System.currentTimeMillis()
        val spIntervalMs = DialogConfig.farming.sprinklerIntervalSeconds * 1000L
        val pourIntervalMs = DialogConfig.farming.soilPourerIntervalSeconds * 1000L

        for (unit in units.values) {
            val loc = unit.blockLocation() ?: continue
            if (!loc.world.isChunkLoaded(unit.x shr 4, unit.z shr 4)) {
                unit.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
                unit.holoUuid = null
                continue
            }

            updateHologram(unit)
            val interval = if (unit.type == AutoUnitType.SOIL_POURER) pourIntervalMs else spIntervalMs
            if (nowMs - unit.lastPulseMs < interval) continue
            unit.lastPulseMs = nowMs

            if (unit.type == AutoUnitType.SOIL_POURER) {
                triggerPourerPulse(unit)
            } else {
                triggerSprinklerPulse(unit)
            }
        }
    }

    private fun triggerSprinklerPulse(unit: PlacedAutoUnit): Int {
        val loc = unit.blockLocation() ?: return 0
        val offsets = if (unit.type == AutoUnitType.BIG_SPRINKLER) SURROUND_8_OFFSETS else CARDINAL_OFFSETS
        var wateredCount = 0

        for ((dx, dz) in offsets) {
            val pot = FarmingManager.getPotAt(unit.worldName, unit.x + dx, unit.y, unit.z + dz) ?: continue
            if (FarmingManager.waterPotFromAutomation(pot)) {
                wateredCount++
            }
        }

        if (wateredCount > 0) {
            val radius = if (unit.type == AutoUnitType.BIG_SPRINKLER) 0.9 else 0.5
            loc.world.spawnParticle(Particle.SPLASH, loc.clone().add(0.5, 1.15, 0.5), 18, radius, 0.15, radius)
        }
        return wateredCount
    }

    private fun triggerPourerPulse(unit: PlacedAutoUnit): Int {
        val soilType = unit.storedSoilType ?: return 0
        if (unit.storedSoilCount <= 0) return 0

        var filled = 0
        for ((dx, dz) in CARDINAL_OFFSETS) {
            if (unit.storedSoilCount <= 0) break
            val pot = FarmingManager.getPotAt(unit.worldName, unit.x + dx, unit.y, unit.z + dz) ?: continue
            if (FarmingManager.fillSoilFromAutomation(pot, soilType)) {
                unit.storedSoilCount--
                if (unit.storedSoilCount <= 0) {
                    unit.storedSoilCount = 0
                    unit.storedSoilType = null
                }
                filled++
            }
        }

        if (filled > 0) {
            updateHologram(unit)
            saveAll()
        }
        return filled
    }

    private fun updateHologram(unit: PlacedAutoUnit) {
        val loc = unit.blockLocation() ?: return
        if (!loc.world.isChunkLoaded(unit.x shr 4, unit.z shr 4)) return

        val text = when (unit.type) {
            AutoUnitType.POT_SPRINKLER -> Component.text("💧 Pot Sprinkler", unit.type.color, TextDecoration.BOLD)
                .append(Component.newline())
                .append(Component.text("Auto-waters 4 adjacent pots", NamedTextColor.GRAY))
            AutoUnitType.BIG_SPRINKLER -> Component.text("💧 Big Sprinkler", unit.type.color, TextDecoration.BOLD)
                .append(Component.newline())
                .append(Component.text("Auto-waters 8 surrounding pots (3x3)", NamedTextColor.GRAY))
            AutoUnitType.SOIL_POURER -> {
                val stockLine = if (unit.storedSoilType != null && unit.storedSoilCount > 0) {
                    Component.text("${unit.storedSoilCount}x ${unit.storedSoilType!!.displayName}", unit.storedSoilType!!.color)
                } else {
                    Component.text("Empty • Right-Click w/ Soil", NamedTextColor.GRAY)
                }
                Component.text("⚙ Soil Pourer", unit.type.color, TextDecoration.BOLD)
                    .append(Component.newline())
                    .append(stockLine)
            }
        }

        val existing = unit.holoUuid?.let { Bukkit.getEntity(it) as? TextDisplay }
        if (existing != null && existing.isValid) {
            existing.text(text)
            return
        }

        val disp = loc.world.spawn(loc.clone().add(0.5, 1.35, 0.5), TextDisplay::class.java) { td ->
            SafeStorage.tagManagedDisplay(td)
            td.billboard = Display.Billboard.CENTER
            td.isShadowed = true
            td.backgroundColor = Color.fromARGB(175, 12, 15, 22)
            td.text(text)
        }
        unit.holoUuid = disp.uniqueId
    }

    private fun consumeAmount(player: Player, stack: ItemStack, amount: Int) {
        if (player.gameMode == GameMode.CREATIVE) return
        if (stack.amount <= amount) {
            player.inventory.setItemInMainHand(null)
        } else {
            stack.amount -= amount
        }
    }

    private fun playSound(player: Player, id: String, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key(id), Sound.Source.MASTER, 0.7f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }

    private fun loadAll() {
        units.clear()
        val yaml = SafeStorage.loadYaml(saveFile)
        val sec = yaml.getConfigurationSection("units") ?: return
        for (k in sec.getKeys(false)) {
            val s = sec.getConfigurationSection(k) ?: continue
            val type = AutoUnitType.parse(s.getString("type")) ?: continue
            val w = s.getString("world") ?: continue
            val x = s.getInt("x")
            val y = s.getInt("y")
            val z = s.getInt("z")
            val fullKey = keyOf(w, x, y, z)
            units[fullKey] = PlacedAutoUnit(
                key = fullKey,
                type = type,
                worldName = w,
                x = x, y = y, z = z,
                storedSoilType = SoilType.parse(s.getString("soil-type")),
                storedSoilCount = s.getInt("soil-count", 0).coerceIn(0, MAX_POURER_SOIL)
            )
        }
    }

    fun saveAll() {
        val yaml = YamlConfiguration()
        for ((k, u) in units) {
            val safe = k.replace(":", "__")
            val p = "units.$safe"
            yaml.set("$p.type", u.type.id)
            yaml.set("$p.world", u.worldName)
            yaml.set("$p.x", u.x)
            yaml.set("$p.y", u.y)
            yaml.set("$p.z", u.z)
            yaml.set("$p.soil-type", u.storedSoilType?.id)
            yaml.set("$p.soil-count", u.storedSoilCount)
        }
        SafeStorage.saveYamlAsync(saveFile, yaml)
    }
}
