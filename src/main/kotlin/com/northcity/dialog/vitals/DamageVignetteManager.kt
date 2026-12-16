package com.northcity.dialog.vitals

import com.northcity.dialog.config.DialogConfig
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.WorldBorder
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityRegainHealthEvent
import org.bukkit.event.entity.FoodLevelChangeEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object DamageVignetteManager : Listener {
    private const val BORDER_SIZE = 10_000.0
    private const val BORDER_HALF = BORDER_SIZE / 2.0

    private val borders = ConcurrentHashMap<UUID, WorldBorder>()
    private val borderCenters = ConcurrentHashMap<UUID, Location>()
    private val hitFlash = ConcurrentHashMap<UUID, Double>()
    private var tickTask: BukkitTask? = null
    private var heartbeatCounter: Int = 0

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        Bukkit.getPluginManager().registerEvents(this, plugin)

        for (player in Bukkit.getOnlinePlayers()) {
            initPlayer(player)
        }

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            heartbeatCounter++
            val cfg = DialogConfig.vitals
            for (player in Bukkit.getOnlinePlayers()) {
                if (cfg.disableHunger && !StaminaManager.isExhausted(player.uniqueId) && player.foodLevel < 20) {
                    player.foodLevel = 20
                    player.saturation = 20f
                }

                val uuid = player.uniqueId
                val flash = hitFlash[uuid] ?: 0.0
                if (flash > 0.0) {
                    val next = (flash - 0.035).coerceAtLeast(0.0)
                    if (next <= 0.001) hitFlash.remove(uuid) else hitFlash[uuid] = next
                }

                if (cfg.damageVignetteEnabled) {
                    updateVignette(player)
                }

                if (cfg.lowHealthHeartbeat && heartbeatCounter % 22 == 0 && !player.isDead) {
                    val maxHp = maxHealthOf(player)
                    val ratio = player.health / maxHp
                    if (ratio in 0.01..0.32) {
                        val sound = Sound.sound(Key.key("minecraft:entity.warden.heartbeat"), Sound.Source.MASTER, 0.45f, 1.05f)
                        player.playSound(sound, Sound.Emitter.self())
                    }
                }
            }
        }, 2L, 2L)
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        for (player in Bukkit.getOnlinePlayers()) {
            player.worldBorder = null
        }
        borders.clear()
        borderCenters.clear()
        hitFlash.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    private fun initPlayer(player: Player) {
        if (DialogConfig.vitals.disableHunger && !StaminaManager.isExhausted(player.uniqueId)) {
            player.foodLevel = 20
            player.saturation = 20f
        }
        if (DialogConfig.vitals.damageVignetteEnabled) {
            updateVignette(player, forceCenter = true)
        }
    }

    private fun maxHealthOf(player: Player): Double =
        (player.getAttribute(Attribute.MAX_HEALTH)?.value ?: 20.0).coerceAtLeast(1.0)

    fun updateVignette(player: Player, forceCenter: Boolean = false) {
        if (!DialogConfig.vitals.damageVignetteEnabled) {
            if (borders.remove(player.uniqueId) != null) {
                borderCenters.remove(player.uniqueId)
                player.worldBorder = null
            }
            return
        }

        val uuid = player.uniqueId
        val border = borders.computeIfAbsent(uuid) {
            Bukkit.createWorldBorder().apply {
                size = BORDER_SIZE
                warningTime = 0
                damageBuffer = 0.0
                damageAmount = 0.0
            }
        }

        val loc = player.location
        val prevCenter = borderCenters[uuid]
        if (forceCenter || prevCenter == null || prevCenter.world != loc.world || prevCenter.distanceSquared(loc) > 150.0 * 150.0) {
            val center = loc.clone()
            border.center = center
            borderCenters[uuid] = center
        }

        val maxHp = maxHealthOf(player)
        val hp = player.health.coerceIn(0.0, maxHp)
        val missingRatio = (1.0 - (hp / maxHp)).coerceIn(0.0, 1.0)

        // Non-linear curve: clear at full HP, light crimson edge at 75% HP, heavy blood red below 35% HP + instant hit flash!
        val baseIntensity = if (missingRatio <= 0.03) 0.0 else (missingRatio * 0.92).coerceAtMost(0.88)
        val flash = hitFlash[uuid] ?: 0.0
        val totalIntensity = (baseIntensity + flash).coerceIn(0.0, 0.94)

        val warningDist = if (totalIntensity <= 0.02) {
            0
        } else {
            (BORDER_HALF / (1.0 - totalIntensity)).toInt().coerceIn(BORDER_HALF.toInt() + 1, 200_000)
        }

        if (border.warningDistance != warningDist) {
            border.warningDistance = warningDist
        }
        if (player.worldBorder !== border) {
            player.worldBorder = border
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onFoodChange(event: FoodLevelChangeEvent) {
        if (!DialogConfig.vitals.disableHunger) return
        val player = event.entity as? Player ?: return
        event.isCancelled = true
        if (StaminaManager.isExhausted(player.uniqueId)) {
            if (player.foodLevel != 6) player.foodLevel = 6
            player.saturation = 0f
        } else {
            player.foodLevel = 20
            player.saturation = 20f
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onDamage(event: EntityDamageEvent) {
        val player = event.entity as? Player ?: return
        if (!DialogConfig.vitals.damageVignetteEnabled) return
        val severity = (event.finalDamage / maxHealthOf(player)).coerceIn(0.15, 0.45)
        hitFlash[player.uniqueId] = ((hitFlash[player.uniqueId] ?: 0.0) + severity).coerceAtMost(0.55)
        updateVignette(player)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onHeal(event: EntityRegainHealthEvent) {
        val player = event.entity as? Player ?: return
        if (!DialogConfig.vitals.damageVignetteEnabled) return
        updateVignette(player)
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) = initPlayer(event.player)

    @EventHandler
    fun onRespawn(event: PlayerRespawnEvent) {
        hitFlash.remove(event.player.uniqueId)
        borderCenters.remove(event.player.uniqueId)
    }

    @EventHandler
    fun onWorldChange(event: PlayerChangedWorldEvent) {
        borderCenters.remove(event.player.uniqueId)
        updateVignette(event.player, forceCenter = true)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val uuid = event.player.uniqueId
        borders.remove(uuid)
        borderCenters.remove(uuid)
        hitFlash.remove(uuid)
    }
}
