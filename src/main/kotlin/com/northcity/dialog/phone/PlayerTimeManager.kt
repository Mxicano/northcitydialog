package com.northcity.dialog.phone

import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.property.PropertyManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.steal.StealManager
import com.northcity.dialog.util.SafeStorage
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.title.Title
import org.bukkit.Bukkit
import org.bukkit.Tag
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerBedEnterEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.plugin.Plugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.scheduler.BukkitTask
import java.io.File
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class PlayerClockState(
    val uuid: UUID,
    var day: Long = 1L,
    var tickOfDay: Long = 1000L,
    var apartmentBought: Boolean = false,
    var needsSleep: Boolean = false,
    var fractionalTicks: Double = 0.0
)

object PlayerTimeManager : Listener {
    const val START_DAY_TICK: Long = 1000L       // 07:00 AM
    const val SLEEP_STOP_TICK: Long = 22_000L    // 04:00 AM
    const val EARLIEST_SLEEP_TICK: Long = 14_000L // 08:00 PM

    private val ACCENT = TextColor.color(0xFCC860)
    private val GREEN = TextColor.color(0x5BFF82)
    private val RED = TextColor.color(0xFF5E5E)

    private val clocks = ConcurrentHashMap<UUID, PlayerClockState>()
    private val sleepingTransition = ConcurrentHashMap.newKeySet<UUID>()
    private val sleepReminderMs = ConcurrentHashMap<UUID, Long>()

    private lateinit var plugin: Plugin
    private lateinit var saveFile: File
    private var tickTask: BukkitTask? = null
    private var saveCounter: Int = 0

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.saveFile = File(plugin.dataFolder, "player_times.yml")
        load()
        Bukkit.getPluginManager().registerEvents(this, plugin)

