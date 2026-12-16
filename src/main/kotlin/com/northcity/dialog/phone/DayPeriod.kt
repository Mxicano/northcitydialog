package com.northcity.dialog.phone

import net.kyori.adventure.text.format.TextColor
import org.bukkit.Material

enum class DayPeriod(
    val id: String,
    val displayName: String,
    val timeRange: String,
    val order: Int,
    val startTick: Long,
    val endTick: Long,
    val color: TextColor,
    val iconMaterial: Material
) {
    MORNING("morning", "Morning", "06:00 - 11:59", 0, 0L, 5999L, TextColor.color(0xFCC860), Material.SUNFLOWER),
    AFTERNOON("afternoon", "Afternoon", "12:00 - 17:59", 1, 6000L, 11999L, TextColor.color(0x58C4F6), Material.GOLD_INGOT),
    EVENING("evening", "Evening", "18:00 - 23:59", 2, 12000L, 17999L, TextColor.color(0xFB923C), Material.LANTERN),
    LATE_NIGHT("late_night", "Late Night", "00:00 - 05:59", 3, 18000L, 23999L, TextColor.color(0xC87DFF), Material.AMETHYST_SHARD);

    companion object {
        fun normalizeTick(worldTime: Long): Long = ((worldTime % 24_000L) + 24_000L) % 24_000L

        fun current(worldTime: Long): DayPeriod {
            val t = normalizeTick(worldTime)
            return when {
                t < 6000L -> MORNING
                t < 12000L -> AFTERNOON
                t < 18000L -> EVENING
                else -> LATE_NIGHT
            }
        }

        /**
         * Strictly prevents scheduling a customer meetup for a period that has ALREADY ended today!
         */
        fun canScheduleToday(currentWorldTime: Long, targetPeriod: DayPeriod): Boolean {
            val cur = current(currentWorldTime)
            return targetPeriod.order >= cur.order
        }

        fun hasEndedToday(currentWorldTime: Long, targetPeriod: DayPeriod): Boolean =
            !canScheduleToday(currentWorldTime, targetPeriod)

        fun formatClock24(worldTime: Long): String {
            val t = normalizeTick(worldTime)
            val totalMinutes = ((t * 1440L) / 24_000L + 360L) % 1440L // tick 0 = 06:00
            val hh = (totalMinutes / 60L).toInt()
            val mm = (totalMinutes % 60L).toInt()
            return String.format("%02d:%02d", hh, mm)
        }

        fun formatClock12(worldTime: Long): String {
            val t = normalizeTick(worldTime)
            val totalMinutes = ((t * 1440L) / 24_000L + 360L) % 1440L
            val h24 = (totalMinutes / 60L).toInt()
            val mm = (totalMinutes % 60L).toInt()
            val ampm = if (h24 < 12) "AM" else "PM"
            val h12 = when {
                h24 == 0 -> 12
                h24 > 12 -> h24 - 12
                else -> h24
            }
            return String.format("%02d:%02d %s", h12, mm, ampm)
        }

        fun dayNumber(fullTime: Long): Long = (fullTime / 24_000L) + 1L

        fun parse(raw: String?): DayPeriod? {
            if (raw.isNullOrBlank()) return null
            val norm = raw.trim().lowercase().replace(" ", "_")
            return entries.firstOrNull { it.id == norm || it.name.equals(norm, ignoreCase = true) }
        }
    }
}
