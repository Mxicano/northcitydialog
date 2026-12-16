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
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object StaminaManager : Listener {
    private val staminaMap = ConcurrentHashMap<UUID, Float>()
    private val exhaustedSet = ConcurrentHashMap.newKeySet<UUID>()
    private var tickTask: BukkitTask? = null

    @Volatile
    private var registered = false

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
            if (!cfg.xpBarStaminaEnabled) return@Runnable

            for (player in Bukkit.getOnlinePlayers()) {
                if (player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR) {
                    staminaMap[player.uniqueId] = 1.0f
                    applyBar(player, 1.0f)
                    continue
                }

                val uuid = player.uniqueId
                var st = staminaMap[uuid] ?: 1.0f
                val isExhausted = exhaustedSet.contains(uuid)

                if (player.isSprinting && !isExhausted) {
                    st = (st - cfg.staminaDrainPerTick).coerceAtLeast(0.0f)
                    if (st <= 0.005f) {
                        st = 0.0f
                        exhaustedSet.add(uuid)
                        player.isSprinting = false
                    }
                } else {
                    if (isExhausted && player.isSprinting) {
                        player.isSprinting = false
                    }
                    val vel = player.velocity
                    val moving = (vel.x * vel.x + vel.z * vel.z) > 0.0025
                    val regen = if (moving) cfg.staminaRegenWalkPerTick else cfg.staminaRegenIdlePerTick
                    st = (st + regen).coerceAtMost(1.0f)
                    if (isExhausted && st >= 0.22f) {
                        exhaustedSet.remove(uuid)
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
        staminaMap.clear()
        exhaustedSet.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    private fun applyBar(player: Player, value: Float) {
        if (player.level != 0) player.level = 0
        val clamped = value.coerceIn(0.0f, 0.999f)
        if (kotlin.math.abs(player.exp - clamped) > 0.002f) {
            player.exp = clamped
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
            exhaustedSet.add(uuid)
            player.isSprinting = false
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onExpChange(event: PlayerExpChangeEvent) {
        if (DialogConfig.vitals.xpBarStaminaEnabled) {
            event.amount = 0
        }
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        staminaMap[event.player.uniqueId] = 1.0f
        if (DialogConfig.vitals.xpBarStaminaEnabled) applyBar(event.player, 1.0f)
    }

    @EventHandler
    fun onRespawn(event: PlayerRespawnEvent) {
        staminaMap[event.player.uniqueId] = 1.0f
        exhaustedSet.remove(event.player.uniqueId)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        staminaMap.remove(event.player.uniqueId)
        exhaustedSet.remove(event.player.uniqueId)
    }
}
