package com.northcity.dialog.police

import com.northcity.dialog.compat.FancyNpcsHook
import com.northcity.dialog.compat.ManagedFancyNpc
import com.northcity.dialog.compat.ManagedNpcRole
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.npc.NpcLifeManager
import com.northcity.dialog.npc.NpcVoiceManager
import com.northcity.dialog.npc.NpcVoiceType
import com.northcity.dialog.npc.WaypointGraph
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.Plugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.scheduler.BukkitTask
import java.util.Random
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.cos
import kotlin.math.sin

enum class WantedPhase(
    val displayTitle: String,
    val barColor: BossBar.Color,
    val titleColor: TextColor
) {
    NONE("CLEAR", BossBar.Color.WHITE, TextColor.color(0x5BFF82)),
    INVESTIGATING("INVESTIGATING", BossBar.Color.YELLOW, TextColor.color(0xFCC860)),
    UNDER_ARREST("UNDER ARREST", BossBar.Color.BLUE, TextColor.color(0x56B4FF)),
    WANTED_DEAD_OR_ALIVE("WANTED DEAD OR ALIVE", BossBar.Color.RED, TextColor.color(0xFF4D4D));

    fun durationTicks(): Int {
        val cfg = DialogConfig.police
        return when (this) {
            NONE -> 0
            INVESTIGATING -> cfg.investigatingSeconds * 20
            UNDER_ARREST -> cfg.underArrestSeconds * 20
            WANTED_DEAD_OR_ALIVE -> cfg.deadOrAliveSeconds * 20
        }
    }
}

private data class WantedState(
    var phase: WantedPhase,
    var remainingTicks: Int,
    var maxTicks: Int,
    val bossBar: BossBar,
    var targetCopCount: Int,
    var spottedByCop: Boolean = false,
    var lastKnownLoc: Location,
    val assignedCopKeys: MutableSet<String> = linkedSetOf(),
    val temporaryBackupKeys: MutableSet<String> = linkedSetOf()
)

object PoliceWantedManager : Listener {
    private val wantedStates = ConcurrentHashMap<UUID, WantedState>()
    private val copWeaponCooldown = ConcurrentHashMap<String, Long>()
    private val rng = Random()
    private var copCounter = 0

    private val BACKUP_COP_NAMES = listOf(
        "Officer Miller", "Officer Reed", "Officer Cole", "Officer Grant", "Officer Brooks",
        "Officer Hayes", "Officer Shaw", "Officer Walsh", "Officer Dean", "Officer Price"
    )

    private lateinit var plugin: Plugin
    lateinit var roleKey: NamespacedKey
        private set
    lateinit var tempBackupKey: NamespacedKey
        private set

