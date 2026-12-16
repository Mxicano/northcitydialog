package com.northcity.dialog.furniture

import com.northcity.dialog.util.SafeStorage
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.Player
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
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import org.bukkit.util.Transformation
import org.joml.AxisAngle4f
import org.joml.Vector3f
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class PlantDecoType(
    val id: String,
    val displayName: String,
    val cmd: Int,
    val yOffset: Double = 0.50
) {
    BIG_BONSAI("big_bonsai", "Big Bonsai", 2001, 0.50),
    BIG_BOWHEMP("big_bowhemp", "Big Bowhemp", 2002, 0.50),
    BIG_CACTUS("big_cactus", "Big Cactus", 2003, 0.50),
    BIG_FICUSTREE("big_ficustree", "Big Ficus Tree", 2004, 0.50),
    BIG_FIDDLELEAFFIG("big_fiddleleaffig", "Big Fiddle Leaf Fig", 2005, 0.50),
    BIG_FIR("big_fir", "Big Fir", 2006, 0.75),
    BIG_MONSTERA("big_monstera", "Big Monstera", 2007, 0.50),
    BIG_SAGOPALM("big_sagopalm", "Big Sago Palm", 2008, 0.50),
    BIGBOX_TULIPS("bigbox_tulips", "Large Tulip Planter", 2009, 0.50),
    BIGBOX_VIOLETS("bigbox_violets", "Large Violet Planter", 2010, 0.50),
    BOX_TULIPS("box_tulips", "Tulip Planter Box", 2011, 0.50),
    BOX_VIOLETS("box_violets", "Violet Planter Box", 2012, 0.50),
    HANGING_DAISY("hanging_daisy", "Hanging Daisy", 2013, 0.25),
    HANGING_POTHOS("hanging_pothos", "Hanging Pothos", 2014, 0.25),
    SMALL_ARALIA("small_aralia", "Small Aralia", 2015, 0.50),
    SMALL_FIR("small_fir", "Small Fir", 2016, 0.50),
    SMALL_TULIP("small_tulip", "Small Tulip Pot", 2017, 0.50),
    SMALL_VIOLET("small_violet", "Small Violet Pot", 2018, 0.50),
    VINES_FLOWERING("vines_flowering", "Flowering Vines", 2019, 0.50);

    companion object {
        fun parse(raw: String?): PlantDecoType? {
            if (raw.isNullOrBlank()) return null
            val norm = raw.trim().lowercase().removePrefix("plants_")
            return entries.firstOrNull { it.id == norm || it.name.equals(norm, ignoreCase = true) }
        }
    }
}

data class PlacedDecoPlant(
    val key: String,
    val type: PlantDecoType,
    val worldName: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val yaw: Float,
    var displayUuid: UUID? = null
) {
    fun blockLocation(): Location? {
        val w = Bukkit.getWorld(worldName) ?: return null
        return Location(w, x.toDouble(), y.toDouble(), z.toDouble())
    }
}

object PlantFurnitureManager : Listener {
    private val placed = ConcurrentHashMap<String, PlacedDecoPlant>()

