package com.northcity.dialog.phone

import com.northcity.dialog.compat.WorldGuardHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.steal.StealManager
import com.northcity.dialog.util.SafeStorage
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.title.Title
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.FluidCollisionMode
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Particle
import org.bukkit.attribute.Attribute
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Display
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerAnimationEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import org.bukkit.event.player.PlayerToggleSneakEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import org.bukkit.util.Transformation
import org.joml.AxisAngle4f
import org.joml.Vector3f
import java.io.File
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class AerialMapSession(
    val playerUuid: UUID,
    val returnLocation: Location,
    val prevGameMode: GameMode,
    val prevAllowFlight: Boolean,
    val prevFlying: Boolean,
    val prevFlySpeed: Float,
    val prevInvisible: Boolean,
    val prevInvulnerable: Boolean,
    val prevReach: Double?,
    val prevViewDistance: Int?,
    val prevSendViewDistance: Int?,
    val mapAltitudeY: Double,
    var waitForSneakRelease: Boolean = false,
    var selectedTarget: Location? = null,
    var pinHoloUuid: UUID? = null,
    val poiHoloUuids: MutableList<UUID> = mutableListOf(),
    val enteredAtMs: Long = System.currentTimeMillis()
)

data class ActiveGpsRoute(
    val playerUuid: UUID,
    val destination: Location,
    val label: String,
    var arrivalBeaconUuid: UUID? = null,
    var waypoints: MutableList<Location> = mutableListOf(),
    var currentIndex: Int = 0,
    var lastRecalcMs: Long = 0L,
    var usedRoadGraph: Boolean = false,
    val isAutoOrderGps: Boolean = false,
    val orderId: String? = null
)

object AerialMapManager : Listener {
    private val ACCENT = TextColor.color(0xFCC860)
    private val BLUE = TextColor.color(0x58C4F6)
    private val GREEN = TextColor.color(0x5BFF82)
    private val RED = TextColor.color(0xFF5E5E)

    private const val AERIAL_HEIGHT_ABOVE_GROUND = 54.0
    private const val MAP_FLY_SPEED = 0.16f
    private const val INFINITE_MAP_REACH = 200.0
    private const val ARRIVAL_RADIUS = 3.5

    private val sessions = ConcurrentHashMap<UUID, AerialMapSession>()
    private val routes = ConcurrentHashMap<UUID, ActiveGpsRoute>()
    private val lastClickMs = ConcurrentHashMap<UUID, Long>()

    private lateinit var plugin: Plugin
    private lateinit var recoveryFile: File
    private var tickTask: BukkitTask? = null
    private var tickCount: Int = 0

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.recoveryFile = File(plugin.dataFolder, "aerial_recovery.yml")
        Bukkit.getPluginManager().registerEvents(this, plugin)

