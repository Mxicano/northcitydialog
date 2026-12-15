package com.northcity.dialog.session

import com.northcity.dialog.theme.FreezeMode
import io.papermc.paper.event.player.AsyncChatEvent
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerItemHeldEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import org.bukkit.event.player.PlayerToggleSneakEvent
import org.bukkit.plugin.Plugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object DialogManager : Listener {
    private val sessions = ConcurrentHashMap<UUID, DialogSession>()
    private val slownessApplied = ConcurrentHashMap.newKeySet<UUID>()
    private var tickTask: BukkitTask? = null

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        Bukkit.getPluginManager().registerEvents(this, plugin)
        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            for (session in sessions.values.toList()) {
                session.tick()
            }
        }, 1L, 1L)
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        for ((uuid, session) in sessions.toMap()) {
            session.clearHud()
            Bukkit.getPlayer(uuid)?.let { removeSlownessIfApplied(it) }
        }
        sessions.clear()
        slownessApplied.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun start(session: DialogSession) {
        val uuid = session.player.uniqueId
        val previous = sessions.put(uuid, session)
        if (previous != null && previous !== session) {
            removeSlownessIfApplied(session.player)
        }
        applyFreezeEffect(session.player, session.theme.freezeMode)
        session.startDisplay()
    }

    fun end(playerId: UUID, expectedSession: DialogSession? = null, clearVisuals: Boolean = true) {
        val current = sessions[playerId] ?: return
        if (expectedSession != null && current !== expectedSession) return

        if (sessions.remove(playerId, current)) {
            if (clearVisuals) current.clearHud()
            Bukkit.getPlayer(playerId)?.let { removeSlownessIfApplied(it) }
        }
    }

    fun activeCount(): Int = sessions.size

    fun get(playerId: UUID): DialogSession? = sessions[playerId]

    private fun applyFreezeEffect(player: Player, mode: FreezeMode) {
        if (mode == FreezeMode.SLOWNESS) {
            slownessApplied.add(player.uniqueId)
            player.addPotionEffect(
                PotionEffect(PotionEffectType.SLOWNESS, 20 * 600, 10, false, false, false)
            )
        }
    }

    private fun removeSlownessIfApplied(player: Player) {
        if (slownessApplied.remove(player.uniqueId)) {
            player.removePotionEffect(PotionEffectType.SLOWNESS)
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onSwapHand(event: PlayerSwapHandItemsEvent) {
        val session = sessions[event.player.uniqueId] ?: return
        event.isCancelled = true
        session.handleConfirmOrSkip()
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onHotbarChange(event: PlayerItemHeldEvent) {
        val session = sessions[event.player.uniqueId] ?: return
        if (!session.isTypingComplete || session.options.isEmpty()) return

        val prev = event.previousSlot
        val next = event.newSlot
        val diff = next - prev

        when {
            diff == 1 || diff == -8 -> {
                event.isCancelled = true
                session.handleScroll(+1)
            }
            diff == -1 || diff == 8 -> {
                event.isCancelled = true
                session.handleScroll(-1)
            }
            else -> {
                event.isCancelled = true
                session.handleDirectSlot(next)
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onSneak(event: PlayerToggleSneakEvent) {
        val session = sessions[event.player.uniqueId] ?: return
        if (event.isSneaking && session.theme.allowSneakExit) {
            session.cancel()
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onMove(event: PlayerMoveEvent) {
        val session = sessions[event.player.uniqueId] ?: return
        if (session.theme.freezeMode != FreezeMode.POSITION) return
        val from = event.from
        val to = event.to
        if (from.x != to.x || from.z != to.z) {
            event.to = Location(from.world, from.x, to.y, from.z, to.yaw, to.pitch)
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onChat(event: AsyncChatEvent) {
        event.viewers().removeIf { audience ->
            val uuid = (audience as? Player)?.uniqueId
            val session = uuid?.let { sessions[it] }
            session != null && session.theme.hideChat
        }
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val uuid = event.player.uniqueId
        sessions.remove(uuid)
        removeSlownessIfApplied(event.player)
    }
}