    private lateinit var plugin: Plugin
    private lateinit var decoKey: NamespacedKey
    private lateinit var saveFile: File
    private var tickTask: BukkitTask? = null

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.decoKey = NamespacedKey(plugin, "nc_plant_deco")
        this.saveFile = File(plugin.dataFolder, "plant_furniture.yml")
        loadAll()
        Bukkit.getPluginManager().registerEvents(this, plugin)

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            ensureDisplaysLoaded()
        }, 20L, 40L)
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        saveAll()
        for (item in placed.values) {
            item.displayUuid?.let { Bukkit.getEntity(it)?.remove() }
            item.displayUuid = null
        }
        placed.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun count(): Int = placed.size
    fun hasPlantAt(worldName: String, x: Int, y: Int, z: Int): Boolean = placed.containsKey(keyOf(worldName, x, y, z))

    @Suppress("DEPRECATION")
    fun createItem(type: PlantDecoType, amount: Int = 1): ItemStack = ItemStack(Material.FLOWER_POT, amount).apply {
        editMeta { m ->
            m.setCustomModelData(type.cmd)
            m.displayName(Component.text(type.displayName, TextColor.color(0x7CD676), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(
                listOf(
                    Component.text("North City 3D Plant Furniture", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("Place anywhere • Shift+Left-Click to pick up", TextColor.color(0xFCC860)).decoration(TextDecoration.ITALIC, false)
                )
            )
            m.persistentDataContainer.set(decoKey, PersistentDataType.STRING, type.id)
        }
    }

    fun getDecoType(stack: ItemStack?): PlantDecoType? {
        val raw = stack?.itemMeta?.persistentDataContainer?.get(decoKey, PersistentDataType.STRING) ?: return null
        return PlantDecoType.parse(raw)
    }

    private fun keyOf(w: String, x: Int, y: Int, z: Int): String = "$w:$x:$y:$z"

    private fun snapYaw90(rawYaw: Float): Float {
        val norm = ((rawYaw % 360f) + 360f) % 360f
        return (Math.round(norm / 90f) * 90f) % 360f
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onPlace(event: BlockPlaceEvent) {
        val type = getDecoType(event.itemInHand) ?: return
        val block = event.blockPlaced
        val k = keyOf(block.world.name, block.x, block.y, block.z)
        val yaw = snapYaw90(event.player.location.yaw + 180f)

        val record = PlacedDecoPlant(k, type, block.world.name, block.x, block.y, block.z, yaw)
        placed[k] = record

        Bukkit.getScheduler().runTask(plugin, Runnable {
            block.setType(Material.BARRIER, false)
            spawnDisplay(record)
        })
        saveAll()
        playSound(event.player, "minecraft:block.azalea.place", 1.1f)
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onCreativeBreak(event: BlockBreakEvent) {
        val b = event.block
        val k = keyOf(b.world.name, b.x, b.y, b.z)
        val rec = placed.remove(k) ?: return
        rec.displayUuid?.let { Bukkit.getEntity(it)?.remove() }
        saveAll()
        event.isDropItems = false
        if (event.player.gameMode != GameMode.CREATIVE) {
            b.world.dropItemNaturally(b.location.add(0.5, 0.5, 0.5), createItem(rec.type, 1))
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onLeftClickPickup(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        if (event.action != Action.LEFT_CLICK_BLOCK) return
        val b = event.clickedBlock ?: return
        val k = keyOf(b.world.name, b.x, b.y, b.z)
        val rec = placed[k] ?: return
        val player = event.player
        if (player.gameMode == GameMode.CREATIVE) return

        if (player.isSneaking) {
            event.isCancelled = true
            placed.remove(k)
            rec.displayUuid?.let { Bukkit.getEntity(it)?.remove() }
            b.setType(Material.AIR, false)
            saveAll()
            val leftovers = player.inventory.addItem(createItem(rec.type, 1))
            for (extra in leftovers.values) {
                player.world.dropItemNaturally(player.location, extra)
            }
            playSound(player, "minecraft:block.azalea.break", 1.0f)
        } else {
            player.sendActionBar(Component.text("Hold [SHIFT] + Left-Click to pick up ${rec.type.displayName}", TextColor.color(0xFCC860)))
        }
    }

    private fun ensureDisplaysLoaded() {
        for (rec in placed.values) {
            val loc = rec.blockLocation() ?: continue
            if (!loc.world.isChunkLoaded(rec.x shr 4, rec.z shr 4)) continue
            val valid = rec.displayUuid?.let { Bukkit.getEntity(it)?.isValid } == true
            if (!valid) {
                spawnDisplay(rec)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun spawnDisplay(rec: PlacedDecoPlant) {
        val loc = rec.blockLocation() ?: return
        if (!loc.world.isChunkLoaded(rec.x shr 4, rec.z shr 4)) return

        rec.displayUuid?.let { Bukkit.getEntity(it)?.remove() }
        val stack = ItemStack(Material.FLOWER_POT, 1).apply {
            editMeta { it.setCustomModelData(rec.type.cmd) }
        }
        val spawnLoc = loc.clone().add(0.5, rec.type.yOffset, 0.5)
        val disp = loc.world.spawn(spawnLoc, ItemDisplay::class.java) { idisp ->
            idisp.setItemStack(stack)
            idisp.itemDisplayTransform = ItemDisplay.ItemDisplayTransform.NONE
            SafeStorage.tagManagedDisplay(idisp)
            idisp.transformation = Transformation(
                Vector3f(0f, 0f, 0f),
                AxisAngle4f(Math.toRadians(rec.yaw.toDouble()).toFloat(), 0f, 1f, 0f),
                Vector3f(1.0f, 1.0f, 1.0f),
                AxisAngle4f(0f, 0f, 1f, 0f)
            )
        }
        rec.displayUuid = disp.uniqueId
    }

    private fun playSound(player: Player, id: String, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key(id), Sound.Source.MASTER, 0.7f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }

    private fun loadAll() {
        placed.clear()
        val yaml = SafeStorage.loadYaml(saveFile)
        val sec = yaml.getConfigurationSection("plants") ?: return
        for (k in sec.getKeys(false)) {
            val s = sec.getConfigurationSection(k) ?: continue
            val type = PlantDecoType.parse(s.getString("type")) ?: continue
            val w = s.getString("world") ?: continue
            val x = s.getInt("x")
            val y = s.getInt("y")
            val z = s.getInt("z")
            val yaw = s.getDouble("yaw", 0.0).toFloat()
            val fullKey = keyOf(w, x, y, z)
            placed[fullKey] = PlacedDecoPlant(fullKey, type, w, x, y, z, yaw)
        }
    }

    private fun saveAll() {
        val yaml = YamlConfiguration()
        for ((k, rec) in placed) {
            val safe = k.replace(":", "__")
            val p = "plants.$safe"
            yaml.set("$p.type", rec.type.id)
            yaml.set("$p.world", rec.worldName)
            yaml.set("$p.x", rec.x)
            yaml.set("$p.y", rec.y)
            yaml.set("$p.z", rec.z)
            yaml.set("$p.yaw", rec.yaw.toDouble())
        }
        SafeStorage.saveYamlAsync(saveFile, yaml)
    }
}