        for (p in Bukkit.getOnlinePlayers()) {
            applyPlayerJoinState(p)
        }

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickAllOnlinePlayers()
            saveCounter++
            if (saveCounter >= 30) {
                saveCounter = 0
                save()
            }
        }, 20L, 20L)
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        save()
        sleepingTransition.clear()
        sleepReminderMs.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun getOrCreate(uuid: UUID): PlayerClockState {
        return clocks.computeIfAbsent(uuid) { uid ->
            val alreadyOwns = PropertyManager.hasAnyProperty(uid)
            PlayerClockState(
                uuid = uid,
                day = 1L,
                tickOfDay = START_DAY_TICK,
                apartmentBought = alreadyOwns,
                needsSleep = false
            )
        }
    }

    fun getDay(uuid: UUID): Long = getOrCreate(uuid).day

    fun getTickOfDay(uuid: UUID): Long = getOrCreate(uuid).tickOfDay

    fun getPeriod(uuid: UUID): DayPeriod = DayPeriod.current(getTickOfDay(uuid))

    fun formatClock24(uuid: UUID): String = DayPeriod.formatClock24(getTickOfDay(uuid))

    fun formatClock12(uuid: UUID): String = DayPeriod.formatClock12(getTickOfDay(uuid))

    fun formatDayAndTime(uuid: UUID): String {
        val st = getOrCreate(uuid)
        return "D${st.day} ${DayPeriod.formatClock24(st.tickOfDay)}"
    }

    fun isFrozenForApartment(uuid: UUID): Boolean {
        if (!DialogConfig.economy.requireApartmentForTime) return false
        return !getOrCreate(uuid).apartmentBought
    }

    fun needsSleep(uuid: UUID): Boolean = getOrCreate(uuid).needsSleep

    fun hasBoughtApartment(uuid: UUID): Boolean = getOrCreate(uuid).apartmentBought

    fun unlockApartmentTime(player: Player, announce: Boolean = true): Boolean {
        val st = getOrCreate(player.uniqueId)
        val wasFrozen = !st.apartmentBought
        st.apartmentBought = true
        syncClientSky(player, st)
        save()
        if (wasFrozen && announce) {
            player.sendMessage(
                Component.text("[North City Time] ", GREEN, TextDecoration.BOLD)
                    .append(Component.text("Apartment secured! Your personal city clock is now running from 07:00 AM.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.player.levelup", 1.35f)
        }
        return wasFrozen
    }

    fun freezeApartmentTime(player: Player) {
        val st = getOrCreate(player.uniqueId)
        st.apartmentBought = false
        st.tickOfDay = START_DAY_TICK
        st.needsSleep = false
        st.fractionalTicks = 0.0
        syncClientSky(player, st)
        save()
    }

    fun setPlayerClock(player: Player, day: Long? = null, tickOfDay: Long? = null) {
        val st = getOrCreate(player.uniqueId)
        if (day != null) st.day = day.coerceAtLeast(1L)
        if (tickOfDay != null) {
            val norm = DayPeriod.normalizeTick(tickOfDay)
            st.tickOfDay = norm
            st.needsSleep = (norm == SLEEP_STOP_TICK)
            st.fractionalTicks = 0.0
        }
        syncClientSky(player, st)
        save()
    }

    fun resetPlayer(uuid: UUID) {
        val st = PlayerClockState(
            uuid = uuid,
            day = 1L,
            tickOfDay = START_DAY_TICK,
            apartmentBought = false,
            needsSleep = false,
            fractionalTicks = 0.0
        )
        clocks[uuid] = st
        sleepingTransition.remove(uuid)
        sleepReminderMs.remove(uuid)
        Bukkit.getPlayer(uuid)?.let { syncClientSky(it, st) }
        save()
    }

    fun forceSleepNextDay(player: Player) {
        val st = getOrCreate(player.uniqueId)
        advancePlayerToNextMorning(player, st)
    }

    private fun tickAllOnlinePlayers() {
        val ticksPerSec = DialogConfig.economy.personalTimeTicksPerSecond.coerceIn(1.0, 200.0)
        val requireApt = DialogConfig.economy.requireApartmentForTime
        val nowMs = System.currentTimeMillis()

        for (player in Bukkit.getOnlinePlayers()) {
            val uuid = player.uniqueId
            if (uuid in sleepingTransition) continue

            val st = getOrCreate(uuid)
            if (!player.isSleepingIgnored) player.isSleepingIgnored = true

            if (requireApt && !st.apartmentBought) {
                if (PropertyManager.hasAnyProperty(uuid)) {
                    st.apartmentBought = true
                    save()
                } else {
                    st.tickOfDay = START_DAY_TICK
                    st.needsSleep = false
                    syncClientSky(player, st)
                    continue
                }
            }

            if (st.needsSleep || st.tickOfDay == SLEEP_STOP_TICK) {
                st.tickOfDay = SLEEP_STOP_TICK
                st.needsSleep = true
                syncClientSky(player, st)

                val lastRem = sleepReminderMs[uuid] ?: 0L
                if (nowMs - lastRem >= 12_000L &&
                    DialogManager.get(uuid) == null &&
                    !StealManager.isStealing(uuid) &&
                    !AerialMapManager.isInAerialMap(uuid)
                ) {
                    sleepReminderMs[uuid] = nowMs
                    player.sendMessage(
                        Component.text("[04:00 AM — Sleep Required] ", RED, TextDecoration.BOLD)
                            .append(Component.text("Day ${st.day} has ended! Sleep in a bed in your apartment to start Day ${st.day + 1}.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                    )
                }
                continue
            }

            st.fractionalTicks += ticksPerSec
            val whole = st.fractionalTicks.toLong()
            if (whole > 0L) {
                st.fractionalTicks -= whole.toDouble()
                val prev = st.tickOfDay
                val next = (prev + whole) % 24_000L

                val hitStop = (prev < SLEEP_STOP_TICK && prev + whole >= SLEEP_STOP_TICK)
                if (hitStop) {
                    st.tickOfDay = SLEEP_STOP_TICK
                    st.needsSleep = true
                    st.fractionalTicks = 0.0
                    sleepReminderMs[uuid] = nowMs
                    player.sendMessage(
                        Component.text("[04:00 AM — Day ${st.day} Paused] ", RED, TextDecoration.BOLD)
                            .append(Component.text("It's 4:00 AM! Go sleep in a bed to wake up on Day ${st.day + 1} at 07:00 AM.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                    )
                    playSound(player, "minecraft:block.note_block.bass", 0.75f)
                } else {
                    st.tickOfDay = next
                }
                syncClientSky(player, st)
            }
        }
    }

    private fun syncClientSky(player: Player, st: PlayerClockState) {
        player.setPlayerTime(st.tickOfDay, false)
    }

    private fun applyPlayerJoinState(player: Player) {
        player.isSleepingIgnored = true
        val st = getOrCreate(player.uniqueId)
        if (!st.apartmentBought && PropertyManager.hasAnyProperty(player.uniqueId)) {
            st.apartmentBought = true
            save()
        }
        syncClientSky(player, st)
    }

    private fun canSleepNow(st: PlayerClockState): Boolean {
        if (st.needsSleep) return true
        return st.tickOfDay in EARLIEST_SLEEP_TICK..SLEEP_STOP_TICK
    }

    private fun triggerSoloSleepTransition(player: Player, st: PlayerClockState) {
        val uuid = player.uniqueId
        if (!sleepingTransition.add(uuid)) return

        player.addPotionEffect(PotionEffect(PotionEffectType.BLINDNESS, 46, 0, false, false, false))
        player.showTitle(
            Title.title(
                Component.text("Sleeping...", ACCENT, TextDecoration.BOLD),
                Component.text("Ending Day ${st.day}...", NamedTextColor.GRAY),
                Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(1400), Duration.ofMillis(350))
            )
        )
        playSound(player, "minecraft:block.wool.place", 0.8f)

        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            sleepingTransition.remove(uuid)
            if (!player.isOnline) return@Runnable
            if (player.isSleeping) {
                runCatching { player.wakeup(false) }
            }
            advancePlayerToNextMorning(player, st)
        }, 38L)
    }

    private fun advancePlayerToNextMorning(player: Player, st: PlayerClockState) {
        st.day += 1L
        st.tickOfDay = START_DAY_TICK
        st.needsSleep = false
        st.fractionalTicks = 0.0
        syncClientSky(player, st)
        save()

        player.health = player.health.coerceAtLeast(16.0).coerceAtMost(20.0)
        player.foodLevel = 20
        player.saturation = 10f

        player.showTitle(
            Title.title(
                Component.text("DAY ${st.day}", GREEN, TextDecoration.BOLD),
                Component.text("07:00 AM • Good Morning!", NamedTextColor.WHITE),
                Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(2200), Duration.ofMillis(500))
            )
        )
        playSound(player, "minecraft:entity.experience_orb.pickup", 1.35f)
        DialogManager.refreshPlayerNow(player)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onBedEnter(event: PlayerBedEnterEvent) {
        val player = event.player
        val st = getOrCreate(player.uniqueId)

        if (!canSleepNow(st)) {
            event.isCancelled = true
            val curStr = DayPeriod.formatClock12(st.tickOfDay)
            player.sendMessage(
                Component.text("[Sleep] ", ACCENT, TextDecoration.BOLD)
                    .append(Component.text("It's only $curStr! You can sleep starting at 08:00 PM or when your day pauses at 04:00 AM.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
            )
            return
        }

        event.setUseBed(Event.Result.ALLOW)
        triggerSoloSleepTransition(player, st)
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onRightClickBedFallback(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        if (event.action != Action.RIGHT_CLICK_BLOCK) return
        val block = event.clickedBlock ?: return
        if (!Tag.BEDS.isTagged(block.type)) return

        val player = event.player
        if (player.isSneaking) return
        val st = getOrCreate(player.uniqueId)
        if (!canSleepNow(st)) {
            event.isCancelled = true
            val curStr = DayPeriod.formatClock12(st.tickOfDay)
            player.sendMessage(
                Component.text("[Sleep] ", ACCENT, TextDecoration.BOLD)
                    .append(Component.text("It's $curStr — come back after 08:00 PM (or at 04:00 AM) to sleep.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
            )
            return
        }

        event.isCancelled = true
        triggerSoloSleepTransition(player, st)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onJoin(event: PlayerJoinEvent) {
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            if (event.player.isOnline) applyPlayerJoinState(event.player)
        }, 4L)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val uid = event.player.uniqueId
        sleepingTransition.remove(uid)
        sleepReminderMs.remove(uid)
        save()
    }

    private fun load() {
        clocks.clear()
        val yaml = SafeStorage.loadYaml(saveFile)
        val root = yaml.getConfigurationSection("players") ?: return
        for (uidStr in root.getKeys(false)) {
            val uid = runCatching { UUID.fromString(uidStr) }.getOrNull() ?: continue
            val s = root.getConfigurationSection(uidStr) ?: continue
            clocks[uid] = PlayerClockState(
                uuid = uid,
                day = s.getLong("day", 1L).coerceAtLeast(1L),
                tickOfDay = DayPeriod.normalizeTick(s.getLong("tick", START_DAY_TICK)),
                apartmentBought = s.getBoolean("apartment-bought", false),
                needsSleep = s.getBoolean("needs-sleep", false)
            )
        }
    }

    fun save() {
        if (!::saveFile.isInitialized) return
        val yaml = YamlConfiguration()
        for ((uid, st) in clocks) {
            val p = "players.$uid"
            yaml.set("$p.day", st.day)
            yaml.set("$p.tick", st.tickOfDay)
            yaml.set("$p.apartment-bought", st.apartmentBought)
            yaml.set("$p.needs-sleep", st.needsSleep)
        }
        SafeStorage.saveYamlAsync(saveFile, yaml)
    }

    private fun playSound(player: Player, id: String, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key(id), Sound.Source.MASTER, 0.65f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }
}
