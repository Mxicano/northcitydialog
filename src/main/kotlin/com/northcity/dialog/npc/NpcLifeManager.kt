package com.northcity.dialog.npc

import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.dialogue.DialogueRegistry
import com.northcity.dialog.police.PoliceWantedManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.DialogSession
import com.northcity.dialog.steal.StealManager
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.configuration.file.YamlConfiguration
import com.northcity.dialog.compat.FancyNpcsHook
import com.northcity.dialog.compat.ManagedNpcRole
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import org.bukkit.util.Vector
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object NpcLifeManager : Listener {
    private val profiles = ConcurrentHashMap<String, NpcProfile>()
    private val runtimeStates = ConcurrentHashMap<String, NpcRuntimeState>()
    private val playerTrust = ConcurrentHashMap<String, Int>() // "playerUUID:npcId" -> score

    private lateinit var plugin: Plugin
    lateinit var profileIdKey: NamespacedKey
        private set
    lateinit var disarmedUntilKey: NamespacedKey
        private set
    lateinit var jobIdKey: NamespacedKey
        private set

    private var stateFile: File? = null
    private var trustFile: File? = null
    private var tickTask: BukkitTask? = null
    private var lastObservedDay: Long = -1L
    private var tickCounter: Int = 0

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.profileIdKey = NamespacedKey(plugin, "npc_profile_id")
        this.disarmedUntilKey = NamespacedKey(plugin, "cop_disarmed_until_day")
        this.jobIdKey = NamespacedKey(plugin, "npc_job_id")
        this.stateFile = File(plugin.dataFolder, "npc_state.yml")
        this.trustFile = File(plugin.dataFolder, "npc_trust.yml")

        WaypointGraph.load(plugin)
        loadProfiles(plugin)
        loadPersistedState()
        loadTrust()

        Bukkit.getPluginManager().registerEvents(this, plugin)

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickCounter++
            tickMovement()
            if (tickCounter % 20 == 0) {
                tickSchedulesAndLifecycle()
            }
        }, 1L, 1L)
    }

    fun reload(plugin: Plugin) {
        savePersistedState()
        saveTrust()
        despawnManagedEntities()
        WaypointGraph.load(plugin)
        loadProfiles(plugin)
        loadPersistedState()
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        savePersistedState()
        saveTrust()
        despawnManagedEntities()
        profiles.clear()
        runtimeStates.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    private fun despawnManagedEntities() {
        for (state in runtimeStates.values) {
            state.fancyKey?.let { FancyNpcsHook.removeManagedNpc(it) }
            state.fancyKey = null
            state.entityUuid = null
        }
    }

    fun getPrimaryWorld(): World? = Bukkit.getWorlds().firstOrNull()

    fun currentInGameDay(world: World? = getPrimaryWorld()): Long =
        (world?.fullTime ?: 0L) / 24_000L

    fun formatInGameClock(worldTime: Long): String {
        val ticks = ((worldTime % 24_000L) + 24_000L) % 24_000L
        val totalMinutes = ((ticks * 1440L) / 24_000L + 360L) % 1440L
        val hh = totalMinutes / 60L
        val mm = totalMinutes % 60L
        return String.format("%02d:%02d", hh, mm)
    }

    /**
     * Converts "HH:MM" (24h clock) into Minecraft world tick (0 = 06:00 AM .. 23999 = 05:59 AM).
     */
    fun parseClockToTick(clock: String): Long {
        val parts = clock.trim().split(":")
        val hh = parts.getOrNull(0)?.toLongOrNull() ?: 6L
        val mm = parts.getOrNull(1)?.toLongOrNull() ?: 0L
        val shiftedHours = (hh - 6L + 24L) % 24L
        return ((shiftedHours * 1000L) + ((mm * 1000L) / 60L)) % 24_000L
    }

    fun getProfileId(entity: LivingEntity): String? =
        entity.persistentDataContainer.get(profileIdKey, PersistentDataType.STRING)

    fun getJobId(entity: LivingEntity): String {
        entity.persistentDataContainer.get(jobIdKey, PersistentDataType.STRING)?.let { return it }
        val pid = getProfileId(entity)
        if (pid != null) {
            profiles[pid]?.let { return it.jobId }
        }
        return if (PoliceWantedManager.isCop(entity)) "cop" else "citizen"
    }

    fun getProfile(profileId: String): NpcProfile? = profiles[profileId.lowercase()]

    fun getState(profileId: String): NpcRuntimeState? = runtimeStates[profileId.lowercase()]

    fun allProfiles(): List<NpcProfile> = profiles.values.sortedBy { it.id }

    fun count(): Int = profiles.size

    fun resetPlayerTrust(playerUuid: UUID) {
        playerTrust.keys.removeIf { it.startsWith("$playerUuid:") }
        saveTrust()
    }

    fun getTrust(playerUuid: UUID, npcId: String): Int =
        playerTrust["$playerUuid:${npcId.lowercase()}"] ?: 0

    fun setTrust(playerUuid: UUID, npcId: String, value: Int): Int {
        val clamped = value.coerceIn(-100, 100)
        playerTrust["$playerUuid:${npcId.lowercase()}"] = clamped
        saveTrust()
        return clamped
    }

    fun addTrust(playerUuid: UUID, npcId: String, delta: Int): Int =
        setTrust(playerUuid, npcId, getTrust(playerUuid, npcId) + delta)

    /**
     * Checks if a Police Officer is currently disarmed (either because they were killed within
     * the last 6 in-game days, OR their pistol was stolen from their pockets today).
     */
    fun isProfileDisarmed(profileId: String, currentDay: Long): Boolean {
        val st = runtimeStates[profileId.lowercase()] ?: return false
        return st.isDisarmed(currentDay)
    }

    fun disarmProfileUntilDay(profileId: String, untilDay: Long) {
        val st = runtimeStates[profileId.lowercase()] ?: return
        if (untilDay > st.disarmedUntilDay) {
            st.disarmedUntilDay = untilDay
            savePersistedState()
        }
    }

    fun onFancyLifeNpcKilled(profileId: String, killer: Player, currentDay: Long) {
        val state = runtimeStates[profileId.lowercase()] ?: return
        val profile = profiles[profileId.lowercase()] ?: return
        val cfg = DialogConfig.npcLife
        state.entityUuid = null
        state.fancyKey = null
        state.deadUntilEpochMs = System.currentTimeMillis() + (cfg.respawnDelayMinutes * 60_000L)
        if (profile.role == NpcRole.COP) {
            state.disarmedUntilDay = currentDay + cfg.copDisarmedInGameDays
        }
        savePersistedState()

        if (profile.role == NpcRole.COP) {
            killer.sendMessage(
                Component.text("[NorthCity] ", TextColor.color(0xFF5E5E), TextDecoration.BOLD)
                    .append(Component.text("${profile.name} was killed. Respawn: ${cfg.respawnDelayMinutes}m (Unarmed for ${cfg.copDisarmedInGameDays} in-game days).", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
            )
        } else {
            killer.sendMessage(
                Component.text("[NorthCity] ", TextColor.color(0xFCC860), TextDecoration.BOLD)
                    .append(Component.text("${profile.name} was killed and will return in ${cfg.respawnDelayMinutes} minutes.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
            )
        }
    }

    fun getCurrentLocationOf(profileId: String): Location? {
        val key = profileId.lowercase()
        val state = runtimeStates[key]
        if (state != null) {
            state.fancyKey?.let { FancyNpcsHook.getManagedByKey(it)?.location }?.let { return it.clone() }
            state.virtualLocation()?.let { return it.clone() }
        }
        val profile = profiles[key] ?: return null
        return WaypointGraph.get(profile.homeNodeId)?.toLocation()?.clone()
    }

    fun isProfileOnMeetup(profileId: String): Boolean =
        runtimeStates[profileId.lowercase()]?.hasMeetupOverride() == true

    fun isMeetupArrived(profileId: String): Boolean =
        runtimeStates[profileId.lowercase()]?.meetupOverrideArrived == true

    fun startMeetupWalk(profileId: String, orderId: String, destination: Location, label: String): Boolean {
        val key = profileId.lowercase()
        val profile = profiles[key] ?: return false
        val state = runtimeStates.computeIfAbsent(key) {
            val homeLoc = WaypointGraph.get(profile.homeNodeId)?.toLocation()
            NpcRuntimeState(
                profileId = key,
                currentNodeId = profile.homeNodeId,
                targetNodeId = profile.homeNodeId,
                worldName = homeLoc?.world?.name ?: destination.world.name,
                virtualX = homeLoc?.x ?: destination.x,
                virtualY = homeLoc?.y ?: destination.y,
                virtualZ = homeLoc?.z ?: destination.z
            )
        }
        val startLoc = getCurrentLocationOf(key) ?: destination
        val routeLocs = WaypointGraph.findPathBetweenLocations(startLoc, destination)
        val totalDist = WaypointGraph.totalDistance(routeLocs, startFrom = startLoc)

        state.meetupOverrideOrderId = orderId
        state.meetupOverrideDest = destination.clone()
        state.meetupOverrideLabel = label
        state.meetupOverrideArrived = false
        state.meetupOverrideWaypoints = routeLocs.toMutableList()
        state.meetupOverrideIndex = 0
        state.meetupOverrideStartedMs = System.currentTimeMillis()
        state.meetupOverrideTotalDist = totalDist.coerceAtLeast(1.0)
        state.meetupLastX = startLoc.x
        state.meetupLastZ = startLoc.z
        state.meetupStuckTicks = 0
        state.isInsideHome = false
        state.currentActivity = "Walking to meetup ($label)"
        state.worldName = startLoc.world.name
        state.virtualX = startLoc.x
        state.virtualY = startLoc.y
        state.virtualZ = startLoc.z

        // Materialize immediately if near a player OR right away so players can follow them out of their workplace!
        val currentDay = currentInGameDay(destination.world)
        val fKey = state.fancyKey ?: "nc_life_${profile.id}"
        if (FancyNpcsHook.getManagedByKey(fKey) == null) {
            spawnManagedNpc(profile, state, startLoc, currentDay)
        }
        return true
    }

    fun clearMeetupOverride(profileId: String) {
        val key = profileId.lowercase()
        val state = runtimeStates[key] ?: return
        if (state.meetupOverrideOrderId == null) return
        val lastPos = getCurrentLocationOf(key)
        state.meetupOverrideOrderId = null
        state.meetupOverrideDest = null
        state.meetupOverrideLabel = ""
        state.meetupOverrideArrived = false
        state.meetupOverrideWaypoints.clear()
        state.meetupOverrideIndex = 0
        state.meetupStuckTicks = 0
        // Force schedule tick to recalculate shortest walk route BACK to their workplace/home!
        if (lastPos != null) {
            WaypointGraph.nearestNode(lastPos, 160.0)?.let { state.currentNodeId = it.id }
            state.worldName = lastPos.world.name
            state.virtualX = lastPos.x
            state.virtualY = lastPos.y
            state.virtualZ = lastPos.z
        }
        state.targetNodeId = ""
    }

    fun setProfileRegion(profileId: String, regionId: String): Boolean {
        val key = profileId.lowercase()
        val profile = profiles[key] ?: return false
        val clean = regionId.trim().lowercase()
        profiles[key] = profile.copy(regionId = clean)
        val f = File(plugin.dataFolder, "npcs/$key.yml")
        if (f.exists()) {
            val yaml = YamlConfiguration.loadConfiguration(f)
            yaml.set("region-id", clean)
            runCatching { yaml.save(f) }
        }
        return true
    }

    fun setProfileSkin(profileId: String, skin: String): Boolean {
        val key = profileId.lowercase()
        val profile = profiles[key] ?: return false
        val clean = skin.trim()
        profiles[key] = profile.copy(skin = clean)
        val f = File(plugin.dataFolder, "npcs/$key.yml")
        if (f.exists()) {
            val yaml = YamlConfiguration.loadConfiguration(f)
            yaml.set("skin", clean)
            runCatching { yaml.save(f) }
        }
        val state = runtimeStates[key]
        if (state != null && state.fancyKey != null) {
            val loc = getCurrentLocationOf(key)
            if (loc != null) {
                ensureDespawned(state)
                spawnManagedNpc(profiles[key]!!, state, loc, currentInGameDay(loc.world))
            }
        }
        return true
    }

    fun handleFancyLifeInteract(player: Player, profileId: String, npcLocation: Location) {
        val profile = profiles[profileId.lowercase()] ?: return
        // PRIORITY 1: Active scheduled meetup order (either walking en route OR waiting at meetup spot!)
        val activeOrd = com.northcity.dialog.phone.CustomerOrderManager.findActiveOrderForLifeNpc(player.uniqueId, profile.id)
        if (activeOrd != null) {
            val cust = com.northcity.dialog.phone.CustomerOrderManager.getCustomer(activeOrd.customerId)
            if (cust != null) {
                com.northcity.dialog.phone.CustomerOrderManager.openCustomerDialog(player, cust, null, npcLocation, specificOrder = activeOrd)
                return
            }
        }
        NpcVoiceManager.speakForJob(player, profile.jobId, profile.name, npcLocation)
        if (!profile.shopId.isNullOrBlank() && com.northcity.dialog.shop.ShopManager.openShopDialog(player, profile.shopId, npcLocation)) {
            return
        }
        if (profile.jobId.equals("homeless", ignoreCase = true)) {
            NpcAmbientAiManager.openHomelessBegDialog(player, "nc_life_${profile.id}", profile.name, npcLocation)
            return
        }
        if (!profile.dialogueId.isNullOrBlank() && DialogueRegistry.get(profile.dialogueId) != null) {
            DialogueRegistry.start(plugin, player, profile.dialogueId)
        } else {
            val theme = DialogConfig.themeForSpeaker(profile.name)
            val greeting = NpcAmbientAiManager.buildContextualDialogue(player, profile)
            val session = DialogSession(
                player = player,
                theme = theme,
                rawSpeakerName = profile.name,
                rawText = greeting,
                rawOptions = listOf("Leave (Nevermind)"),
                origin = player.location.clone(),
                onSelectOption = {},
                onAdvance = {},
                onCancel = {}
            )
            DialogManager.start(session)
        }
    }

    /**
     * Returns all currently spawned, living, managed Police Officers in the given world.
     */
    fun getLivingManagedCops(world: World): List<LivingEntity> = emptyList()

    fun forceRespawn(profileId: String): Boolean {
        val key = profileId.lowercase()
        val state = runtimeStates[key] ?: return false
        state.deadUntilEpochMs = 0L
        state.isInsideHome = false
        savePersistedState()
        return true
    }

    fun createProfileAtLocation(id: String, role: NpcRole, displayName: String, loc: Location, jobOverride: String? = null): NpcProfile {
        val key = id.lowercase().replace(Regex("[^a-z0-9_]"), "_")
        val homeNodeId = "${key}_home"
        if (WaypointGraph.get(homeNodeId) == null) {
            WaypointGraph.addNode(homeNodeId, loc)
        }

        val dir = File(plugin.dataFolder, "npcs")
        dir.mkdirs()
        val file = File(dir, "$key.yml")

        val isCop = role == NpcRole.COP
        val yamlText = """
            id: "$key"
            name: "$displayName"
            role: "${role.name}"
            job: "${jobOverride?.lowercase() ?: if (isCop) "cop" else "citizen"}"
            story: "A resident of North City with their own daily routine and secrets."
            dialogue-id: "${if (isCop) "marcus" else ""}"
            home-node: "$homeNodeId"

            personality:
              traits: [${if (isCop) "strict, observant" else "cautious, streetwise"}]
              speech-style: "${if (isCop) "formal" else "casual"}"
              favorite-item: "coffee"
              hated-item: "exposed_weapon"
              nocturnal: false

            schedule:
              - time: "07:00"
                node: "$homeNodeId"
                action: "WALK_TO"
                activity: "starting_day"
              - time: "22:00"
                node: "$homeNodeId"
                action: "ENTER_HOME"
                activity: "sleeping"
        """.trimIndent() + "\n"

        file.writeText(yamlText, Charsets.UTF_8)
        val profile = parseProfileFile(file)!!
        profiles[profile.id] = profile
        runtimeStates[profile.id] = NpcRuntimeState(
            profileId = profile.id,
            currentNodeId = homeNodeId,
            targetNodeId = homeNodeId,
            worldName = loc.world.name,
            virtualX = loc.x,
            virtualY = loc.y,
            virtualZ = loc.z
        )
        return profile
    }

    // ==========================================================
    // Core Daily Loop & Hybrid Virtual/Physical Simulation
    // ==========================================================
    private fun tickSchedulesAndLifecycle() {
        val cfg = DialogConfig.npcLife
        if (!cfg.enabled) return
        val world = getPrimaryWorld() ?: return

        val nowMs = System.currentTimeMillis()
        val currentDay = currentInGameDay(world)
        val timeOfDay = world.time

        // Detect In-Game Day Rollover -> continuous NPC day loop & pocket regeneration!
        if (lastObservedDay >= 0 && currentDay > lastObservedDay) {
            plugin.logger.info("[NorthCityLife] New in-game day started: Day $currentDay. Resetting daily NPC loops & pockets.")
            StealManager.clearStaleDays(currentDay)
            com.northcity.dialog.sales.StreetSaleManager.clearStaleDays(currentDay)
        }
        lastObservedDay = currentDay

        val radiusSq = cfg.proximitySpawnRadius * cfg.proximitySpawnRadius

        for (profile in profiles.values) {
            val state = runtimeStates.computeIfAbsent(profile.id) {
                val homeLoc = WaypointGraph.get(profile.homeNodeId)?.toLocation()
                NpcRuntimeState(
                    profileId = profile.id,
                    currentNodeId = profile.homeNodeId,
                    targetNodeId = profile.homeNodeId,
                    worldName = homeLoc?.world?.name ?: world.name,
                    virtualX = homeLoc?.x ?: world.spawnLocation.x,
                    virtualY = homeLoc?.y ?: world.spawnLocation.y,
                    virtualZ = homeLoc?.z ?: world.spawnLocation.z
                )
            }

            // 1. Check 20-minute real-time death respawn timer
            if (state.isDead(nowMs)) {
                ensureDespawned(state)
                continue
            } else if (state.deadUntilEpochMs > 0L) {
                // 20 minutes just elapsed -> NPC returns to life!
                state.deadUntilEpochMs = 0L
                savePersistedState()
                plugin.logger.info("[NorthCityLife] ${profile.name} has returned to life after 20 minutes.")
            }

            // 2. Check 6 in-game day cop firearm re-issue
            if (profile.role == NpcRole.COP && state.disarmedUntilDay > 0L && currentDay >= state.disarmedUntilDay) {
                state.disarmedUntilDay = 0L
                savePersistedState()
                state.fancyKey?.let { FancyNpcsHook.getManagedByKey(it) }?.let { cop ->
                    cop.disarmedUntilDay = 0L
                }
                plugin.logger.info("[NorthCityLife] Officer ${profile.name} regained their service pistol after 6 in-game days.")
            }

            // 2.5 Meetup Override Priority! (NPC temporarily leaves work/home to walk to a customer order meetup!)
            if (state.hasMeetupOverride()) {
                val dest = state.meetupOverrideDest!!
                val fKey = state.fancyKey ?: "nc_life_${profile.id}"
                val vLoc = state.virtualLocation() ?: dest
                val playerNear = dest.world.players.any { p ->
                    p.location.distanceSquared(vLoc) <= radiusSq || p.location.distanceSquared(dest) <= radiusSq
                }
                if (playerNear) {
                    if (FancyNpcsHook.getManagedByKey(fKey) == null) {
                        spawnManagedNpc(profile, state, vLoc, currentDay)
                    } else {
                        FancyNpcsHook.getManagedByKey(fKey)?.let { m ->
                            state.virtualX = m.location.x
                            state.virtualY = m.location.y
                            state.virtualZ = m.location.z
                            state.worldName = m.location.world.name
                        }
                    }
                } else {
                    // Hybrid virtual walk progress so NPC arrives accurately on time even with unloaded chunks!
                    ensureDespawned(state)
                    if (!state.meetupOverrideArrived) {
                        val elapsedSec = ((nowMs - state.meetupOverrideStartedMs) / 1000.0).coerceAtLeast(0.0)
                        val speedBps = com.northcity.dialog.config.DialogConfig.phone.meetupWalkSpeedBpt * 20.0
                        val walkedDist = elapsedSec * speedBps
                        if (walkedDist >= state.meetupOverrideTotalDist) {
                            state.meetupOverrideArrived = true
                            state.virtualX = dest.x
                            state.virtualY = dest.y
                            state.virtualZ = dest.z
                            state.worldName = dest.world.name
                            state.meetupOverrideIndex = state.meetupOverrideWaypoints.size
                        } else if (state.meetupOverrideWaypoints.isNotEmpty()) {
                            val ratio = (walkedDist / state.meetupOverrideTotalDist.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
                            val targetIdx = (ratio * state.meetupOverrideWaypoints.lastIndex).toInt().coerceIn(0, state.meetupOverrideWaypoints.lastIndex)
                            val pt = state.meetupOverrideWaypoints[targetIdx]
                            state.meetupOverrideIndex = targetIdx
                            state.virtualX = pt.x
                            state.virtualY = pt.y
                            state.virtualZ = pt.z
                            state.worldName = pt.world.name
                        }
                    }
                }
                continue
            }

            // 3. Determine active schedule entry for current in-game clock time
            val slot = resolveActiveSlot(profile, timeOfDay) ?: continue
            state.currentActivity = slot.activity

            val targetNode = WaypointGraph.get(slot.targetNodeId) ?: continue
            if (state.worldName.isBlank()) {
                state.worldName = targetNode.worldName
                state.virtualX = targetNode.x
                state.virtualY = targetNode.y
                state.virtualZ = targetNode.z
                state.currentNodeId = targetNode.id
            }

            // 4. Plan route whenever target node changes
            if (state.targetNodeId != targetNode.id) {
                state.targetNodeId = targetNode.id
                val startNode = state.currentNodeId.ifBlank { profile.homeNodeId }
                val path = WaypointGraph.findShortestPath(startNode, targetNode.id)
                state.activeRoute = path.toMutableList()
                state.routeIndex = 0
                if (slot.action != ScheduleAction.ENTER_HOME) {
                    state.isInsideHome = false
                }
            }

            // 5. Handle ENTER_HOME sleep/despawn once NPC arrives at home node
            if (slot.action == ScheduleAction.ENTER_HOME && state.currentNodeId == targetNode.id && state.routeIndex >= state.activeRoute.size - 1) {
                state.isInsideHome = true
                ensureDespawned(state)
                continue
            }

            if (state.isInsideHome && slot.action != ScheduleAction.ENTER_HOME) {
                state.isInsideHome = false
            }

            // 6. Hybrid Proximity Check: only materialize physical entity when a player is nearby!
            val vLoc = state.virtualLocation() ?: continue
            val playerNearby = vLoc.world.players.any { p ->
                p.location.distanceSquared(vLoc) <= radiusSq
            }

            if (playerNearby) {
                val fKey = state.fancyKey ?: "nc_life_${profile.id}"
                val managed = FancyNpcsHook.getManagedByKey(fKey)
                if (managed == null) {
                    spawnManagedNpc(profile, state, vLoc, currentDay)
                } else {
                    state.virtualX = managed.location.x
                    state.virtualY = managed.location.y
                    state.virtualZ = managed.location.z
                    state.worldName = managed.location.world.name
                }
            } else {
                // No players nearby: despawn entity & advance virtually straight to scheduled node
                ensureDespawned(state)
                state.currentNodeId = targetNode.id
                state.virtualX = targetNode.x
                state.virtualY = targetNode.y
                state.virtualZ = targetNode.z
                state.worldName = targetNode.worldName
                state.routeIndex = (state.activeRoute.size - 1).coerceAtLeast(0)
            }
        }
    }

    private fun tickMovement() {
        val speed = DialogConfig.npcLife.walkSpeedPerTick
        for (profile in profiles.values) {
            val state = runtimeStates[profile.id] ?: continue
            if (state.isDead() || state.isInsideHome) continue
            val fKey = state.fancyKey ?: continue
            val managed = FancyNpcsHook.getManagedByKey(fKey) ?: continue

            if (StealManager.isNpcBusy(managed.entityUuid) || PoliceWantedManager.isCopBusy(managed.key)) continue

            // Drive active Meetup Override walk (smooth FancyNpc walking + anti-stuck recovery!)
            if (state.hasMeetupOverride()) {
                val dest = state.meetupOverrideDest!!
                if (state.meetupOverrideArrived) {
                    continue
                }
                val meetupSpeed = com.northcity.dialog.config.DialogConfig.phone.meetupWalkSpeedBpt
                val nextPt = state.meetupOverrideWaypoints.getOrNull(state.meetupOverrideIndex) ?: dest
                if (nextPt.world != managed.location.world) {
                    state.meetupOverrideArrived = true
                    continue
                }
                val dx = nextPt.x - managed.location.x
                val dz = nextPt.z - managed.location.z
                val distSq = dx * dx + dz * dz
                if (distSq <= 1.8 * 1.8) {
                    if (state.meetupOverrideIndex < state.meetupOverrideWaypoints.size - 1) {
                        state.meetupOverrideIndex++
                        state.meetupStuckTicks = 0
                    } else {
                        state.meetupOverrideArrived = true
                        state.currentActivity = "Waiting at meetup (${state.meetupOverrideLabel})"
                        FancyNpcsHook.moveManagedNpc(managed.key, dest.clone().apply { yaw = managed.location.yaw })
                    }
                    continue
                }
                // Check final arrival directly if already close to destination
                val finalDx = dest.x - managed.location.x
                val finalDz = dest.z - managed.location.z
                if (finalDx * finalDx + finalDz * finalDz <= 2.1 * 2.1) {
                    state.meetupOverrideArrived = true
                    state.currentActivity = "Waiting at meetup (${state.meetupOverrideLabel})"
                    continue
                }
                FancyNpcsHook.stepMoveTowards(managed.key, nextPt, meetupSpeed)
                val movedSq = (managed.location.x - state.meetupLastX) * (managed.location.x - state.meetupLastX) +
                    (managed.location.z - state.meetupLastZ) * (managed.location.z - state.meetupLastZ)
                state.meetupLastX = managed.location.x
                state.meetupLastZ = managed.location.z
                if (movedSq < 0.0004) {
                    state.meetupStuckTicks++
                    if (state.meetupStuckTicks >= 60) {
                        state.meetupStuckTicks = 0
                        if (state.meetupOverrideIndex < state.meetupOverrideWaypoints.size - 1) {
                            state.meetupOverrideIndex++
                            FancyNpcsHook.moveManagedNpc(managed.key, state.meetupOverrideWaypoints[state.meetupOverrideIndex])
                        } else {
                            state.meetupOverrideArrived = true
                            FancyNpcsHook.moveManagedNpc(managed.key, dest)
                        }
                    }
                } else {
                    state.meetupStuckTicks = 0
                }
                state.virtualX = managed.location.x
                state.virtualY = managed.location.y
                state.virtualZ = managed.location.z
                continue
            }

            val nextNodeId = state.activeRoute.getOrNull(state.routeIndex) ?: continue
            val nextNode = WaypointGraph.get(nextNodeId) ?: continue
            val dest = nextNode.toLocation() ?: continue
            if (dest.world != managed.location.world) continue

            val dx = dest.x - managed.location.x
            val dz = dest.z - managed.location.z
            val distSq = dx * dx + dz * dz

            if (distSq <= 1.25 * 1.25) {
                state.currentNodeId = nextNodeId
                if (state.routeIndex < state.activeRoute.size - 1) {
                    state.routeIndex++
                }
                continue
            }

            FancyNpcsHook.stepMoveTowards(managed.key, dest, speed * 0.85)
        }
    }

    private fun resolveActiveSlot(profile: NpcProfile, timeOfDay: Long): ScheduleSlot? {
        if (profile.schedule.isEmpty()) return null
        val sorted = profile.schedule.sortedBy { it.startTick }
        var active = sorted.last()
        for (slot in sorted) {
            if (slot.startTick <= timeOfDay) {
                active = slot
            } else {
                break
            }
        }
        return active
    }

    private fun spawnManagedNpc(profile: NpcProfile, state: NpcRuntimeState, loc: Location, currentDay: Long) {
        val fKey = "nc_life_${profile.id}"
        val miniName = if (profile.role == NpcRole.COP) {
            "<#56B4FF><bold>★ ${profile.name}"
        } else if (profile.personality.nocturnal) {
            "<#58B8C2>${profile.name}"
        } else {
            "<#FCC860>${profile.name}"
        }
        val managed = FancyNpcsHook.spawnManagedNpc(
            key = fKey,
            role = ManagedNpcRole.LIFE_NPC,
            refId = profile.id,
            displayName = profile.name,
            miniMessageName = miniName,
            jobId = if (profile.role == NpcRole.COP) "cop" else profile.jobId,
            location = loc,
            skin = profile.skin,
            stealable = true,
            turnToPlayer = false
        )
        if (profile.role == NpcRole.COP && state.isDisarmed(currentDay)) {
            managed.disarmedUntilDay = state.disarmedUntilDay
        }
        state.entityUuid = managed.entityUuid
        state.fancyKey = managed.key
    }

    private fun ensureDespawned(state: NpcRuntimeState) {
        val fKey = state.fancyKey ?: return
        FancyNpcsHook.removeManagedNpc(fKey)
        state.fancyKey = null
        state.entityUuid = null
    }

    // ==========================================================
    // YAML Loading & Persistence
    // ==========================================================
    private fun loadProfiles(plugin: Plugin) {
        profiles.clear()
        val dir = File(plugin.dataFolder, "npcs")
        if (!dir.exists()) {
            dir.mkdirs()
            File(dir, "dr_lena.yml").writeText(SAMPLE_DR_LENA, Charsets.UTF_8)
            File(dir, "sewer_rico.yml").writeText(SAMPLE_SEWER_RICO, Charsets.UTF_8)
            File(dir, "officer_marcus.yml").writeText(SAMPLE_OFFICER_MARCUS, Charsets.UTF_8)
            File(dir, "officer_kane.yml").writeText(SAMPLE_OFFICER_KANE, Charsets.UTF_8)
            File(dir, "homeless_eddie.yml").writeText(SAMPLE_HOMELESS_EDDIE, Charsets.UTF_8)
        }

        val files = dir.listFiles { f -> f.isFile && (f.name.endsWith(".yml") || f.name.endsWith(".yaml")) } ?: emptyArray()
        for (file in files) {
            runCatching {
                val p = parseProfileFile(file)
                if (p != null) {
                    profiles[p.id] = p
                }
            }.onFailure { err ->
                plugin.logger.warning("[NorthCityLife] Failed to load NPC ${file.name}: ${err.message}")
            }
        }
    }

    private fun parseProfileFile(file: File): NpcProfile? {
        val yaml = YamlConfiguration.loadConfiguration(file)
        val id = (yaml.getString("id") ?: file.nameWithoutExtension).lowercase()
        val name = yaml.getString("name") ?: id
        val role = NpcRole.parse(yaml.getString("role"))
        val jobId = (yaml.getString("job") ?: if (role == NpcRole.COP) "cop" else "citizen").lowercase()
        val story = yaml.getString("story") ?: "North City resident."
        val dialogueId = yaml.getString("dialogue-id")?.takeIf { it.isNotBlank() }
        val shopId = yaml.getString("shop-id")?.takeIf { it.isNotBlank() }?.lowercase()
        val skin = yaml.getString("skin") ?: ""
        val homeNode = (yaml.getString("home-node") ?: "${id}_home").lowercase()
        val regionId = (yaml.getString("region-id") ?: "").trim().lowercase()

        val pSec = yaml.getConfigurationSection("personality")
        val traits = pSec?.getStringList("traits")?.takeIf { it.isNotEmpty() } ?: listOf("neutral")
        val nocturnal = pSec?.getBoolean("nocturnal", false) ?: false
        val knifeOverride = if (pSec != null && pSec.contains("knife-attack-chance")) {
            pSec.getDouble("knife-attack-chance").coerceIn(0.0, 1.0)
        } else {
            when {
                traits.any { it.equals("aggressive", true) || it.equals("violent", true) } -> 0.85
                traits.any { it.equals("cautious", true) || it.equals("peaceful", true) } -> 0.15
                else -> null
            }
        }

        val personality = NpcPersonality(
            traits = traits,
            speechStyle = pSec?.getString("speech-style") ?: "casual",
            favoriteItem = pSec?.getString("favorite-item") ?: "coffee",
            hatedItem = pSec?.getString("hated-item") ?: "weapon",
            knifeChanceOverride = knifeOverride,
            nocturnal = nocturnal
        )

        val schedule = mutableListOf<ScheduleSlot>()
        val rawList = yaml.getMapList("schedule")
        for (entry in rawList) {
            val timeStr = entry["time"]?.toString() ?: "06:00"
            val nodeStr = entry["node"]?.toString()?.lowercase() ?: homeNode
            val action = ScheduleAction.parse(entry["action"]?.toString())
            val activity = entry["activity"]?.toString() ?: "roaming"
            schedule.add(ScheduleSlot(timeStr, parseClockToTick(timeStr), nodeStr, action, activity))
        }

        return NpcProfile(id, name, role, jobId, story, dialogueId, shopId, skin, homeNode, regionId, personality, schedule)
    }

    private fun loadPersistedState() {
        val f = stateFile ?: return
        if (!f.exists()) return
        val yaml = YamlConfiguration.loadConfiguration(f)
        val sec = yaml.getConfigurationSection("states") ?: return
        for (pid in sec.getKeys(false)) {
            val sub = sec.getConfigurationSection(pid) ?: continue
            val st = runtimeStates.computeIfAbsent(pid.lowercase()) { NpcRuntimeState(pid.lowercase()) }
            st.deadUntilEpochMs = sub.getLong("dead-until-ms", 0L)
            st.disarmedUntilDay = sub.getLong("disarmed-until-day", 0L)
            st.currentNodeId = sub.getString("last-node") ?: st.currentNodeId
        }
    }

    fun savePersistedState() {
        val f = stateFile ?: return
        val yaml = YamlConfiguration()
        for ((pid, st) in runtimeStates) {
            yaml.set("states.$pid.dead-until-ms", st.deadUntilEpochMs)
            yaml.set("states.$pid.disarmed-until-day", st.disarmedUntilDay)
            yaml.set("states.$pid.last-node", st.currentNodeId)
        }
        runCatching { yaml.save(f) }
    }

    private fun loadTrust() {
        val f = trustFile ?: return
        val yaml = com.northcity.dialog.util.SafeStorage.loadYaml(f, "npc_trust")
        val sec = yaml.getConfigurationSection("trust") ?: return
        for (key in sec.getKeys(false)) {
            playerTrust[key] = sec.getInt(key, 0)
        }
    }

    private fun saveTrust() {
        val f = trustFile ?: return
        val yaml = YamlConfiguration()
        for ((key, value) in playerTrust) {
            yaml.set("trust.$key", value)
        }
        com.northcity.dialog.util.SafeStorage.saveYamlAsync(f, yaml, "npc_trust")
    }

    // ==========================================================
    // 4 Starter North City NPC Profiles (Day, Night-Only Sewer, Day Cop, Night Cop)
    // ==========================================================
    private val SAMPLE_DR_LENA = """
        id: "dr_lena"
        name: "Dr. Lena Vance"
        role: "CITIZEN"
        job: "doctor"
        story: "Lead physician at North City Medical. Overworked, cautious, and always needs coffee."
        dialogue-id: ""
        home-node: "apt_lena"
        region-id: "hospital"

        personality:
          traits: [cautious, empathetic, overworked]
          speech-style: "calm_professional"
          favorite-item: "hot_coffee"
          hated-item: "exposed_weapon"
          knife-attack-chance: 0.15
          nocturnal: false

        schedule:
          - time: "07:00"
            node: "corner_cafe"
            action: "WALK_TO"
            activity: "buying_coffee"
          - time: "08:00"
            node: "north_hospital"
            action: "WALK_TO"
            activity: "hospital_shift"
          - time: "20:00"
            node: "apt_lena"
            action: "ENTER_HOME"
            activity: "sleeping"
    """.trimIndent() + "\n"

    private val SAMPLE_SEWER_RICO = """
        id: "sewer_rico"
        name: "Sewer Technician"
        role: "CITIZEN"
        job: "technician"
        story: "Knows every spiderweb tunnel under North City. Only comes out after sunset."
        dialogue-id: "sewer_tech"
        home-node: "sewer_hideout"
        region-id: "sewers"

        personality:
          traits: [paranoid, aggressive, night_owl]
          speech-style: "gritty"
          favorite-item: "flashlight"
          hated-item: "police_badge"
          knife-attack-chance: 0.85
          nocturnal: true

        schedule:
          - time: "05:00"
            node: "sewer_hideout"
            action: "ENTER_HOME"
            activity: "hiding_daytime"
          - time: "19:00"
            node: "sewer_hub"
            action: "PATROL"
            activity: "night_sewer_rounds"
          - time: "01:00"
            node: "sewer_north_exit"
            action: "WALK_TO"
            activity: "checking_grates"
    """.trimIndent() + "\n"

    private val SAMPLE_OFFICER_MARCUS = """
        id: "officer_marcus"
        name: "Officer Marcus"
        role: "COP"
        job: "cop"
        story: "Veteran North City patrol officer watching the residential blocks and hospital road."
        dialogue-id: "marcus"
        home-node: "police_hq"
        region-id: "westville"

        personality:
          traits: [strict, observant]
          speech-style: "formal"
          favorite-item: "donut"
          hated-item: "contraband"
          nocturnal: false

        schedule:
          - time: "06:00"
            node: "main_street"
            action: "PATROL"
            activity: "morning_patrol"
          - time: "13:00"
            node: "north_hospital"
            action: "PATROL"
            activity: "hospital_watch"
          - time: "22:00"
            node: "police_hq"
            action: "ENTER_HOME"
            activity: "off_duty"
    """.trimIndent() + "\n"

    private val SAMPLE_HOMELESS_EDDIE = """
        id: "homeless_eddie"
        name: "Old Eddie"
        role: "CITIZEN"
        job: "homeless"
        story: "Lives near the downtown overpass and knows every secret alley and stash spot."
        dialogue-id: ""
        home-node: "town_square"
        personality:
          traits: ["humble", "observant", "streetwise"]
          speech-style: "casual"
          trust-level: 5
        schedule:
          - from: 0
            to: 12000
            node: "town_square"
            action: "Panhandling on the Avenue"
          - from: 12000
            to: 24000
            node: "town_square"
            action: "Resting Near the Overpass"
    """.trimIndent() + "\n"

    private val SAMPLE_OFFICER_KANE = """
        id: "officer_kane"
        name: "Officer Kane"
        role: "COP"
        job: "cop"
        story: "Night-shift patrol officer who watches the back alleys and sewer grates after dark."
        dialogue-id: ""
        home-node: "police_hq"

        personality:
          traits: [aggressive, night_owl, suspicious]
          speech-style: "blunt"
          favorite-item: "energy_drink"
          hated-item: "lockpick"
          nocturnal: true

        schedule:
          - time: "06:00"
            node: "police_hq"
            action: "ENTER_HOME"
            activity: "off_duty_day"
          - time: "20:00"
            node: "main_street"
            action: "PATROL"
            activity: "night_watch"
          - time: "01:00"
            node: "sewer_north_exit"
            action: "PATROL"
            activity: "alley_patrol"
    """.trimIndent() + "\n"
}
