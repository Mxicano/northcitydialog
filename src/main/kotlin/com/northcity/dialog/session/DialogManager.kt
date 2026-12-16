package com.northcity.dialog.session

import com.northcity.dialog.compat.PlatformHooks
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.render.MoneyHudRenderer
import com.northcity.dialog.theme.FreezeMode
import io.papermc.paper.event.player.AsyncChatEvent
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerItemHeldEvent
import org.bukkit.event.player.PlayerJoinEvent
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
    private var moneyTickCounter: Int = 0

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        Bukkit.getPluginManager().registerEvents(this, plugin)

        // Seed initial balances for any already-online players (e.g., on /reload)
        for (player in Bukkit.getOnlinePlayers()) {
            MoneyEffectManager.seedPlayer(player)
        }

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            // 1. Tick active dialogue sessions
            for (session in sessions.values.toList()) {
                session.tick()
            }

            // 2. Poll Vault/PAPI balances & advance smooth rising/fading money effects
            val dirtyMoneyPlayers = MoneyEffectManager.tickAndPoll()
            for (uuid in dirtyMoneyPlayers) {
                val player = Bukkit.getPlayer(uuid) ?: continue
                if (com.northcity.dialog.steal.StealManager.isStealing(uuid)) continue
                val activeSession = sessions[uuid]
                if (activeSession != null) {
                    activeSession.forceRefresh()
                } else if (!isBedrockSkipped(player)) {
                    player.sendActionBar(MoneyHudRenderer.composeFor(player))
                }
            }

            // 3. Periodic 18-tick idle keep-alive so the Money HUD stays rock-solid with zero fade
            moneyTickCounter++
            if (moneyTickCounter >= 18) {
                moneyTickCounter = 0
                refreshIdleMoneyHuds(skipUuids = dirtyMoneyPlayers)
            }
        }, 1L, 1L)
    }

    fun refreshIdleMoneyHuds(skipUuids: Set<UUID> = emptySet()) {
        val cfg = DialogConfig.moneyHud
        if (!cfg.enabled) return
        for (player in Bukkit.getOnlinePlayers()) {
            if (player.uniqueId in skipUuids) continue
            if (sessions.containsKey(player.uniqueId) || com.northcity.dialog.steal.StealManager.isStealing(player.uniqueId)) continue
            if (isBedrockSkipped(player)) continue
            player.sendActionBar(MoneyHudRenderer.composeFor(player))
        }
    }

    fun refreshPlayerNow(player: Player) {
        val activeSession = sessions[player.uniqueId]
        if (activeSession != null) {
            activeSession.forceRefresh()
        } else if (DialogConfig.moneyHud.enabled && !isBedrockSkipped(player)) {
            player.sendActionBar(MoneyHudRenderer.composeFor(player))
        }
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        MoneyEffectManager.clearAll()
        for ((uuid, session) in sessions.toMap()) {
            session.clearHud()
            Bukkit.getPlayer(uuid)?.let { removeSlownessIfApplied(it) }
        }
        for (player in Bukkit.getOnlinePlayers()) {
            player.sendActionBar(Component.empty())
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

    private fun isBedrockSkipped(player: Player): Boolean =
        DialogConfig.baseTheme.bedrockFallback && PlatformHooks.isBedrockPlayer(player)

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

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        val player = event.player
        MoneyEffectManager.seedPlayer(player)
        if (!DialogConfig.moneyHud.enabled || isBedrockSkipped(player)) return
        player.sendActionBar(MoneyHudRenderer.composeFor(player))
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
        MoneyEffectManager.removePlayer(uuid)
        removeSlownessIfApplied(event.player)
    }
}
