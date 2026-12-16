package com.northcity.dialog.gameplay

import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.phone.AerialMapManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.steal.StealManager
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Particle
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerItemHeldEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerToggleSneakEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class SkateboardTier(
    val catalogId: String,
    val displayName: String,
    val walkSpeed: Float,
    val color: TextColor
) {
    CHEAP("cheap_skateboard", "Cheap Skateboard", 0.26f, TextColor.color(0xCBD5E1)),
    STANDARD("skateboard", "Skateboard", 0.30f, TextColor.color(0x58C4F6)),
    LIGHTWEIGHT("lightweight_skateboard", "Lightweight Skateboard", 0.34f, TextColor.color(0x5BFF82)),
    CRUISER("cruiser", "Cruiser", 0.35f, TextColor.color(0xC87DFF)),
    GOLDEN("golden_skateboard", "Golden Skateboard", 0.40f, TextColor.color(0xFACC15));

    companion object {
        fun fromItem(stack: ItemStack?): SkateboardTier? {
            if (stack == null || stack.type.isAir) return null
            val cid = stack.itemMeta?.persistentDataContainer
                ?.get(Schedule1Catalog.catalogIdKey, PersistentDataType.STRING)
                ?.lowercase() ?: return null
            return entries.firstOrNull { it.catalogId == cid }
        }
    }
}

private data class ActiveRide(
    val tier: SkateboardTier,
    val prevWalkSpeed: Float,
    val heldSlot: Int,
    var lastX: Double,
    var lastZ: Double
)

object SkateboardManager : Listener {
    private val rides = ConcurrentHashMap<UUID, ActiveRide>()
    private var tickTask: BukkitTask? = null
    private var tickCounter: Int = 0

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        Bukkit.getPluginManager().registerEvents(this, plugin)

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickCounter++
            tickRiders()
        }, 4L, 4L)
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        for (uuid in rides.keys.toList()) {
            Bukkit.getPlayer(uuid)?.let { dismount(it, silent = true) }
        }
        rides.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun isRiding(uuid: UUID): Boolean = rides.containsKey(uuid)

    fun mount(player: Player, tier: SkateboardTier) {
        val uuid = player.uniqueId
        if (rides.containsKey(uuid)) {
            dismount(player, silent = false)
            return
        }
        if (AerialMapManager.isInAerialMap(uuid) || DialogManager.get(uuid) != null || StealManager.isStealing(uuid)) return

        val loc = player.location
        rides[uuid] = ActiveRide(tier, player.walkSpeed, player.inventory.heldItemSlot, loc.x, loc.z)
        player.walkSpeed = tier.walkSpeed

        runCatching {
            val s = Sound.sound(Key.key("minecraft:block.wood.place"), Sound.Source.MASTER, 0.7f, 1.3f)
            player.playSound(s, Sound.Emitter.self())
        }
        player.sendMessage(
            Component.text("[Skateboard] ", tier.color, TextDecoration.BOLD)
                .append(Component.text("Riding ${tier.displayName}! Right-click, Sneak, or switch slot to hop off.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
        )
    }

    fun dismount(player: Player, silent: Boolean = false) {
        val ride = rides.remove(player.uniqueId) ?: return
        player.walkSpeed = ride.prevWalkSpeed.coerceIn(0.15f, 0.25f)
        if (!silent) {
            runCatching {
                val s = Sound.sound(Key.key("minecraft:block.wood.step"), Sound.Source.MASTER, 0.6f, 0.9f)
                player.playSound(s, Sound.Emitter.self())
            }
            player.sendMessage(Component.text("[Skateboard] Hopped off ${ride.tier.displayName}.", NamedTextColor.GRAY))
        }
    }

    private fun tickRiders() {
        val dust = Particle.DustOptions(Color.fromRGB(0xCBD5E1), 0.75f)
        for ((uuid, ride) in rides.toMap()) {
            val player = Bukkit.getPlayer(uuid)
            if (player == null || !player.isOnline || player.isDead || player.isInWater) {
                if (player != null) dismount(player, silent = true) else rides.remove(uuid)
                continue
            }
            // Verify player is still holding the skateboard
            val heldTier = SkateboardTier.fromItem(player.inventory.itemInMainHand)
            if (heldTier != ride.tier) {
                dismount(player, silent = true)
                continue
            }
            if (kotlin.math.abs(player.walkSpeed - ride.tier.walkSpeed) > 0.01f) {
                player.walkSpeed = ride.tier.walkSpeed
            }

            val loc = player.location
            val dx = loc.x - ride.lastX
            val dz = loc.z - ride.lastZ
            ride.lastX = loc.x
            ride.lastZ = loc.z
            val moving = (dx * dx + dz * dz) > 0.02

            if (moving) {
                player.world.spawnParticle(Particle.DUST, loc.x, loc.y + 0.08, loc.z, 2, 0.15, 0.02, 0.15, 0.0, dust)
                if (tickCounter % 3 == 0) {
                    runCatching {
                        val s = Sound.sound(Key.key("luxtw:skateboard.roll"), Sound.Source.PLAYERS, 0.45f, 1.0f)
                        player.playSound(s, Sound.Emitter.self())
                    }
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.NORMAL)
    fun onRightClickSkateboard(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        if (event.action != Action.RIGHT_CLICK_AIR && event.action != Action.RIGHT_CLICK_BLOCK) return
        val player = event.player
        val tier = SkateboardTier.fromItem(player.inventory.itemInMainHand) ?: return
        event.isCancelled = true
        if (isRiding(player.uniqueId)) {
            dismount(player)
        } else {
            mount(player, tier)
        }
    }

    @EventHandler
    fun onSlotSwitch(event: PlayerItemHeldEvent) {
        if (isRiding(event.player.uniqueId)) dismount(event.player, silent = true)
    }

    @EventHandler
    fun onSneakDismount(event: PlayerToggleSneakEvent) {
        if (event.isSneaking && isRiding(event.player.uniqueId)) dismount(event.player)
    }

    @EventHandler
    fun onDropDismount(event: PlayerDropItemEvent) {
        if (isRiding(event.player.uniqueId)) dismount(event.player, silent = true)
    }

    @EventHandler
    fun onDamageDismount(event: EntityDamageEvent) {
        val p = event.entity as? Player ?: return
        if (event.finalDamage >= 3.0 && isRiding(p.uniqueId)) dismount(p)
    }

    @EventHandler
    fun onDeath(event: PlayerDeathEvent) {
        dismount(event.entity, silent = true)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        dismount(event.player, silent = true)
    }
}