    private var tickTask: BukkitTask? = null

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.roleKey = NamespacedKey(plugin, "npc_role")
        this.tempBackupKey = NamespacedKey(plugin, "police_temp_backup")
        Bukkit.getPluginManager().registerEvents(this, plugin)

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickWantedPlayers()
        }, 1L, 1L)
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        for ((uuid, state) in wantedStates.toMap()) {
            Bukkit.getPlayer(uuid)?.hideBossBar(state.bossBar)
            despawnBackupCops(state)
        }
        wantedStates.clear()
        copWeaponCooldown.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun isCop(entity: LivingEntity): Boolean = false // Zero Villagers — all Cops are FancyNpcs!

    fun isCopBusy(copKey: String): Boolean =
        wantedStates.values.any { copKey in it.assignedCopKeys }

    fun getPhase(uuid: UUID): WantedPhase = wantedStates[uuid]?.phase ?: WantedPhase.NONE

    fun isSpottedByCop(uuid: UUID): Boolean = wantedStates[uuid]?.spottedByCop == true

    fun triggerInvestigating(player: Player) {
        val current = getPhase(player.uniqueId)
        if (current == WantedPhase.NONE) {
            setPhase(player, WantedPhase.INVESTIGATING, announce = true)
        } else {
            wantedStates[player.uniqueId]?.let { st ->
                st.remainingTicks = st.maxTicks
                st.lastKnownLoc = player.location.clone()
            }
        }
    }

    fun setPhase(player: Player, phase: WantedPhase, announce: Boolean = true) {
        if (!DialogConfig.police.enabled) return
        if (phase == WantedPhase.NONE) {
            clearWanted(player, silent = !announce)
            return
        }

        val uuid = player.uniqueId
        val duration = phase.durationTicks().coerceAtLeast(20)
        val count = targetCountForPhase(phase)

        val existing = wantedStates[uuid]
        val state = if (existing != null) {
            existing.phase = phase
            existing.maxTicks = duration
            existing.remainingTicks = duration
            existing.targetCopCount = count
            existing.lastKnownLoc = player.location.clone()
            existing.bossBar.color(phase.barColor)
            existing
        } else {
            val bar = BossBar.bossBar(
                buildTitle(phase, duration / 20, count, false),
                1.0f,
                phase.barColor,
                BossBar.Overlay.PROGRESS
            )
            player.showBossBar(bar)
            val created = WantedState(phase, duration, duration, bar, count, false, player.location.clone())
            wantedStates[uuid] = created
            created
        }

        ensurePhaseUnitsDispatched(player, state)
        updateBarTitle(state)
        if (announce) {
            playPhaseAlert(player, phase)
            player.sendMessage(
                Component.text("[North City PD] ", phase.titleColor, TextDecoration.BOLD)
                    .append(Component.text("Status: ${phase.displayTitle} (${state.targetCopCount} units responding)", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
        }
    }

    fun clearWanted(player: Player, silent: Boolean = false) {
        val state = wantedStates.remove(player.uniqueId) ?: return
        player.hideBossBar(state.bossBar)
        despawnBackupCops(state)
        if (!silent) {
            player.sendMessage(Component.text("[North City PD] Wanted status cleared.", NamedTextColor.GREEN))
        }
    }

    fun spawnTestCop(location: Location, name: String = "Sgt. Dante Morales", skin: String = "nc_cop_dante.png"): ManagedFancyNpc =
        spawnCopFancyNpc(location, name, isTemporaryBackup = false, skin = skin)

    private fun spawnCopFancyNpc(location: Location, name: String, isTemporaryBackup: Boolean, skin: String = ""): ManagedFancyNpc {
        copCounter++
        val prefix = if (isTemporaryBackup) "nc_backup_cop" else "nc_cop"
        val key = "${prefix}_${copCounter}_${location.blockX}_${location.blockZ}".replace("-", "n")
        return FancyNpcsHook.spawnManagedNpc(
            key = key,
            role = if (isTemporaryBackup) ManagedNpcRole.BACKUP_COP else ManagedNpcRole.COP,
            refId = key,
            displayName = name,
            miniMessageName = "<#56B4FF><bold>★ $name",
            jobId = "cop",
            location = location,
            skin = skin.ifBlank { com.northcity.dialog.npc.CityRosterBatch1.POLICE_SKINS[copCounter % com.northcity.dialog.npc.CityRosterBatch1.POLICE_SKINS.size] },
            stealable = !isTemporaryBackup,
            turnToPlayer = false
        )
    }

    /**
     * Triggered by FancyNpcsHook when a player punches (LEFT_CLICK) any Police FancyNpc!
     */
    fun onFancyCopHit(attacker: Player, cop: ManagedFancyNpc) {
        if (!DialogConfig.police.enabled) return
        NpcVoiceManager.speak(attacker, NpcVoiceType.COP, cop.displayName, cop.location)
        setPhase(attacker, WantedPhase.WANTED_DEAD_OR_ALIVE, announce = true)

        cop.health -= 5.0
        cop.location.world.spawnParticle(Particle.SMOKE, cop.eyeLocation(), 6, 0.2, 0.2, 0.2, 0.02)
        if (cop.health <= 0.0) {
            val currentDay = attacker.world.fullTime / 24_000L
            FancyNpcsHook.removeManagedNpc(cop.key)
            for (st in wantedStates.values) {
                st.assignedCopKeys.remove(cop.key)
                st.temporaryBackupKeys.remove(cop.key)
            }
            if (cop.role == ManagedNpcRole.LIFE_NPC) {
                NpcLifeManager.onFancyLifeNpcKilled(cop.refId, attacker, currentDay)
            } else {
                attacker.sendMessage(
                    Component.text("[North City PD] ", TextColor.color(0xFF4D4D), TextDecoration.BOLD)
                        .append(Component.text("${cop.displayName} is down! Backup units converging!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
            }
        }
    }

    private fun targetCountForPhase(phase: WantedPhase): Int {
        val cfg = DialogConfig.police
        return when (phase) {
            WantedPhase.NONE -> 0
            WantedPhase.INVESTIGATING -> if (cfg.investigatingMaxCops > cfg.investigatingMinCops) {
                cfg.investigatingMinCops + rng.nextInt(cfg.investigatingMaxCops - cfg.investigatingMinCops + 1)
            } else cfg.investigatingMinCops
            WantedPhase.UNDER_ARREST -> cfg.underArrestCops
            WantedPhase.WANTED_DEAD_OR_ALIVE -> cfg.deadOrAliveCops
        }
    }

    private fun despawnBackupCops(state: WantedState) {
        for (key in state.temporaryBackupKeys.toList()) {
            FancyNpcsHook.removeManagedNpc(key)
        }
        state.temporaryBackupKeys.clear()
        state.assignedCopKeys.clear()
    }

    private fun ensurePhaseUnitsDispatched(player: Player, state: WantedState) {
        state.assignedCopKeys.removeIf { key ->
            val cop = FancyNpcsHook.getManagedByKey(key)
            cop == null || cop.location.world != player.world
        }
        state.temporaryBackupKeys.removeIf { it !in state.assignedCopKeys }

        while (state.assignedCopKeys.size > state.targetCopCount && state.temporaryBackupKeys.isNotEmpty()) {
            val extra = state.temporaryBackupKeys.last()
            state.temporaryBackupKeys.remove(extra)
            state.assignedCopKeys.remove(extra)
            FancyNpcsHook.removeManagedNpc(extra)
        }

        if (state.assignedCopKeys.size >= state.targetCopCount) return

        // 1. Pull nearby living Police FancyNpcs already patrolling the city
        val nearbyWorldCops = FancyNpcsHook.allManagedNpcs()
            .filter { it.isCopRole() && it.location.world == player.world && it.key !in state.assignedCopKeys }
            .filter { it.location.distanceSquared(player.location) <= 64.0 * 64.0 }
            .sortedBy { it.location.distanceSquared(player.location) }

        for (cop in nearbyWorldCops) {
            if (state.assignedCopKeys.size >= state.targetCopCount) break
            state.assignedCopKeys.add(cop.key)
        }

        // 2. Dispatch backup FancyNpc police units to hit exact phase quota
        if (player.world.name.equals(DialogConfig.properties.worldName, ignoreCase = true)) return
        if (!DialogConfig.police.autoDispatchBackup) return
        val needed = state.targetCopCount - state.assignedCopKeys.size
        if (needed <= 0) return

        val candidateNodes = WaypointGraph.nearestNodes(player.location, minDist = 14.0, maxDist = 36.0, limit = needed)
        for (i in 0 until needed) {
            val spawnLoc = candidateNodes.getOrNull(i)?.toLocation() ?: findSafePerimeterLocation(player.location, i, needed)
            val officerName = BACKUP_COP_NAMES[(i + rng.nextInt(BACKUP_COP_NAMES.size)) % BACKUP_COP_NAMES.size]
            val backup = spawnCopFancyNpc(spawnLoc, officerName, isTemporaryBackup = true)
            state.assignedCopKeys.add(backup.key)
            state.temporaryBackupKeys.add(backup.key)
        }
    }

    private fun findSafePerimeterLocation(origin: Location, index: Int, total: Int): Location {
        val world = origin.world
        val baseAngle = (2.0 * Math.PI * index) / total.coerceAtLeast(1) + (rng.nextDouble() * 0.4)
        for (radius in listOf(18.0, 14.0, 10.0)) {
            val x = origin.x + cos(baseAngle) * radius
            val z = origin.z + sin(baseAngle) * radius
            val highestY = world.getHighestBlockYAt(x.toInt(), z.toInt()) + 1.0
            if (kotlin.math.abs(highestY - origin.y) <= 10.0) {
                return Location(world, x, highestY, z)
            }
        }
        return origin.clone().add(cos(baseAngle) * 12.0, 0.0, sin(baseAngle) * 12.0)
    }

    private fun tickWantedPlayers() {
        val cfg = DialogConfig.police
        val sightSq = cfg.copSightRange * cfg.copSightRange
        val taserSq = cfg.taserRange * cfg.taserRange
        val pistolSq = cfg.pistolRange * cfg.pistolRange
        val nowTick = Bukkit.getCurrentTick().toLong()
        val allWorldCops = FancyNpcsHook.allManagedNpcs().filter { it.isCopRole() }

        val iter = wantedStates.entries.iterator()
        while (iter.hasNext()) {
            val (uuid, state) = iter.next()
            val player = Bukkit.getPlayer(uuid)
            if (player == null || !player.isOnline) {
                despawnBackupCops(state)
                iter.remove()
                continue
            }

            val activeCops = state.assignedCopKeys.mapNotNull { FancyNpcsHook.getManagedByKey(it) }
                .filter { it.location.world == player.world }

            var spotted = false
            for (cop in allWorldCops) {
                if (cop.location.world != player.world) continue
                if (cop.location.distanceSquared(player.location) <= sightSq && FancyNpcsHook.hasLineOfSight(cop.location, player)) {
                    spotted = true
                    state.lastKnownLoc = player.location.clone()
                    if (state.phase == WantedPhase.INVESTIGATING) {
                        state.phase = WantedPhase.UNDER_ARREST
                        state.maxTicks = state.phase.durationTicks()
                        state.remainingTicks = state.maxTicks
                        state.targetCopCount = targetCountForPhase(WantedPhase.UNDER_ARREST)
                        state.bossBar.color(state.phase.barColor)
                        ensurePhaseUnitsDispatched(player, state)
                        playPhaseAlert(player, WantedPhase.UNDER_ARREST)
                    } else {
                        state.remainingTicks = state.maxTicks
                    }
                    break
                }
            }

            val currentDay = player.world.fullTime / 24_000L
            for (cop in activeCops) {
                val distSq = cop.location.distanceSquared(player.location)
                val hasLos = distSq <= sightSq && FancyNpcsHook.hasLineOfSight(cop.location, player)
                val moveTarget = if (hasLos) player.location else state.lastKnownLoc
                driveCopUnit(cop, player, moveTarget, state.phase, hasLos, distSq, taserSq, pistolSq, nowTick, currentDay)
            }

            state.spottedByCop = spotted
            if (!spotted) {
                state.remainingTicks--
                if (state.remainingTicks <= 0) {
                    iter.remove()
                    player.hideBossBar(state.bossBar)
                    despawnBackupCops(state)
                    player.sendMessage(
                        Component.text("[Police] ", TextColor.color(0x5BFF82), TextDecoration.BOLD)
                            .append(Component.text("Evaded! You are no longer wanted.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                    )
                    runCatching {
                        val s = Sound.sound(Key.key("minecraft:entity.experience_orb.pickup"), Sound.Source.MASTER, 0.5f, 1.4f)
                        player.playSound(s, Sound.Emitter.self())
                    }
                    continue
                }
            }

            val progress = (state.remainingTicks.toFloat() / state.maxTicks.toFloat()).coerceIn(0.0f, 1.0f)
            state.bossBar.progress(progress)
            if (state.remainingTicks % 5 == 0 || spotted) {
                updateBarTitle(state)
            }
        }
    }

    private fun driveCopUnit(
        cop: ManagedFancyNpc,
        player: Player,
        moveTarget: Location,
        phase: WantedPhase,
        hasLos: Boolean,
        distSq: Double,
        taserSq: Double,
        pistolSq: Double,
        nowTick: Long,
        currentDay: Long
    ) {
        val stopDistSq = when (phase) {
            WantedPhase.WANTED_DEAD_OR_ALIVE -> 8.5 * 8.5
            WantedPhase.UNDER_ARREST -> 2.6 * 2.6
            else -> 2.2 * 2.2
        }

        val speed = when (phase) {
            WantedPhase.WANTED_DEAD_OR_ALIVE -> 0.28
            WantedPhase.UNDER_ARREST -> 0.25
            else -> 0.20
        }

        if (distSq > stopDistSq) {
            FancyNpcsHook.stepMoveTowards(cop.key, moveTarget, speed)
        } else {
            FancyNpcsHook.faceTowards(cop.key, moveTarget)
        }

        if (!hasLos) return

        val lastShot = copWeaponCooldown[cop.key] ?: 0L
        val disarmed = cop.disarmedUntilDay > currentDay ||
            (cop.role == ManagedNpcRole.LIFE_NPC && NpcLifeManager.isProfileDisarmed(cop.refId, currentDay))

        when (phase) {
            WantedPhase.UNDER_ARREST -> {
                if (distSq <= taserSq && nowTick - lastShot >= DialogConfig.police.taserCooldownTicks) {
                    copWeaponCooldown[cop.key] = nowTick
                    fireTaserBeam(cop, player)
                }
            }
            WantedPhase.WANTED_DEAD_OR_ALIVE -> {
                if (!disarmed && distSq <= pistolSq && nowTick - lastShot >= DialogConfig.police.pistolCooldownTicks) {
                    copWeaponCooldown[cop.key] = nowTick
                    firePistolShot(cop, player)
                } else if (disarmed && distSq <= taserSq && nowTick - lastShot >= DialogConfig.police.taserCooldownTicks) {
                    copWeaponCooldown[cop.key] = nowTick
                    fireTaserBeam(cop, player)
                }
            }
            else -> {}
        }
    }

    private fun fireTaserBeam(cop: ManagedFancyNpc, target: Player) {
        val start = cop.eyeLocation()
        val end = target.location.clone().add(0.0, 1.0, 0.0)
        val delta = end.toVector().subtract(start.toVector())
        val steps = (delta.length() * 3.0).toInt().coerceIn(5, 30)
        val stepVec = delta.multiply(1.0 / steps)
        val p = start.clone()
        for (i in 0..steps) {
            p.world.spawnParticle(Particle.ELECTRIC_SPARK, p, 1, 0.04, 0.04, 0.04, 0.01)
            p.add(stepVec)
        }
        target.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, 35, 3, false, false, true))
        target.damage(1.5)
        runCatching {
            val s = Sound.sound(Key.key("minecraft:entity.guardian.attack"), Sound.Source.MASTER, 0.7f, 1.9f)
            target.playSound(s, Sound.Emitter.self())
        }
    }

    private fun firePistolShot(cop: ManagedFancyNpc, target: Player) {
        val start = cop.eyeLocation()
        val end = target.location.clone().add(0.0, 1.1, 0.0)
        val delta = end.toVector().subtract(start.toVector())
        val steps = (delta.length() * 2.5).toInt().coerceIn(5, 42)
        val stepVec = delta.multiply(1.0 / steps)
        val p = start.clone()
        for (i in 0..steps) {
            p.world.spawnParticle(Particle.SMOKE, p, 1, 0.01, 0.01, 0.01, 0.0)
            p.add(stepVec)
        }
        target.damage(DialogConfig.police.pistolDamage)
        runCatching {
            val s = Sound.sound(Key.key("minecraft:entity.firework_rocket.blast"), Sound.Source.MASTER, 0.85f, 1.65f)
            target.playSound(s, Sound.Emitter.self())
        }
    }

    private fun updateBarTitle(state: WantedState) {
        val secs = ((state.remainingTicks + 19) / 20).coerceAtLeast(0)
        val activeUnits = state.assignedCopKeys.size.coerceAtLeast(1)
        state.bossBar.name(buildTitle(state.phase, secs, activeUnits, state.spottedByCop))
    }

    private fun buildTitle(phase: WantedPhase, secondsLeft: Int, copCount: Int, spotted: Boolean): Component {
        val icon = when (phase) {
            WantedPhase.INVESTIGATING -> "⚠ "
            WantedPhase.UNDER_ARREST -> "⚡ "
            WantedPhase.WANTED_DEAD_OR_ALIVE -> "☠ "
            WantedPhase.NONE -> ""
        }
        val unitsTag = Component.text(" [$copCount Units]", TextColor.color(0x94A3B8)).decoration(TextDecoration.BOLD, false)
        val statusSuffix = if (spotted) {
            Component.text("  [SPOTTED!]", TextColor.color(0xFF6B6B), TextDecoration.BOLD)
        } else {
            Component.text("  (${secondsLeft}s)", TextColor.color(0xCBD5E1)).decoration(TextDecoration.BOLD, false)
        }
        return Component.text("$icon${phase.displayTitle}", phase.titleColor, TextDecoration.BOLD)
            .append(unitsTag)
            .append(statusSuffix)
    }

    private fun playPhaseAlert(player: Player, phase: WantedPhase) {
        val (soundId, pitch) = when (phase) {
            WantedPhase.INVESTIGATING -> "minecraft:block.note_block.bell" to 0.9f
            WantedPhase.UNDER_ARREST -> "minecraft:block.note_block.pling" to 1.45f
            WantedPhase.WANTED_DEAD_OR_ALIVE -> "minecraft:entity.wither.spawn" to 1.25f
            WantedPhase.NONE -> return
        }
        runCatching {
            val s = Sound.sound(Key.key(soundId), Sound.Source.MASTER, 0.65f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }

    @EventHandler
    fun onDeath(event: PlayerDeathEvent) {
        clearWanted(event.entity, silent = true)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val removed = wantedStates.remove(event.player.uniqueId) ?: return
        despawnBackupCops(removed)
    }
}