        // Recover any already-online players if /reload happened mid-aerial-map
        for (p in Bukkit.getOnlinePlayers()) {
            recoverIfStranded(p)
        }

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickCount++
            tickAerialSessions()
            if (tickCount % 5 == 0) {
                tickGpsParticleTrails()
            }
            if (tickCount % 600 == 0) {
                val now = System.currentTimeMillis()
                lastClickMs.entries.removeIf { now - it.value > 60_000L }
            }
        }, 1L, 1L)
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        for (uuid in sessions.keys.toList()) {
            Bukkit.getPlayer(uuid)?.let { exitAerialMap(it, confirmWaypoint = false) }
        }
        sessions.clear()
        for (r in routes.values) {
            r.arrivalBeaconUuid?.let { Bukkit.getEntity(it)?.remove() }
        }
        routes.clear()
        lastClickMs.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun isInAerialMap(uuid: UUID): Boolean = sessions.containsKey(uuid)

    fun getActiveRoute(uuid: UUID): ActiveGpsRoute? = routes[uuid]

    fun clearRoute(player: Player, notify: Boolean = true) {
        val removed = routes.remove(player.uniqueId) ?: return
        removed.arrivalBeaconUuid?.let { Bukkit.getEntity(it)?.remove() }
        if (notify) {
            player.sendMessage(Component.text("[GPS] Cleared active waypoint route.", NamedTextColor.YELLOW))
        }
        DialogManager.refreshPlayerNow(player)
    }

    fun clearAutoOrderRouteIfMatches(player: Player, completedOrderId: String) {
        val cur = routes[player.uniqueId] ?: return
        if (cur.isAutoOrderGps && cur.orderId.equals(completedOrderId, ignoreCase = true)) {
            clearRoute(player, notify = false)
        }
    }

    // ==========================================================
    // 1. Crash-Safe Recovery Snapshot (Prevents Stuck-In-Sky Bug After Crash!)
    // ==========================================================
    private fun saveRecoverySnapshot(session: AerialMapSession) {
        if (!::recoveryFile.isInitialized) return
        val yaml = SafeStorage.loadYaml(recoveryFile)
        val p = "stranded.${session.playerUuid}"
        val loc = session.returnLocation
        yaml.set("$p.world", loc.world.name)
        yaml.set("$p.x", loc.x)
        yaml.set("$p.y", loc.y)
        yaml.set("$p.z", loc.z)
        yaml.set("$p.yaw", loc.yaw.toDouble())
        yaml.set("$p.pitch", loc.pitch.toDouble())
        yaml.set("$p.gamemode", session.prevGameMode.name)
        yaml.set("$p.allow-flight", session.prevAllowFlight)
        yaml.set("$p.fly-speed", session.prevFlySpeed.toDouble())
        yaml.set("$p.reach", session.prevReach ?: 4.5)
        SafeStorage.saveYamlAsync(recoveryFile, yaml)
    }

    private fun clearRecoverySnapshot(uuid: UUID) {
        if (!::recoveryFile.isInitialized) return
        val yaml = SafeStorage.loadYaml(recoveryFile)
        if (!yaml.contains("stranded.$uuid")) return
        yaml.set("stranded.$uuid", null)
        SafeStorage.saveYamlAsync(recoveryFile, yaml)
    }

    private fun recoverIfStranded(player: Player) {
        if (!::recoveryFile.isInitialized) return
        val yaml = SafeStorage.loadYaml(recoveryFile)
        val p = "stranded.${player.uniqueId}"
        val sec = yaml.getConfigurationSection(p) ?: return

        val worldName = sec.getString("world")
        val w = worldName?.let { Bukkit.getWorld(it) } ?: player.world
        val retLoc = Location(
            w,
            sec.getDouble("x", w.spawnLocation.x),
            sec.getDouble("y", w.spawnLocation.y),
            sec.getDouble("z", w.spawnLocation.z),
            sec.getDouble("yaw", 0.0).toFloat(),
            sec.getDouble("pitch", 0.0).toFloat()
        )
        val gm = runCatching { GameMode.valueOf(sec.getString("gamemode") ?: "SURVIVAL") }.getOrDefault(GameMode.SURVIVAL)
        val allowFlight = sec.getBoolean("allow-flight", false)
        val flySpeed = sec.getDouble("fly-speed", 0.1).toFloat()
        val reach = sec.getDouble("reach", 4.5)

        player.isInvisible = false
        player.isInvulnerable = false
        player.flySpeed = flySpeed
        player.getAttribute(Attribute.BLOCK_INTERACTION_RANGE)?.baseValue = reach
        player.gameMode = gm
        player.allowFlight = allowFlight
        player.isFlying = false
        player.teleport(retLoc)

        clearRecoverySnapshot(player.uniqueId)
    }

    // ==========================================================
    // 2. Enter Instant Top-Down Aerial Live World Map
    // ==========================================================
    fun enterAerialMap(player: Player) {
        val uuid = player.uniqueId
        if (sessions.containsKey(uuid)) {
            exitAerialMap(player, confirmWaypoint = false)
            return
        }
        if (DialogManager.get(uuid) != null || StealManager.isStealing(uuid)) return

        // Safety guard: Do not enter Aerial City Map inside instanced Property void worlds!
        if (player.world.name.equals(DialogConfig.properties.worldName, ignoreCase = true)) {
            player.sendMessage(
                Component.text("[Aerial Map] ", ACCENT, TextDecoration.BOLD)
                    .append(Component.text("Exit your property into North City first to open the Aerial Map!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 0.95f)
            return
        }

        val origin = player.location.clone()
        val world = origin.world

        val baseCx = origin.blockX shr 4
        val baseCz = origin.blockZ shr 4
        for (dx in -6..6) {
            for (dz in -6..6) {
                if (!world.isChunkLoaded(baseCx + dx, baseCz + dz)) {
                    world.getChunkAtAsync(baseCx + dx, baseCz + dz)
                }
            }
        }

        val prevVd = getPlayerIntProp(player, "getViewDistance")
        val prevSendVd = getPlayerIntProp(player, "getSendViewDistance")
        val targetVd = minOf(14, Bukkit.getViewDistance().coerceAtLeast(10))
        setPlayerIntProp(player, "setViewDistance", targetVd)
        setPlayerIntProp(player, "setSendViewDistance", targetVd)

        val reachAttr = player.getAttribute(Attribute.BLOCK_INTERACTION_RANGE)
        val prevReach = reachAttr?.baseValue

        val groundY = world.getHighestBlockYAt(origin.blockX, origin.blockZ).toDouble().coerceAtLeast(origin.y)
        val mapY = (groundY + AERIAL_HEIGHT_ABOVE_GROUND).coerceIn(origin.y + 38.0, (world.maxHeight - 12).toDouble())

        val session = AerialMapSession(
            playerUuid = uuid,
            returnLocation = origin,
            prevGameMode = player.gameMode,
            prevAllowFlight = player.allowFlight,
            prevFlying = player.isFlying,
            prevFlySpeed = player.flySpeed,
            prevInvisible = player.isInvisible,
            prevInvulnerable = player.isInvulnerable,
            prevReach = prevReach,
            prevViewDistance = prevVd,
            prevSendViewDistance = prevSendVd,
            mapAltitudeY = mapY,
            waitForSneakRelease = player.isSneaking
        )
        sessions[uuid] = session
        saveRecoverySnapshot(session)

        player.closeInventory()
        player.gameMode = GameMode.ADVENTURE
        player.allowFlight = true
        player.isFlying = true
        player.flySpeed = MAP_FLY_SPEED
        player.isInvisible = true
        player.isInvulnerable = true
        reachAttr?.baseValue = INFINITE_MAP_REACH

        val skyLoc = Location(world, origin.x, mapY, origin.z, 0f, 90f)
        player.teleport(skyLoc)

        spawnSkyPoiMarkers(player, session)

        player.showTitle(
            Title.title(
                Component.text("AERIAL CITY MAP", BLUE, TextDecoration.BOLD),
                Component.text("WASD: Pan | Left-Click: Select Point | SHIFT: Confirm", ACCENT),
                Title.Times.times(Duration.ofMillis(120), Duration.ofMillis(2600), Duration.ofMillis(350))
            )
        )
        playSound(player, "minecraft:block.beacon.activate", 1.35f)
    }

    private fun spawnSkyPoiMarkers(player: Player, session: AerialMapSession) {
        val markers = MapAppManager.collectWorldMarkers(player.world.name)
        val labelY = session.mapAltitudeY - 18.0
        for (poi in markers.take(36)) {
            val w = Bukkit.getWorld(poi.worldName) ?: continue
            val mLoc = Location(w, poi.x + 0.5, labelY, poi.z + 0.5)
            val (badge, col) = when (poi.category) {
                "shop" -> "★ SHOP" to ACCENT
                "dealer" -> "◆ DEALER" to TextColor.color(0xC87DFF)
                "stash" -> "■ STASH" to TextColor.color(0xFB923C)
                "meetup" -> "● MEETUP" to GREEN
                else -> "▼ POI" to BLUE
            }
            val td = w.spawn(mLoc, TextDisplay::class.java) { disp ->
                SafeStorage.tagManagedDisplay(disp)
                disp.isVisibleByDefault = false
                disp.billboard = Display.Billboard.CENTER
                disp.isShadowed = true
                disp.viewRange = 4.0f
                disp.backgroundColor = Color.fromARGB(200, 14, 18, 26)
                disp.text(
                    Component.text(badge, col, TextDecoration.BOLD)
                        .append(Component.newline())
                        .append(Component.text(poi.label, NamedTextColor.WHITE))
                )
                disp.transformation = Transformation(
                    Vector3f(0f, 0f, 0f),
                    AxisAngle4f(0f, 0f, 1f, 0f),
                    Vector3f(2.6f, 2.6f, 2.6f),
                    AxisAngle4f(0f, 0f, 1f, 0f)
                )
            }
            player.showEntity(plugin, td)
            session.poiHoloUuids.add(td.uniqueId)
        }
    }

    fun exitAerialMap(player: Player, confirmWaypoint: Boolean, skipTeleport: Boolean = false) {
        val session = sessions.remove(player.uniqueId) ?: return
        clearRecoverySnapshot(player.uniqueId)

        session.pinHoloUuid?.let { Bukkit.getEntity(it)?.remove() }
        for (uid in session.poiHoloUuids) {
            Bukkit.getEntity(uid)?.remove()
        }
        session.poiHoloUuids.clear()

        player.isInvisible = session.prevInvisible
        player.isInvulnerable = session.prevInvulnerable
        player.flySpeed = session.prevFlySpeed
        player.getAttribute(Attribute.BLOCK_INTERACTION_RANGE)?.baseValue = session.prevReach ?: 4.5
        if (session.prevViewDistance != null) setPlayerIntProp(player, "setViewDistance", session.prevViewDistance)
        if (session.prevSendViewDistance != null) setPlayerIntProp(player, "setSendViewDistance", session.prevSendViewDistance)

        player.gameMode = session.prevGameMode
        player.allowFlight = session.prevAllowFlight
        player.isFlying = session.prevFlying && session.prevAllowFlight
        if (!skipTeleport) {
            player.teleport(session.returnLocation)
        }

        val chosen = session.selectedTarget
        if (confirmWaypoint && chosen != null) {
            startGpsNavigation(player, chosen)
        } else {
            player.sendMessage(Component.text("[Aerial Map] Closed map view.", NamedTextColor.GRAY))
            playSound(player, "minecraft:ui.button.click", 0.9f)
        }
        DialogManager.refreshPlayerNow(player)
    }

    fun startNavigationTo(
        player: Player,
        target: Location,
        customLabel: String? = null,
        isAutoOrder: Boolean = false,
        orderId: String? = null
    ) {
        startGpsNavigation(player, target, customLabel, isAutoOrder, orderId)
    }

    private fun startGpsNavigation(
        player: Player,
        target: Location,
        customLabel: String? = null,
        isAutoOrder: Boolean = false,
        orderId: String? = null
    ) {
        clearRoute(player, notify = false)
        val region = WorldGuardHook.primaryRegionName(target)
        val label = customLabel?.takeIf { it.isNotBlank() }
            ?: if (region != "Wilderness") region else "Waypoint (${target.blockX}, ${target.blockZ})"

        val holo = target.world.spawn(target.clone().add(0.5, 2.8, 0.5), TextDisplay::class.java) { td ->
            SafeStorage.tagManagedDisplay(td)
            td.isVisibleByDefault = false
            td.billboard = Display.Billboard.CENTER
            td.isShadowed = true
            td.backgroundColor = Color.fromARGB(190, 14, 18, 26)
            td.text(
                Component.text("▼ DESTINATION", GREEN, TextDecoration.BOLD)
                    .append(Component.newline())
                    .append(Component.text(label, NamedTextColor.WHITE))
            )
        }
        player.showEntity(plugin, holo)

        val computed = SmartGpsRouter.computeRoute(player.location, target)
        routes[player.uniqueId] = ActiveGpsRoute(
            playerUuid = player.uniqueId,
            destination = target.clone(),
            label = label,
            arrivalBeaconUuid = holo.uniqueId,
            waypoints = computed.points.toMutableList(),
            currentIndex = 0,
            lastRecalcMs = System.currentTimeMillis(),
            usedRoadGraph = computed.usedRoadGraph,
            isAutoOrderGps = isAutoOrder,
            orderId = orderId
        )
        DialogManager.refreshPlayerNow(player)

        val dist = computed.totalDistance.roundToInt().coerceAtLeast(1)
        playSound(player, "luxtw:gps.pin", 1.0f)
        player.sendMessage(
            Component.text("[GPS Navigation] ", BLUE, TextDecoration.BOLD)
                .append(Component.text("Route set to $label (${dist}m away). Follow the glowing particle trail!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
        )
    }

    // ==========================================================
    // 3. Events: Input Locks, Top-Down Camera Lock, Infinite-Reach Click & SHIFT Confirm
    // ==========================================================
    @EventHandler(priority = EventPriority.HIGHEST)
    fun onMoveInAerialMap(event: PlayerMoveEvent) {
        val player = event.player
        val session = sessions[player.uniqueId] ?: return
        val to = event.to

        val needsFix = kotlin.math.abs(to.pitch - 90f) > 0.25f ||
            kotlin.math.abs(to.yaw) > 0.25f ||
            kotlin.math.abs(to.y - session.mapAltitudeY) > 0.15

        if (needsFix) {
            to.yaw = 0f
            to.pitch = 90f
            to.y = session.mapAltitudeY
            event.to = to
        }

        val cx = to.blockX shr 4
        val cz = to.blockZ shr 4
        val w = to.world
        for (dx in -4..4 step 2) {
            for (dz in -4..4 step 2) {
                if (!w.isChunkLoaded(cx + dx, cz + dz)) {
                    w.getChunkAtAsync(cx + dx, cz + dz)
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onLeftClickSelectPin(event: PlayerInteractEvent) {
        val player = event.player
        val session = sessions[player.uniqueId] ?: return
        if (event.hand != EquipmentSlot.HAND) {
            event.isCancelled = true
            return
        }
        event.isCancelled = true

        if (event.action == Action.RIGHT_CLICK_AIR || event.action == Action.RIGHT_CLICK_BLOCK) {
            exitAerialMap(player, confirmWaypoint = false)
            return
        }
        if (event.action != Action.LEFT_CLICK_AIR && event.action != Action.LEFT_CLICK_BLOCK) return

        selectBlockUnderPlayer(player, session, event.clickedBlock?.location)
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onBlockEntityClicksInMap(event: PlayerInteractEntityEvent) {
        if (sessions.containsKey(event.player.uniqueId)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onBlockSwapHandInMap(event: PlayerSwapHandItemsEvent) {
        if (sessions.containsKey(event.player.uniqueId)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onBlockDropInMap(event: PlayerDropItemEvent) {
        if (sessions.containsKey(event.player.uniqueId)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onArmSwingFallback(event: PlayerAnimationEvent) {
        val player = event.player
        val session = sessions[player.uniqueId] ?: return
        val now = System.currentTimeMillis()
        val last = lastClickMs[player.uniqueId] ?: 0L
        if (now - last < 180L) return
        selectBlockUnderPlayer(player, session, null)
    }

    private fun selectBlockUnderPlayer(player: Player, session: AerialMapSession, directBlockLoc: Location?) {
        lastClickMs[player.uniqueId] = System.currentTimeMillis()
        val world = player.world

        val chosen: Location = if (directBlockLoc != null) {
            directBlockLoc.clone().add(0.0, 1.0, 0.0)
        } else {
            val ray = player.rayTraceBlocks(220.0, FluidCollisionMode.NEVER)
            val hitBlock = ray?.hitBlock
            if (hitBlock != null) {
                hitBlock.location.clone().add(0.0, 1.0, 0.0)
            } else {
                val pLoc = player.location
                val topY = world.getHighestBlockYAt(pLoc.blockX, pLoc.blockZ)
                Location(world, pLoc.blockX.toDouble(), (topY + 1).toDouble(), pLoc.blockZ.toDouble())
            }
        }

        session.selectedTarget = chosen
        session.pinHoloUuid?.let { Bukkit.getEntity(it)?.remove() }

        val pinY = (chosen.y + 18.0).coerceAtMost(session.mapAltitudeY - 10.0)
        val pinHolo = world.spawn(Location(world, chosen.x + 0.5, pinY, chosen.z + 0.5), TextDisplay::class.java) { td ->
            SafeStorage.tagManagedDisplay(td)
            td.isVisibleByDefault = false
            td.billboard = Display.Billboard.CENTER
            td.isShadowed = true
            td.backgroundColor = Color.fromARGB(215, 10, 24, 16)
            td.text(
                Component.text("★ WAYPOINT LOCKED", GREEN, TextDecoration.BOLD)
                    .append(Component.newline())
                    .append(Component.text("X:${chosen.blockX}  Z:${chosen.blockZ}", NamedTextColor.WHITE))
                    .append(Component.newline())
                    .append(Component.text("Press [SHIFT] to Confirm", ACCENT, TextDecoration.BOLD))
            )
            td.transformation = Transformation(
                Vector3f(0f, 0f, 0f),
                AxisAngle4f(0f, 0f, 1f, 0f),
                Vector3f(2.8f, 2.8f, 2.8f),
                AxisAngle4f(0f, 0f, 1f, 0f)
            )
        }
        player.showEntity(plugin, pinHolo)
        session.pinHoloUuid = pinHolo.uniqueId

        playSound(player, "luxtw:gps.pin", 1.0f)
        player.sendActionBar(
            Component.text("★ Selected X:${chosen.blockX}, Z:${chosen.blockZ} — Press [SHIFT] to Confirm!", GREEN, TextDecoration.BOLD)
        )
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onSneakConfirm(event: PlayerToggleSneakEvent) {
        val player = event.player
        val session = sessions[player.uniqueId] ?: return

        // If player entered while already holding Shift (e.g. Shift+Right-Click Smartphone),
        // wait until they release Shift once before accepting a fresh Shift press to confirm!
        if (!event.isSneaking) {
            session.waitForSneakRelease = false
            return
        }
        if (session.waitForSneakRelease || System.currentTimeMillis() - session.enteredAtMs < 300L) {
            event.isCancelled = true
            return
        }

        event.isCancelled = true
        exitAerialMap(player, confirmWaypoint = (session.selectedTarget != null))
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onDamageInMap(event: EntityDamageEvent) {
        val p = event.entity as? Player ?: return
        if (sessions.containsKey(p.uniqueId)) event.isCancelled = true
    }

    @EventHandler
    fun onWorldChange(event: PlayerChangedWorldEvent) {
        val p = event.player
        if (sessions.containsKey(p.uniqueId)) {
            exitAerialMap(p, confirmWaypoint = false, skipTeleport = true)
        }
    }

    @EventHandler
    fun onDeath(event: PlayerDeathEvent) {
        val p = event.entity
        if (sessions.containsKey(p.uniqueId)) exitAerialMap(p, confirmWaypoint = false, skipTeleport = true)
        clearRoute(p, notify = false)
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        recoverIfStranded(event.player)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val p = event.player
        if (sessions.containsKey(p.uniqueId)) exitAerialMap(p, confirmWaypoint = false)
        clearRoute(p, notify = false)
    }

    private fun tickAerialSessions() {
        val pinDust = Particle.DustOptions(Color.fromRGB(0x5BFF82), 2.5f)
        for ((uuid, session) in sessions) {
            val player = Bukkit.getPlayer(uuid) ?: continue
            if (!player.isFlying) player.isFlying = true

            val target = session.selectedTarget
            if (target != null && tickCount % 4 == 0) {
                var py = target.y
                while (py < session.mapAltitudeY - 4.0) {
                    player.spawnParticle(Particle.DUST, target.x + 0.5, py, target.z + 0.5, 1, 0.0, 0.0, 0.0, 0.0, pinDust)
                    py += 2.2
                }
            }
            if (tickCount % 16 == 0) {
                val hint = if (target != null) {
                    "★ Waypoint: X:${target.blockX}, Z:${target.blockZ} | Press [SHIFT] to Confirm | Right-Click: Cancel"
                } else {
                    "WASD: Move Map | Left-Click: Pick Destination | Right-Click: Exit"
                }
                player.sendActionBar(Component.text(hint, if (target != null) GREEN else ACCENT))
            }
        }
    }

    private fun tickGpsParticleTrails() {
        val pathDustCyan = Particle.DustOptions(Color.fromRGB(0x58C4F6), 1.35f)
        val pathDustGold = Particle.DustOptions(Color.fromRGB(0xFCC860), 1.55f)
        val turnDustGreen = Particle.DustOptions(Color.fromRGB(0x5BFF82), 1.75f)
        val nowMs = System.currentTimeMillis()

        val iter = routes.entries.iterator()
        while (iter.hasNext()) {
            val (uuid, route) = iter.next()
            val player = Bukkit.getPlayer(uuid)
            if (player == null || !player.isOnline) continue
            if (sessions.containsKey(uuid)) continue

            val pLoc = player.location
            val dest = route.destination
            if (pLoc.world != dest.world) continue

            val dx = (dest.x + 0.5) - pLoc.x
            val dz = (dest.z + 0.5) - pLoc.z
            val horizDist = sqrt(dx * dx + dz * dz)

            if (horizDist <= ARRIVAL_RADIUS) {
                route.arrivalBeaconUuid?.let { Bukkit.getEntity(it)?.remove() }
                iter.remove()
                playSound(player, "luxtw:gps.arrived", 1.0f)
                player.showTitle(
                    Title.title(
                        Component.text("DESTINATION REACHED", GREEN, TextDecoration.BOLD),
                        Component.text("You have arrived at ${route.label}.", NamedTextColor.WHITE),
                        Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(2600), Duration.ofMillis(500))
                    )
                )
                DialogManager.refreshPlayerNow(player)
                continue
            }

            // 1. Advance waypoint index as player walks along the road!
            while (route.currentIndex < route.waypoints.size - 1) {
                val wp = route.waypoints[route.currentIndex]
                val wdSq = (wp.x - pLoc.x) * (wp.x - pLoc.x) + (wp.z - pLoc.z) * (wp.z - pLoc.z)
                if (wdSq <= 3.2 * 3.2) {
                    route.currentIndex++
                } else {
                    break
                }
            }

            // 2. Dynamic Smart Re-Routing (off-route > 6.5m OR periodic long-route refresh every 4.0s)
            val offRoute = if (route.waypoints.isEmpty() || route.currentIndex >= route.waypoints.size) {
                true
            } else {
                val curWp = route.waypoints[route.currentIndex]
                val dSq = (curWp.x - pLoc.x) * (curWp.x - pLoc.x) + (curWp.z - pLoc.z) * (curWp.z - pLoc.z)
                val prevWp = if (route.currentIndex > 0) route.waypoints[route.currentIndex - 1] else pLoc
                val segDistSq = (curWp.x - prevWp.x) * (curWp.x - prevWp.x) + (curWp.z - prevWp.z) * (curWp.z - prevWp.z)
                dSq > maxOf(42.25, segDistSq + 36.0)
            }

            val periodicRefresh = (nowMs - route.lastRecalcMs >= 4500L) && horizDist > 20.0
            if ((offRoute && nowMs - route.lastRecalcMs >= 1600L) || periodicRefresh) {
                val recomputed = SmartGpsRouter.computeRoute(pLoc, dest)
                route.waypoints = recomputed.points.toMutableList()
                route.currentIndex = 0
                route.lastRecalcMs = nowMs
                route.usedRoadGraph = recomputed.usedRoadGraph
            }

            // 3. Draw animated obstacle-avoiding road trail for the next ~34 blocks!
            var prevPt = pLoc.clone().add(0.0, 0.45, 0.0)
            var drawnDist = 0.0
            var stepIdx = 0
            val phase = (tickCount % 16) * 0.075
            val maxRenderDist = 34.0

            for (i in route.currentIndex until route.waypoints.size) {
                if (drawnDist >= maxRenderDist) break
                val nextWp = route.waypoints[i]
                val targetPt = nextWp.clone().add(0.0, 0.45, 0.0)
                val segDx = targetPt.x - prevPt.x
                val segDy = targetPt.y - prevPt.y
                val segDz = targetPt.z - prevPt.z
                val segLen = sqrt(segDx * segDx + segDy * segDy + segDz * segDz)
                if (segLen < 0.25) {
                    prevPt = targetPt
                    continue
                }
                var d = if (i == route.currentIndex) 1.3 + phase else 0.4
                while (d <= segLen && drawnDist < maxRenderDist) {
                    val t = (d / segLen).coerceIn(0.0, 1.0)
                    val px = prevPt.x + segDx * t
                    val py = prevPt.y + segDy * t
                    val pz = prevPt.z + segDz * t
                    val dust = if ((stepIdx + (tickCount / 4)) % 5 == 0) pathDustGold else pathDustCyan
                    player.spawnParticle(Particle.DUST, px, py, pz, 1, 0.0, 0.0, 0.0, 0.0, dust)
                    d += 1.15
                    drawnDist += 1.15
                    stepIdx++
                }
                // Highlight actual road turn corners with a subtle green marker
                if (i < route.waypoints.size - 1 && drawnDist < maxRenderDist) {
                    player.spawnParticle(Particle.DUST, targetPt.x, targetPt.y + 0.35, targetPt.z, 1, 0.04, 0.1, 0.04, 0.0, turnDustGreen)
                }
                prevPt = targetPt
            }

            // 4. Destination vertical beacon beam when within 65m
            if (horizDist <= 65.0) {
                for (h in 0..8) {
                    player.spawnParticle(Particle.DUST, dest.x + 0.5, dest.y + 0.6 + h * 0.9, dest.z + 0.5, 1, 0.0, 0.0, 0.0, 0.0, turnDustGreen)
                }
            }

            // 5. Refresh Unified ActionBar HUD (Money + Stacked Quests/Orders + Centered GPS Banner together!)
            if (tickCount % 6 == 0 &&
                DialogManager.get(uuid) == null &&
                !StealManager.isStealing(uuid)
            ) {
                DialogManager.refreshPlayerNow(player)
            }
        }
    }

    /**
     * Composes a zero-net-width centered GPS Turn-by-Turn banner merged inside MoneyHudRenderer
     * alongside Cash/Bank icons and the Stacked Quest/Order HUD — NEVER wiping them out!
     */
    fun composeGpsHudOverlay(player: Player): Component {
        val uuid = player.uniqueId
        if (sessions.containsKey(uuid)) return Component.empty()
        val route = routes[uuid] ?: return Component.empty()
        val pLoc = player.location
        val dest = route.destination
        if (pLoc.world != dest.world) return Component.empty()

        val guide = SmartGpsRouter.computeTurnGuidance(pLoc, route.waypoints, route.currentIndex, dest)
        val asciiArrow = when (guide.instruction) {
            "Straight" -> "^"
            "Bear Right" -> "^>"
            "Turn Right" -> "->"
            "Bear Left" -> "<^"
            "Turn Left" -> "<-"
            else -> "v"
        }
        val cleanLabel = route.label.take(18)
        val rawStyled = "<#58C4F6><bold>GPS</bold></#58C4F6> <#FFFFFF>$cleanLabel</#FFFFFF> <#64748B>|</#64748B> <#5BFF82><bold>[$asciiArrow] ${guide.instruction}</bold></#5BFF82> <#FCC860>(${guide.remainingTotal}m)</#FCC860>"
        val chars = com.northcity.dialog.render.FontMetrics.truncateStyled(
            com.northcity.dialog.render.FontMetrics.parseStyled(rawStyled, NamedTextColor.WHITE),
            maxWidthPx = 230
        )
        if (chars.isEmpty()) return Component.empty()
        val width = com.northcity.dialog.render.FontMetrics.styledWidth(chars)
        val offsetX = -(width / 2)
        val comp = com.northcity.dialog.render.FontMetrics.toComponent(chars, Key.key("minecraft", "default"))
        return Component.text()
            .append(com.northcity.dialog.render.FontMetrics.space(offsetX))
            .append(comp)
            .append(com.northcity.dialog.render.FontMetrics.space(-(offsetX + width)))
            .build()
    }

    private fun getPlayerIntProp(player: Player, methodName: String): Int? = runCatching {
        player.javaClass.getMethod(methodName).invoke(player) as? Int
    }.getOrNull()

    private fun setPlayerIntProp(player: Player, methodName: String, value: Int) {
        runCatching {
            player.javaClass.getMethod(methodName, Int::class.javaPrimitiveType).invoke(player, value)
        }
    }

    private fun playSound(player: Player, id: String, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key(id), Sound.Source.MASTER, 0.7f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }
}
