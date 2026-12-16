package com.northcity.dialog.vitals

import com.destroystokyo.paper.event.player.PlayerJumpEvent
import com.northcity.dialog.config.DialogConfig
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerExpChangeEvent
import org.bukkit.event.player.PlayerGameModeChangeEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.event.player.PlayerToggleSprintEvent
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

object StaminaManager : Listener {
    private const val EXHAUSTED_FOOD_LEVEL = 6
    private const val RECOVERY_THRESHOLD = 0.25f

    private val staminaMap = ConcurrentHashMap<UUID, Float>()
    private val exhaustedSet = ConcurrentHashMap.newKeySet<UUID>()
    private val lastCoords = ConcurrentHashMap<UUID, Triple<String, Double, Double>>()
    private var tickTask: BukkitTask? = null

    @Volatile
    private var registered = false

    fun isExhausted(uuid: UUID): Boolean = exhaustedSet.contains(uuid)

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        Bukkit.getPluginManager().registerEvents(this, plugin)

        for (p in Bukkit.getOnlinePlayers()) {
            staminaMap[p.uniqueId] = 1.0f
            applyBar(p, 1.0f)
        }

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            val cfg = DialogConfig.vitals
            if (!cfg.xpBarStaminaEnabled) {
                if (exhaustedSet.isNotEmpty()) {
                    for (uuid in exhaustedSet.toList()) {
                        Bukkit.getPlayer(uuid)?.let { exitExhaustion(it) } ?: exhaustedSet.remove(uuid)
                    }
                }
                return@Runnable
            }

            for (player in Bukkit.getOnlinePlayers()) {
                val uuid = player.uniqueId
                if (player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR) {
                    exitExhaustion(player)
                    staminaMap[uuid] = 1.0f
                    lastCoords.remove(uuid)
                    applyBar(player, 1.0f)
                    continue
                }

                // Measure real horizontal displacement since last tick (more reliable than player.velocity on Paper)
                val loc = player.location
                val prev = lastCoords.put(uuid, Triple(loc.world.name, loc.x, loc.z))
                val moving = prev != null && prev.first == loc.world.name && run {
                    val dx = loc.x - prev.second
                    val dz = loc.z - prev.third
                    (dx * dx + dz * dz) > 0.0004
                }

                var st = staminaMap[uuid] ?: 1.0f
                val isExhausted = exhaustedSet.contains(uuid)

                if (player.isSprinting && !isExhausted && !com.northcity.dialog.gameplay.SkateboardManager.isRiding(uuid)) {
                    st = (st - cfg.staminaDrainPerTick).coerceAtLeast(0.0f)
                    if (st <= 0.005f) {
                        st = 0.0f
                        enterExhaustion(player)
                    }
                } else {
                    if (isExhausted) {
                        // Keep foodLevel locked at 6 so the Minecraft client natively blocks sprinting even while Ctrl is held
                        if (player.foodLevel != EXHAUSTED_FOOD_LEVEL) {
                            player.foodLevel = EXHAUSTED_FOOD_LEVEL
                        }
                        if (player.saturation != 0f) {
                            player.saturation = 0f
                        }
                        if (player.isSprinting) {
                            player.isSprinting = false
                        }
                    }

                    val regen = if (moving) cfg.staminaRegenWalkPerTick else cfg.staminaRegenIdlePerTick
                    st = (st + regen).coerceAtMost(1.0f)
                    if (isExhausted && st >= RECOVERY_THRESHOLD) {
                        exitExhaustion(player)
                    }
                }

                staminaMap[uuid] = st
                applyBar(player, st)
            }
        }, 1L, 1L)
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        for (uuid in exhaustedSet.toList()) {
            Bukkit.getPlayer(uuid)?.let { p ->
                if (DialogConfig.vitals.disableHunger) {
                    p.foodLevel = 20
                    p.saturation = 20f
                }
            }
        }
        staminaMap.clear()
        exhaustedSet.clear()
        lastCoords.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    private fun enterExhaustion(player: Player) {
        exhaustedSet.add(player.uniqueId)
        player.isSprinting = false
        if (player.foodLevel != EXHAUSTED_FOOD_LEVEL) {
            player.foodLevel = EXHAUSTED_FOOD_LEVEL
        }
        player.saturation = 0f
    }

    private fun exitExhaustion(player: Player) {
        if (exhaustedSet.remove(player.uniqueId) && DialogConfig.vitals.disableHunger) {
            player.foodLevel = 20
            player.saturation = 20f
        }
    }

    private fun applyBar(player: Player, value: Float) {
        if (player.level != 0) player.level = 0
        val clamped = value.coerceIn(0.0f, 0.999f)
        if (abs(player.exp - clamped) > 0.002f) {
            player.exp = clamped
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onToggleSprint(event: PlayerToggleSprintEvent) {
        if (!DialogConfig.vitals.xpBarStaminaEnabled) return
        val player = event.player
        if (event.isSprinting && isExhausted(player.uniqueId)) {
            event.isCancelled = true
            player.isSprinting = false
            if (player.foodLevel != EXHAUSTED_FOOD_LEVEL) {
                player.foodLevel = EXHAUSTED_FOOD_LEVEL
            }
            player.saturation = 0f
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onJump(event: PlayerJumpEvent) {
        val cfg = DialogConfig.vitals
        if (!cfg.xpBarStaminaEnabled) return
        val player = event.player
        if (player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR) return
        val uuid = player.uniqueId
        val next = ((staminaMap[uuid] ?: 1.0f) - cfg.staminaJumpCost).coerceAtLeast(0.0f)
        staminaMap[uuid] = next
        if (next <= 0.01f) {
            enterExhaustion(player)
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onExpChange(event: PlayerExpChangeEvent) {
        if (DialogConfig.vitals.xpBarStaminaEnabled) {
            event.amount = 0
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onGameModeChange(event: PlayerGameModeChangeEvent) {
        if (event.newGameMode == GameMode.CREATIVE || event.newGameMode == GameMode.SPECTATOR) {
            exitExhaustion(event.player)
        }
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        val player = event.player
        staminaMap[player.uniqueId] = 1.0f
        exhaustedSet.remove(player.uniqueId)
        lastCoords.remove(player.uniqueId)
        if (DialogConfig.vitals.xpBarStaminaEnabled) applyBar(player, 1.0f)
    }

    @EventHandler
    fun onRespawn(event: PlayerRespawnEvent) {
        val player = event.player
        staminaMap[player.uniqueId] = 1.0f
        lastCoords.remove(player.uniqueId)
        exitExhaustion(player)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val player = event.player
        val uuid = player.uniqueId
        staminaMap.remove(uuid)
        lastCoords.remove(uuid)
        exitExhaustion(player)
    }
}
