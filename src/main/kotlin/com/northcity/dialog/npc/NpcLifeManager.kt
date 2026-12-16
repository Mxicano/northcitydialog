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
import org.bukkit.entity.EntityType
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.Villager
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.LeatherArmorMeta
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
            val uid = state.entityUuid ?: continue
            Bukkit.getEntity(uid)?.remove()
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
    fun isCopDisarmed(entity: LivingEntity): Boolean {
        val currentDay = currentInGameDay(entity.world)
        val pid = getProfileId(entity)
        if (pid != null) {
            val st = runtimeStates[pid]
            if (st != null && st.isDisarmed(currentDay)) return true
        }
        val pdcUntil = entity.persistentDataContainer.get(disarmedUntilKey, PersistentDataType.LONG) ?: 0L
        return pdcUntil > currentDay
    }

    fun disarmCopUntilDay(entity: LivingEntity, untilDay: Long) {
        val pid = getProfileId(entity)
        if (pid != null) {
            val st = runtimeStates[pid]
            if (st != null && untilDay > st.disarmedUntilDay) {
                st.disarmedUntilDay = untilDay
                savePersistedState()
            }
        }
        val existing = entity.persistentDataContainer.get(disarmedUntilKey, PersistentDataType.LONG) ?: 0L
        if (untilDay > existing) {
            entity.persistentDataContainer.set(disarmedUntilKey, PersistentDataType.LONG, untilDay)
        }
        updateCopHeldGear(entity, disarmed = true)
    }

    fun updateCopHeldGear(cop: LivingEntity, disarmed: Boolean) {
        val eq = cop.equipment ?: return
        if (disarmed) {
            // Unarmed / baton-only while within 6-day penalty
            val baton = ItemStack(Material.STICK).apply {
                editMeta { m -> m.displayName(Component.text("Police Baton (No Sidearm)", NamedTextColor.GRAY)) }
            }
            eq.setItemInMainHand(baton)
        } else {
            val taser = ItemStack(Material.LIGHTNING_ROD).apply {
                editMeta { m -> m.displayName(Component.text("Police Taser", TextColor.color(0x56B4FF))) }
            }
            eq.setItemInMainHand(taser)
        }
    }

    /**
     * Returns all currently spawned, living, managed Police Officers in the given world.
     */
    fun getLivingManagedCops(world: World): List<LivingEntity> {
        val out = mutableListOf<LivingEntity>()
        for (profile in profiles.values) {
            if (profile.role != NpcRole.COP) continue
            val state = runtimeStates[profile.id] ?: continue
            if (state.isDead() || state.isInsideHome) continue
            val uid = state.entityUuid ?: continue
            val ent = Bukkit.getEntity(uid) as? LivingEntity ?: continue
            if (!ent.isDead && ent.world == world) {
                out.add(ent)
            }
        }
        return out
    }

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
                state.entityUuid?.let { Bukkit.getEntity(it) as? LivingEntity }?.let { cop ->
                    cop.persistentDataContainer.remove(disarmedUntilKey)
                    updateCopHeldGear(cop, disarmed = false)
                }
                plugin.logger.info("[NorthCityLife] Officer ${profile.name} regained their service pistol after 6 in-game days.")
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
                val ent = state.entityUuid?.let { Bukkit.getEntity(it) as? LivingEntity }
                if (ent == null || ent.isDead || !ent.isValid) {
                    spawnManagedNpc(profile, state, vLoc, currentDay)
                } else {
                    // Sync virtual position from physical entity
                    state.virtualX = ent.location.x
                    state.virtualY = ent.location.y
                    state.virtualZ = ent.location.z
                    state.worldName = ent.world.name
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
            val uid = state.entityUuid ?: continue
            val ent = Bukkit.getEntity(uid) as? LivingEntity ?: continue
            if (ent.isDead || !ent.isValid) continue

            // Don't override NPC movement if they are actively chasing a thief, calling police, or pursuing a wanted player!
            if (StealManager.isNpcBusy(uid) || PoliceWantedManager.isCopBusy(uid)) continue

            val nextNodeId = state.activeRoute.getOrNull(state.routeIndex) ?: continue
            val nextNode = WaypointGraph.get(nextNodeId) ?: continue
            val dest = nextNode.toLocation() ?: continue
            if (dest.world != ent.world) continue

            val delta = dest.toVector().subtract(ent.location.toVector())
            val horiz = delta.clone().setY(0.0)
            val distSq = horiz.lengthSquared()

            if (distSq <= 1.25 * 1.25) {
                state.currentNodeId = nextNodeId
                if (state.routeIndex < state.activeRoute.size - 1) {
                    state.routeIndex++
                }
                continue
            }

            val dir = horiz.normalize()
            val rotLoc = ent.location.clone().setDirection(dir)
            ent.setRotation(rotLoc.yaw, 0f)
            val curVel = ent.velocity
            ent.velocity = Vector(dir.x * speed, curVel.y, dir.z * speed)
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
        val npc = loc.world.spawnEntity(loc, EntityType.VILLAGER) as Villager
        npc.isPersistent = false // Managed dynamically by NpcLifeManager
        npc.removeWhenFarAway = false
        npc.persistentDataContainer.set(profileIdKey, PersistentDataType.STRING, profile.id)
        npc.persistentDataContainer.set(jobIdKey, PersistentDataType.STRING, profile.jobId)
        npc.persistentDataContainer.set(StealManager.stealableKey, PersistentDataType.BYTE, 1.toByte())

        if (profile.role == NpcRole.COP) {
            npc.profession = Villager.Profession.NITWIT
            npc.customName(Component.text("★ ${profile.name}", TextColor.color(0x56B4FF), TextDecoration.BOLD))
            npc.isCustomNameVisible = true
            npc.persistentDataContainer.set(PoliceWantedManager.roleKey, PersistentDataType.STRING, "cop")
            if (state.isDisarmed(currentDay)) {
                npc.persistentDataContainer.set(disarmedUntilKey, PersistentDataType.LONG, state.disarmedUntilDay)
            }
            npc.equipment?.let { eq ->
                eq.helmet = dyedArmor(Material.LEATHER_HELMET, Color.fromRGB(22, 36, 72))
                eq.chestplate = dyedArmor(Material.LEATHER_CHESTPLATE, Color.fromRGB(24, 42, 86))
                eq.leggings = dyedArmor(Material.LEATHER_LEGGINGS, Color.fromRGB(18, 24, 42))
                eq.boots = dyedArmor(Material.LEATHER_BOOTS, Color.fromRGB(12, 14, 18))
            }
            updateCopHeldGear(npc, disarmed = state.isDisarmed(currentDay))
        } else {
            npc.profession = Villager.Profession.NONE
            val nameCol = if (profile.personality.nocturnal) TextColor.color(0x58B8C2) else TextColor.color(0xFCC860)
            npc.customName(Component.text(profile.name, nameCol))
            npc.isCustomNameVisible = true
        }

        state.entityUuid = npc.uniqueId
    }

    private fun ensureDespawned(state: NpcRuntimeState) {
        val uid = state.entityUuid ?: return
        Bukkit.getEntity(uid)?.remove()
        state.entityUuid = null
    }

    private fun dyedArmor(mat: Material, color: Color): ItemStack = ItemStack(mat).apply {
        val meta = itemMeta as? LeatherArmorMeta ?: return@apply
        meta.setColor(color)
        itemMeta = meta
    }

    // ==========================================================
    // Events: 20m Death Respawn, 6-Day Cop Disarm, & Right-Click Dialogue
    // ==========================================================
    @EventHandler(priority = EventPriority.MONITOR)
    fun onNpcDeath(event: EntityDeathEvent) {
        val victim = event.entity
        val pid = getProfileId(victim)
        val isCop = PoliceWantedManager.isCop(victim)
        val currentDay = currentInGameDay(victim.world)
        val cfg = DialogConfig.npcLife

        if (pid != null) {
            val state = runtimeStates[pid]
            val profile = profiles[pid]
            if (state != null && profile != null) {
                state.entityUuid = null
                state.deadUntilEpochMs = System.currentTimeMillis() + (cfg.respawnDelayMinutes * 60_000L)

                if (profile.role == NpcRole.COP) {
                    state.disarmedUntilDay = currentDay + cfg.copDisarmedInGameDays
                }
                savePersistedState()

                val killer = victim.killer
                if (killer != null) {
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
            }
        } else if (isCop) {
            // Even temporary patrol backup cops notify PoliceWantedManager cleanly on death
            PoliceWantedManager.onCopKilled(victim.uniqueId)
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onNpcRightClick(event: PlayerInteractEntityEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        val player = event.player
        if (player.isSneaking || StealManager.isStealing(player.uniqueId)) return
        val living = event.rightClicked as? LivingEntity ?: return
        val pid = getProfileId(living) ?: return
        val profile = profiles[pid] ?: return

        event.isCancelled = true
        NpcVoiceManager.speakForJob(player, profile.jobId, profile.name, living.location)
        if (!profile.shopId.isNullOrBlank() && com.northcity.dialog.shop.ShopManager.openShop(player, profile.shopId)) {
            return
        }
        if (profile.jobId.equals("homeless", ignoreCase = true)) {
            NpcAmbientAiManager.openHomelessBegDialog(player, living, profile.name)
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
                rawOptions = emptyList(),
                origin = player.location.clone(),
                onSelectOption = {},
                onAdvance = {},
                onCancel = {}
            )
            DialogManager.start(session)
        }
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
        val homeNode = (yaml.getString("home-node") ?: "${id}_home").lowercase()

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

        return NpcProfile(id, name, role, jobId, story, dialogueId, shopId, homeNode, personality, schedule)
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
