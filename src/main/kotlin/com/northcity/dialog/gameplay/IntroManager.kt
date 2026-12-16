package com.northcity.dialog.gameplay

import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.phone.AerialMapManager
import com.northcity.dialog.phone.PhoneManager
import com.northcity.dialog.police.PoliceWantedManager
import com.northcity.dialog.progression.RankManager
import com.northcity.dialog.session.DialogManager
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityPickupItemEvent
import org.bukkit.event.entity.EntityTargetLivingEntityEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.Plugin
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object IntroManager : Listener {
    private val ACCENT = TextColor.color(0xFCC860)
    private val GREEN = TextColor.color(0x5BFF82)

    private val activeIntroPlayers = ConcurrentHashMap.newKeySet<UUID>()
    private lateinit var plugin: Plugin

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        Bukkit.getPluginManager().registerEvents(this, plugin)
    }

    fun shutdown() {
        activeIntroPlayers.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun isInIntro(uuid: UUID): Boolean =
        activeIntroPlayers.contains(uuid) || (RankManager.isIntroInProgress(uuid) && !RankManager.isIntroCompleted(uuid))

    /**
     * Call at the very beginning of Typewriter's `first_join_intro` cinematic:
     * `/ncdialog intro start %player_name%`
     */
    fun beginIntro(player: Player) {
        val uuid = player.uniqueId
        activeIntroPlayers.add(uuid)
        RankManager.setIntroCompleted(uuid, false)
        RankManager.setIntroInProgress(uuid, true)

        if (AerialMapManager.isInAerialMap(uuid)) AerialMapManager.exitAerialMap(player, confirmWaypoint = false)
        SkateboardManager.dismount(player, silent = true)
        PoliceWantedManager.clearWanted(player, silent = true)
        player.closeInventory()
        player.isInvulnerable = true
    }

    /**
     * Call at the very end of Typewriter's `first_join_intro` cinematic:
     * `/ncdialog intro done %player_name%`
     */
    fun completeIntro(player: Player) {
        val uuid = player.uniqueId
        activeIntroPlayers.remove(uuid)
        RankManager.setIntroCompleted(uuid, true)
        player.isInvulnerable = false
        if (DialogConfig.phone.enabled && DialogConfig.phone.giveOnJoin) {
            PhoneManager.givePhone(player)
        }
        DialogManager.refreshPlayerNow(player)
        player.sendMessage(
            Component.text("[North City] ", GREEN, TextDecoration.BOLD)
                .append(Component.text("Welcome to North City! Press [Right-Click] on your Slot 9 Smartphone or type /phone to begin.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
        )
    }

    fun dispatchIntroCommands(player: Player) {
        for (rawCmd in DialogConfig.economy.onResetCommands) {
            val cmd = rawCmd.trim().removePrefix("/")
                .replace("%player_name%", player.name)
                .replace("%player_uuid%", player.uniqueId.toString())
            if (cmd.isNotEmpty()) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd)
            }
        }
    }

    // ==========================================================
    // Disconnect / Rejoin Auto-Replay Protection!
    // ==========================================================
    @EventHandler(priority = EventPriority.MONITOR)
    fun onJoin(event: PlayerJoinEvent) {
        val player = event.player
        val uuid = player.uniqueId
        val completed = RankManager.isIntroCompleted(uuid)
        val wasMidIntro = RankManager.isIntroInProgress(uuid)

        if (completed) {
            activeIntroPlayers.remove(uuid)
            if (player.isInvulnerable && !AerialMapManager.isInAerialMap(uuid)) {
                player.isInvulnerable = false
            }
            return
        }

        // Trigger replay if the player disconnected mid-intro OR is a brand-new player with auto-trigger enabled!
        if (wasMidIntro || DialogConfig.economy.autoTriggerIntroOnJoin) {
            activeIntroPlayers.add(uuid)
            RankManager.setIntroInProgress(uuid, true)
            player.isInvulnerable = true

            val mainWorld = Bukkit.getWorlds().firstOrNull {
                !it.name.equals(DialogConfig.properties.worldName, ignoreCase = true)
            } ?: Bukkit.getWorlds().first()
            player.teleport(mainWorld.spawnLocation)

            if (wasMidIntro) {
                player.sendMessage(
                    Component.text("[North City] ", ACCENT, TextDecoration.BOLD)
                        .append(Component.text("You disconnected during the intro — restarting your North City orientation!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
            }

            val delay = DialogConfig.economy.introRejoinDelayTicks.coerceAtLeast(10L)
            Bukkit.getScheduler().runTaskLater(plugin, Runnable {
                if (!player.isOnline) return@Runnable
                if (RankManager.isIntroCompleted(uuid)) return@Runnable
                dispatchIntroCommands(player)
            }, delay)
        }
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val uuid = event.player.uniqueId
        // If they quit BEFORE introCompleted=true, keep `introInProgress = true` in DB so next join replays it!
        if (activeIntroPlayers.remove(uuid) && !RankManager.isIntroCompleted(uuid)) {
            RankManager.setIntroInProgress(uuid, true)
        }
    }

    // ==========================================================
    // Full Gameplay Shield While Inside Intro Cutscene
    // ==========================================================
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onDamage(event: EntityDamageEvent) {
        val p = event.entity as? Player ?: return
        if (isInIntro(p.uniqueId)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onMobTarget(event: EntityTargetLivingEntityEvent) {
        val p = event.target as? Player ?: return
        if (isInIntro(p.uniqueId)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onDrop(event: PlayerDropItemEvent) {
        if (isInIntro(event.player.uniqueId)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onPickup(event: EntityPickupItemEvent) {
        val p = event.entity as? Player ?: return
        if (isInIntro(p.uniqueId)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onInteract(event: PlayerInteractEvent) {
        if (isInIntro(event.player.uniqueId)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onInteractEntity(event: PlayerInteractEntityEvent) {
        if (isInIntro(event.player.uniqueId)) event.isCancelled = true
    }
}
