package com.northcity.dialog.police

import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.npc.NpcLifeManager
import com.northcity.dialog.npc.WaypointGraph
import com.northcity.dialog.steal.StealManager
import net.kyori.adventure.bossbar.BossBar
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
import org.bukkit.Particle
import org.bukkit.entity.EntityType
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.Villager
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.player.PlayerDeathEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.LeatherArmorMeta
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.scheduler.BukkitTask
import org.bukkit.util.Vector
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
    val assignedCops: MutableSet<UUID> = linkedSetOf(),
    val temporaryBackupCops: MutableSet<UUID> = linkedSetOf()
)

object PoliceWantedManager : Listener {
    private val wantedStates = ConcurrentHashMap<UUID, WantedState>()
    private val copWeaponCooldown = ConcurrentHashMap<UUID, Long>()
    private val rng = Random()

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

    fun isCop(entity: LivingEntity): Boolean {
        val role = entity.persistentDataContainer.get(roleKey, PersistentDataType.STRING)
        if (role.equals("cop", ignoreCase = true)) return true
        val customName = entity.customName()
        if (customName != null) {
            val plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(customName)
            if (plain.contains("Officer", ignoreCase = true) || plain.contains("Police", ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    fun isCopBusy(copUuid: UUID): Boolean =
        wantedStates.values.any { copUuid in it.assignedCops }

    fun onCopKilled(copUuid: UUID) {
        for (state in wantedStates.values) {
            state.assignedCops.remove(copUuid)
            state.temporaryBackupCops.remove(copUuid)
        }
        copWeaponCooldown.remove(copUuid)
    }

    fun getPhase(uuid: UUID): WantedPhase = wantedStates[uuid]?.phase ?: WantedPhase.NONE

    fun isSpottedByCop(uuid: UUID): Boolean = wantedStates[uuid]?.spottedByCop == true

    private fun targetCountForPhase(phase: WantedPhase): Int {
        val cfg = DialogConfig.police
        return when (phase) {
            WantedPhase.NONE -> 0
            WantedPhase.INVESTIGATING -> {
                val min = cfg.investigatingMinCops
                val max = cfg.investigatingMaxCops.coerceAtLeast(min)
                if (min == max) min else min + rng.nextInt(max - min + 1)
            }
            WantedPhase.UNDER_ARREST -> cfg.underArrestCops
            WantedPhase.WANTED_DEAD_OR_ALIVE -> cfg.deadOrAliveCops
        }
    }

    fun setPhase(player: Player, newPhase: WantedPhase, announce: Boolean = true) {
        if (!DialogConfig.police.enabled && newPhase != WantedPhase.NONE) return
        if (newPhase == WantedPhase.NONE) {
            clearWanted(player, silent = !announce)
            return
        }

        val uuid = player.uniqueId
        val dur = newPhase.durationTicks().coerceAtLeast(20)
        val desiredCops = targetCountForPhase(newPhase)
        val existing = wantedStates[uuid]

        if (existing != null) {
            val escalated = newPhase.ordinal > existing.phase.ordinal
            existing.phase = newPhase
            existing.maxTicks = dur
            existing.remainingTicks = dur
            existing.targetCopCount = desiredCops
            existing.lastKnownLoc = player.location.clone()
            existing.bossBar.color(newPhase.barColor)
            existing.bossBar.progress(1.0f)
            ensurePhaseUnitsDispatched(player, existing)
            updateBarTitle(existing)
            if (announce && escalated) {
                playPhaseAlert(player, newPhase)
            }
            return
        }

        val bar = BossBar.bossBar(
            buildTitle(newPhase, dur / 20, desiredCops, false),
            1.0f,
            newPhase.barColor,
            BossBar.Overlay.PROGRESS
        )
        val state = WantedState(
            phase = newPhase,
            remainingTicks = dur,
            maxTicks = dur,
            bossBar = bar,
            targetCopCount = desiredCops,
            lastKnownLoc = player.location.clone()
        )
        wantedStates[uuid] = state
        player.showBossBar(bar)
        ensurePhaseUnitsDispatched(player, state)
        updateBarTitle(state)
        if (announce) {
            playPhaseAlert(player, newPhase)
        }
    }

    fun triggerInvestigating(player: Player) {
        val current = getPhase(player.uniqueId)
        if (current == WantedPhase.NONE || current == WantedPhase.INVESTIGATING) {
            setPhase(player, WantedPhase.INVESTIGATING, announce = true)
        } else {
            setPhase(player, current, announce = false)
        }
    }

    fun clearWanted(player: Player, silent: Boolean = false) {
        val removed = wantedStates.remove(player.uniqueId) ?: return
        player.hideBossBar(removed.bossBar)
        despawnBackupCops(removed)
        if (!silent) {
            player.sendMessage(
                Component.text("[Police] ", TextColor.color(0x5BFF82), TextDecoration.BOLD)
                    .append(Component.text("You evaded the police. You are no longer wanted.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
            )
            runCatching {
                val s = Sound.sound(Key.key("minecraft:entity.experience_orb.pickup"), Sound.Source.MASTER, 0.5f, 1.4f)
                player.playSound(s, Sound.Emitter.self())
            }
        }
    }

    private fun despawnBackupCops(state: WantedState) {
        for (uid in state.temporaryBackupCops.toList()) {
            Bukkit.getEntity(uid)?.remove()
            copWeaponCooldown.remove(uid)
        }
        state.temporaryBackupCops.clear()
        state.assignedCops.clear()
    }

    /**
     * Ensures the exact required number of Police Officers for the current phase:
     * - INVESTIGATING: 1-2 officers
     * - UNDER ARREST: 5 officers
     * - WANTED DEAD OR ALIVE: 10 officers
     * Prioritizes living scheduled North City Police NPCs first, then dispatches backup patrols if needed.
     */
    private fun ensurePhaseUnitsDispatched(player: Player, state: WantedState) {
        // Prune dead or invalid cops from assigned list
        state.assignedCops.removeIf { uid ->
            val e = Bukkit.getEntity(uid) as? LivingEntity
            e == null || e.isDead || !e.isValid || e.world != player.world
        }
        state.temporaryBackupCops.removeIf { uid -> uid !in state.assignedCops }

        // If downgraded to fewer units, trim excess temporary backup cops cleanly
        while (state.assignedCops.size > state.targetCopCount && state.temporaryBackupCops.isNotEmpty()) {
            val extra = state.temporaryBackupCops.last()
            state.temporaryBackupCops.remove(extra)
            state.assignedCops.remove(extra)
            Bukkit.getEntity(extra)?.remove()
        }

        if (state.assignedCops.size >= state.targetCopCount) return

        // 1. Pull nearby living Police NPCs already in the city first
        val nearbyWorldCops = player.world.livingEntities
            .filter { !it.isDead && isCop(it) && it.uniqueId !in state.assignedCops }
            .filter { it.location.distanceSquared(player.location) <= 64.0 * 64.0 }
            .sortedBy { it.location.distanceSquared(player.location) }

        for (cop in nearbyWorldCops) {
            if (state.assignedCops.size >= state.targetCopCount) break
            state.assignedCops.add(cop.uniqueId)
        }

        // 2. Dispatch backup patrol officers to hit exact phase quota (1-2 / 5 / 10)
        // Never dispatch street backup inside private instanced interiors
        if (player.world.name.equals(DialogConfig.properties.worldName, ignoreCase = true)) return
        if (!DialogConfig.police.autoDispatchBackup) return
        val needed = state.targetCopCount - state.assignedCops.size
        if (needed <= 0) return

        val candidateNodes = WaypointGraph.nearestNodes(player.location, minDist = 14.0, maxDist = 36.0, limit = needed)
        for (i in 0 until needed) {
            val spawnLoc = candidateNodes.getOrNull(i)?.toLocation() ?: findSafePerimeterLocation(player.location, i, needed)
            val officerName = BACKUP_COP_NAMES[(i + rng.nextInt(BACKUP_COP_NAMES.size)) % BACKUP_COP_NAMES.size]
            val backup = spawnCopEntity(spawnLoc, officerName, isTemporaryBackup = true)
            state.assignedCops.add(backup.uniqueId)
            state.temporaryBackupCops.add(backup.uniqueId)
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

    fun spawnTestCop(location: Location, name: String = "Officer Marcus"): LivingEntity =
        spawnCopEntity(location, name, isTemporaryBackup = false)

    private fun spawnCopEntity(location: Location, name: String, isTemporaryBackup: Boolean): LivingEntity {
        val cop = location.world.spawnEntity(location, EntityType.VILLAGER) as Villager
        cop.profession = Villager.Profession.NITWIT
        cop.customName(Component.text("★ $name", TextColor.color(0x56B4FF), TextDecoration.BOLD))
        cop.isCustomNameVisible = true
        cop.isPersistent = !isTemporaryBackup
        cop.removeWhenFarAway = isTemporaryBackup
        cop.persistentDataContainer.set(roleKey, PersistentDataType.STRING, "cop")
        cop.persistentDataContainer.set(StealManager.stealableKey, PersistentDataType.BYTE, 1.toByte())
        if (isTemporaryBackup) {
            cop.persistentDataContainer.set(tempBackupKey, PersistentDataType.BYTE, 1.toByte())
        }

        cop.equipment?.let { eq ->
            eq.helmet = dyedArmor(Material.LEATHER_HELMET, Color.fromRGB(22, 36, 72))
            eq.chestplate = dyedArmor(Material.LEATHER_CHESTPLATE, Color.fromRGB(24, 42, 86))
            eq.leggings = dyedArmor(Material.LEATHER_LEGGINGS, Color.fromRGB(18, 24, 42))
            eq.boots = dyedArmor(Material.LEATHER_BOOTS, Color.fromRGB(12, 14, 18))
            val taser = ItemStack(Material.LIGHTNING_ROD).apply {
                editMeta { meta -> meta.displayName(Component.text("Police Taser", TextColor.color(0x56B4FF))) }
            }
            eq.setItemInMainHand(taser)
        }
        return cop
    }

    private fun dyedArmor(mat: Material, color: Color): ItemStack = ItemStack(mat).apply {
        val meta = itemMeta as? LeatherArmorMeta ?: return@apply
        meta.setColor(color)
        itemMeta = meta
    }

    private fun tickWantedPlayers() {
        val cfg = DialogConfig.police
        val sightSq = cfg.copSightRange * cfg.copSightRange
        val taserSq = cfg.taserRange * cfg.taserRange
        val pistolSq = cfg.pistolRange * cfg.pistolRange
        val nowTick = Bukkit.getCurrentTick().toLong()

        val iter = wantedStates.entries.iterator()
        while (iter.hasNext()) {
            val (uuid, state) = iter.next()
            val player = Bukkit.getPlayer(uuid)
            if (player == null || !player.isOnline) {
                despawnBackupCops(state)
                iter.remove()
                continue
            }

            // Re-check phase quota occasionally (if a cop died mid-chase, don't instantly respawn them, keep remaining assigned!)
            val activeCops = state.assignedCops.mapNotNull { Bukkit.getEntity(it) as? LivingEntity }
                .filter { !it.isDead && it.isValid && it.world == player.world }

            var spotted = false

            // Also detect if ANY nearby world cop spots the player
            for (ent in player.getNearbyEntities(cfg.copSightRange, 10.0, cfg.copSightRange)) {
                val cop = ent as? LivingEntity ?: continue
                if (cop.isDead || !isCop(cop)) continue
                if (cop.location.distanceSquared(player.location) <= sightSq && cop.hasLineOfSight(player)) {
                    spotted = true
                    state.lastKnownLoc = player.location.clone()
                    if (state.phase == WantedPhase.INVESTIGATING) {
                        // Escalate immediately from INVESTIGATING (1-2 cops) -> UNDER ARREST (5 cops)!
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

            // Drive all assigned officers according to the current phase
            for (cop in activeCops) {
                val distSq = cop.location.distanceSquared(player.location)
                val hasLos = distSq <= sightSq && cop.hasLineOfSight(player)
                val moveTarget = if (hasLos) player.location else state.lastKnownLoc
                driveCopUnit(cop, player, moveTarget, state.phase, hasLos, distSq, taserSq, pistolSq, nowTick)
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
        cop: LivingEntity,
        player: Player,
        moveTarget: Location,
        phase: WantedPhase,
        hasLos: Boolean,
        distSq: Double,
        taserSq: Double,
        pistolSq: Double,
        nowTick: Long
    ) {
        val dir = moveTarget.toVector().subtract(cop.location.toVector())
        val horiz = dir.clone().setY(0.0)
        val stopDistSq = when (phase) {
            WantedPhase.WANTED_DEAD_OR_ALIVE -> 9.0 * 9.0 // Hold firing line distance for pistols
            WantedPhase.UNDER_ARREST -> 2.8 * 2.8
            else -> 2.2 * 2.2
        }

        if (horiz.lengthSquared() > 0.04) {
            val speed = when (phase) {
                WantedPhase.WANTED_DEAD_OR_ALIVE -> 0.34
                WantedPhase.UNDER_ARREST -> 0.30
                else -> 0.24
            }
            val rotLoc = cop.location.clone().setDirection(dir)
            cop.setRotation(rotLoc.yaw, rotLoc.pitch)
            if (distSq > stopDistSq) {
                val step = horiz.normalize().multiply(speed)
                val curVel = cop.velocity
                cop.velocity = Vector(step.x, curVel.y, step.z)
            }
        }

        if (!hasLos) return

        val lastShot = copWeaponCooldown[cop.uniqueId] ?: 0L
        val disarmed = NpcLifeManager.isCopDisarmed(cop)

        when (phase) {
            WantedPhase.UNDER_ARREST -> {
                if (distSq <= taserSq && nowTick - lastShot >= DialogConfig.police.taserCooldownTicks) {
                    copWeaponCooldown[cop.uniqueId] = nowTick
                    fireTaserBeam(cop, player)
                }
            }
            WantedPhase.WANTED_DEAD_OR_ALIVE -> {
                if (!disarmed && distSq <= pistolSq && nowTick - lastShot >= DialogConfig.police.pistolCooldownTicks) {
                    // Armed cop fires pistol!
                    copWeaponCooldown[cop.uniqueId] = nowTick
                    firePistolShot(cop, player)
                } else if (disarmed && distSq <= taserSq && nowTick - lastShot >= DialogConfig.police.taserCooldownTicks) {
                    // Killed cop within 6 in-game days has NO pistol -> falls back to Taser only!
                    copWeaponCooldown[cop.uniqueId] = nowTick
                    fireTaserBeam(cop, player)
                }
            }
            else -> {}
        }
    }

    private fun fireTaserBeam(cop: LivingEntity, target: Player) {
        val start = cop.eyeLocation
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
        target.damage(1.5, cop)
        runCatching {
            val s = Sound.sound(Key.key("minecraft:entity.guardian.attack"), Sound.Source.MASTER, 0.7f, 1.9f)
            target.playSound(s, Sound.Emitter.self())
        }
    }

    private fun firePistolShot(cop: LivingEntity, target: Player) {
        val start = cop.eyeLocation
        val end = target.location.clone().add(0.0, 1.1, 0.0)
        val delta = end.toVector().subtract(start.toVector())
        val steps = (delta.length() * 2.5).toInt().coerceIn(5, 42)
        val stepVec = delta.multiply(1.0 / steps)
        val p = start.clone()
        for (i in 0..steps) {
            p.world.spawnParticle(Particle.SMOKE, p, 1, 0.01, 0.01, 0.01, 0.0)
            p.add(stepVec)
        }
        cop.swingMainHand()
        target.damage(DialogConfig.police.pistolDamage, cop)
        runCatching {
            val s = Sound.sound(Key.key("minecraft:entity.firework_rocket.blast"), Sound.Source.MASTER, 0.85f, 1.65f)
            target.playSound(s, Sound.Emitter.self())
        }
    }

    private fun updateBarTitle(state: WantedState) {
        val secs = ((state.remainingTicks + 19) / 20).coerceAtLeast(0)
        val activeUnits = state.assignedCops.size.coerceAtLeast(1)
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

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onCopAssaulted(event: EntityDamageByEntityEvent) {
        val attacker = event.damager as? Player ?: return
        val victim = event.entity as? LivingEntity ?: return
        if (!DialogConfig.police.enabled) return
        if (isCop(victim)) {
            setPhase(attacker, WantedPhase.WANTED_DEAD_OR_ALIVE, announce = true)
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
