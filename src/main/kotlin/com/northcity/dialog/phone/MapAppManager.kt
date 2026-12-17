package com.northcity.dialog.phone

import com.northcity.dialog.compat.WorldGuardHook
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.sales.DealerManager
import com.northcity.dialog.shop.ShopManager
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.MapMeta
import org.bukkit.map.MapCanvas
import org.bukkit.map.MapCursor
import org.bukkit.map.MapCursorCollection
import org.bukkit.map.MapRenderer
import org.bukkit.map.MapView
import org.bukkit.plugin.Plugin
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

class MapMenuHolder(
    val page: Int = 0,
    val slotPoiMap: MutableMap<Int, MapPoi> = mutableMapOf()
) : InventoryHolder {
    lateinit var inv: Inventory
    override fun getInventory(): Inventory = inv
}

object MapAppManager : Listener {
    private val ACCENT = TextColor.color(0xFCC860)
    private val BLUE = TextColor.color(0x58C4F6)
    private val GREEN = TextColor.color(0x5BFF82)
    private val PURPLE = TextColor.color(0xC87DFF)
    private val RED = TextColor.color(0xFF5E5E)

    private val customPois = ConcurrentHashMap<String, MapPoi>()
    private lateinit var plugin: Plugin
    private lateinit var poisFile: File

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.poisFile = File(plugin.dataFolder, "map_pois.yml")
        loadPois()
        Bukkit.getPluginManager().registerEvents(this, plugin)
    }

    fun shutdown() {
        savePois()
        customPois.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun addPoi(id: String, category: String, label: String, loc: Location): MapPoi {
        val clean = id.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "_")
        val rec = MapPoi(clean, label.ifBlank { clean }, category.lowercase(), loc.world.name, loc.x, loc.y, loc.z)
        customPois[clean] = rec
        savePois()
        return rec
    }

    fun removePoi(id: String): Boolean {
        val ok = customPois.remove(id.trim().lowercase()) != null
        if (ok) savePois()
        return ok
    }

    fun allCustomPois(): List<MapPoi> = customPois.values.sortedBy { it.id }

    /**
     * Collects ALL live map markers in the player's world:
     * - Custom admin Map POIs
     * - All spawned Shops
     * - All spawned Dealers
     * - All Dead-Drop Stashes
     * - All Admin Meetup Spots
     */
    fun collectWorldMarkers(worldName: String): List<MapPoi> {
        val out = mutableListOf<MapPoi>()
        for (poi in customPois.values) {
            if (poi.worldName.equals(worldName, ignoreCase = true)) out.add(poi)
        }
        for (sp in ShopManager.allSpawnedNpcs()) {
            if (sp.worldName.equals(worldName, ignoreCase = true)) {
                val title = ShopManager.getShop(sp.shopId)?.title ?: sp.displayName
                out.add(MapPoi("shop_${sp.shopId}", title, "shop", sp.worldName, sp.x, sp.y, sp.z))
            }
        }
        for (dl in DealerManager.allSpawnedNpcs()) {
            if (dl.worldName.equals(worldName, ignoreCase = true)) {
                out.add(MapPoi("dealer_${dl.dealerId}", dl.displayName, "dealer", dl.worldName, dl.x, dl.y, dl.z))
            }
        }
        for (st in SupplierManager.allStashes()) {
            if (st.worldName.equals(worldName, ignoreCase = true)) {
                out.add(MapPoi("stash_${st.id}", "Stash: ${st.label}", "stash", st.worldName, st.x.toDouble(), st.y.toDouble(), st.z.toDouble()))
            }
        }
        for (ps in SupplierPaymentStashManager.allPayStashes()) {
            if (ps.worldName.equals(worldName, ignoreCase = true)) {
                out.add(MapPoi("pay_${ps.id}", "Pay: ${ps.label}", "stash", ps.worldName, ps.x.toDouble(), ps.y.toDouble(), ps.z.toDouble()))
            }
        }
        for (mt in SupplierManager.allMeetupSpots()) {
            if (mt.worldName.equals(worldName, ignoreCase = true)) {
                out.add(MapPoi("meetup_${mt.id}", "Meetup: ${mt.label}", "meetup", mt.worldName, mt.x, mt.y, mt.z))
            }
        }
        return out
    }

    // ==========================================================
    // 1. Interactive City Map GUI (Open via /map OR Phone -> Map App)
    // ==========================================================
    @Suppress("DEPRECATION")
    fun openMapGui(player: Player, page: Int = 0) {
        val markers = collectWorldMarkers(player.world.name).sortedBy { poi ->
            val dx = poi.x - player.location.x
            val dz = poi.z - player.location.z
            dx * dx + dz * dz
        }
        val perPage = PhoneUiHelper.GRID_15_SLOTS.size
        val totalPages = ((markers.size - 1) / perPage + 1).coerceAtLeast(1)
        val safePage = page.coerceIn(0, totalPages - 1)

        val holder = MapMenuHolder(safePage)
        val inv = Bukkit.createInventory(
            holder,
            54,
            PhoneUiHelper.buildTitle(PhoneUiHelper.UI_MAP, "GPS Map ${safePage + 1}/$totalPages", BLUE)
        )
        holder.inv = inv

        val loc = player.location
        val region = WorldGuardHook.primaryRegionName(loc)
        val period = DayPeriod.current(player.world.time)
        val clock = DayPeriod.formatClock12(player.world.time)

        val youItem = ItemStack(Material.COMPASS, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "Your Location",
                    subtitleText = "X:${loc.blockX}  Y:${loc.blockY}  Z:${loc.blockZ}",
                    subtitleColor = BLUE,
                    description = "Current Area: $region | Facing: ${compassFacing(loc.yaw)}. All distances below update live from your position.",
                    footer = "$clock (${period.displayName})"
                )
            }
        }
        val gpsItemBtn = ItemStack(Material.FILLED_MAP, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "Get Live 2D GPS Map",
                    subtitleText = "Click to Receive Map Item",
                    subtitleColor = GREEN,
                    description = "Gives you a live North City handheld map showing your blue GPS arrow and color-coded pins."
                )
            }
        }
        val aerialBtn = ItemStack(Material.ELYTRA, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "Aerial Satellite View",
                    subtitleText = "Click to Enter Live Top-Down Map",
                    subtitleColor = GREEN,
                    description = "Lift above North City instantly! Pan with WASD, Left-Click any location from afar, and press SHIFT to start the GPS particle trail."
                )
            }
        }
        inv.setItem(PhoneUiHelper.slot(0, 2), aerialBtn)
        inv.setItem(PhoneUiHelper.slot(0, 4), youItem)
        inv.setItem(PhoneUiHelper.slot(0, 6), gpsItemBtn)

        val slice = markers.drop(safePage * perPage).take(perPage)
        for ((idx, poi) in slice.withIndex()) {
            val dx = poi.x - loc.x
            val dz = poi.z - loc.z
            val dist = sqrt(dx * dx + dz * dz).roundToInt()
            val dir = directionTo(dx, dz)

            val (mat, catLabel, col) = when (poi.category) {
                "shop" -> Triple(Material.GOLD_INGOT, "Shop", ACCENT)
                "dealer" -> Triple(Material.PURPLE_DYE, "Dealer", PURPLE)
                "stash" -> Triple(Material.BARREL, "Dead-Drop Stash", TextColor.color(0xFB923C))
                "meetup" -> Triple(Material.ENDER_PEARL, "Meetup Spot", GREEN)
                else -> Triple(Material.BEACON, "Landmark", BLUE)
            }

            val pin = ItemStack(mat, 1).apply {
                editMeta { m ->
                    FarmingItems.applySchedule1Tooltip(
                        meta = m,
                        title = poi.label,
                        subtitleText = "$catLabel • ${dist}m $dir",
                        subtitleColor = col,
                        description = "Coordinates: X:${poi.x.toInt()}, Y:${poi.y.toInt()}, Z:${poi.z.toInt()}. Head $dir (${dist} blocks away).",
                        footer = "Click to Start Smart Road GPS!"
                    )
                }
            }
            val slotIdx = PhoneUiHelper.GRID_15_SLOTS[idx]
            inv.setItem(slotIdx, pin)
            holder.slotPoiMap[slotIdx] = poi
        }

        inv.setItem(PhoneUiHelper.slot(5, 2), PhoneUiHelper.backButton("Phone Home"))
        if (safePage > 0) {
            inv.setItem(PhoneUiHelper.slot(5, 3), PhoneUiHelper.backButton("Prev Page"))
        }
        if (safePage < totalPages - 1) {
            inv.setItem(PhoneUiHelper.slot(5, 5), PhoneUiHelper.acceptButton("Next Page ->", "Page ${safePage + 2}/$totalPages", "View more city markers."))
        }
        inv.setItem(PhoneUiHelper.slot(5, 6), PhoneUiHelper.closeButton("Close"))

        PhoneInventoryHider.hideForPhone(player)
        player.openInventory(inv)
        playClick(player, 1.15f)
    }

    // ==========================================================
    // 2. Real Handheld 2D GPS Map Item with Live Blue Player Cursor & POI Symbols!
    // ==========================================================
    fun giveLiveGpsMapItem(player: Player) {
        val world = player.world
        val view = Bukkit.createMap(world)
        view.scale = MapView.Scale.CLOSE // 256x256 blocks around city center/player
        view.centerX = player.location.blockX
        view.centerZ = player.location.blockZ
        view.isTrackingPosition = true
        view.isUnlimitedTracking = true
        view.addRenderer(NorthCityGpsRenderer())

        val mapStack = ItemStack(Material.FILLED_MAP, 1)
        mapStack.editMeta { meta ->
            val mm = meta as? MapMeta
            if (mm != null) {
                mm.mapView = view
            }
            FarmingItems.applySchedule1Tooltip(
                meta = meta,
                title = "North City GPS Map",
                subtitleText = "Live City Radar",
                subtitleColor = BLUE,
                description = "Shows your live blue GPS marker and color-coded pins: Yellow=Shops, Purple=Dealers, Red=Stashes, Green=Meetups, Blue=Landmarks."
            )
        }

        val leftovers = player.inventory.addItem(mapStack)
        for (extra in leftovers.values) {
            player.world.dropItemNaturally(player.location, extra)
        }
        playClick(player, 1.4f)
        player.sendMessage(Component.text("[GPS Map] Received live North City GPS Map! Hold it in your hand to view markers.", BLUE))
    }

    private class NorthCityGpsRenderer : MapRenderer(true) {
        @Suppress("DEPRECATION")
        override fun render(map: MapView, canvas: MapCanvas, player: Player) {
            val worldName = map.world?.name ?: player.world.name
            val blocksPerPixel = when (map.scale) {
                MapView.Scale.CLOSEST -> 1.0
                MapView.Scale.CLOSE -> 2.0
                MapView.Scale.NORMAL -> 4.0
                MapView.Scale.FAR -> 8.0
                MapView.Scale.FARTHEST -> 16.0
            }
            val cx = map.centerX.toDouble()
            val cz = map.centerZ.toDouble()

            val cursors = MapCursorCollection()
            val markers = collectWorldMarkers(worldName)
            for (poi in markers.take(30)) {
                val mx = (((poi.x - cx) / blocksPerPixel) * 2.0).roundToInt().coerceIn(-127, 127)
                val mz = (((poi.z - cz) / blocksPerPixel) * 2.0).roundToInt().coerceIn(-127, 127)
                val cType = when (poi.category) {
                    "shop" -> MapCursor.Type.BANNER_YELLOW
                    "dealer" -> MapCursor.Type.BANNER_PURPLE
                    "stash" -> MapCursor.Type.RED_X
                    "meetup" -> MapCursor.Type.BANNER_GREEN
                    else -> MapCursor.Type.BANNER_LIGHT_BLUE
                }
                val shortCaption = if (poi.label.length > 16) poi.label.take(15) + "." else poi.label
                cursors.addCursor(MapCursor(mx.toByte(), mz.toByte(), 8.toByte(), cType, true, shortCaption))
            }
            canvas.cursors = cursors
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onMapClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? MapMenuHolder ?: return
        val player = event.whoClicked as? Player ?: return
        event.isCancelled = true
        if (event.clickedInventory != event.view.topInventory) return

        when (event.slot) {
            PhoneUiHelper.slot(0, 2) -> {
                player.closeInventory()
                AerialMapManager.enterAerialMap(player)
            }
            PhoneUiHelper.slot(0, 6) -> {
                player.closeInventory()
                PhoneInventoryHider.restoreNow(player)
                giveLiveGpsMapItem(player)
            }
            PhoneUiHelper.slot(5, 2) -> PhoneManager.openHome(player)
            PhoneUiHelper.slot(5, 3) -> if (holder.page > 0) openMapGui(player, holder.page - 1)
            PhoneUiHelper.slot(5, 5) -> openMapGui(player, holder.page + 1)
            PhoneUiHelper.slot(5, 6) -> player.closeInventory()
            else -> {
                val poi = holder.slotPoiMap[event.slot] ?: return
                val w = Bukkit.getWorld(poi.worldName) ?: return
                player.closeInventory()
                PhoneInventoryHider.restoreNow(player)
                AerialMapManager.startNavigationTo(player, Location(w, poi.x, poi.y, poi.z), poi.label)
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onMapDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is MapMenuHolder) {
            event.isCancelled = true
        }
    }

    private fun compassFacing(yaw: Float): String {
        val norm = ((yaw % 360f) + 360f) % 360f
        return when {
            norm < 22.5f || norm >= 337.5f -> "South"
            norm < 67.5f -> "South-West"
            norm < 112.5f -> "West"
            norm < 157.5f -> "North-West"
            norm < 202.5f -> "North"
            norm < 247.5f -> "North-East"
            norm < 292.5f -> "East"
            else -> "South-East"
        }
    }

    private fun directionTo(dx: Double, dz: Double): String {
        val angle = Math.toDegrees(atan2(dz, dx))
        val norm = ((angle % 360.0) + 360.0) % 360.0
        return when {
            norm < 22.5 || norm >= 337.5 -> "E"
            norm < 67.5 -> "SE"
            norm < 112.5 -> "S"
            norm < 157.5 -> "SW"
            norm < 202.5 -> "W"
            norm < 247.5 -> "NW"
            norm < 292.5 -> "N"
            else -> "NE"
        }
    }

    private fun playClick(player: Player, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key("minecraft:ui.button.click"), Sound.Source.MASTER, 0.55f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }

    private fun loadPois() {
        customPois.clear()
        if (!poisFile.exists()) return
        val yaml = YamlConfiguration.loadConfiguration(poisFile)
        val root = yaml.getConfigurationSection("pois") ?: return
        for (id in root.getKeys(false)) {
            val s = root.getConfigurationSection(id) ?: continue
            val w = s.getString("world") ?: continue
            customPois[id.lowercase()] = MapPoi(
                id = id.lowercase(),
                label = s.getString("label") ?: id,
                category = s.getString("category") ?: "landmark",
                worldName = w,
                x = s.getDouble("x"),
                y = s.getDouble("y"),
                z = s.getDouble("z")
            )
        }
    }

    private fun savePois() {
        val yaml = YamlConfiguration()
        for ((id, p) in customPois) {
            val base = "pois.$id"
            yaml.set("$base.label", p.label)
            yaml.set("$base.category", p.category)
            yaml.set("$base.world", p.worldName)
            yaml.set("$base.x", p.x)
            yaml.set("$base.y", p.y)
            yaml.set("$base.z", p.z)
        }
        com.northcity.dialog.util.SafeStorage.saveYamlAsync(poisFile, yaml)
    }
}
