package com.northcity.dialog.npc

import org.bukkit.Bukkit
import org.bukkit.Location
import java.util.UUID

enum class NpcRole {
    CITIZEN,
    COP;

    companion object {
        fun parse(raw: String?): NpcRole =
            if (raw.equals("cop", ignoreCase = true) || raw.equals("police", ignoreCase = true)) COP else CITIZEN
    }
}

enum class ScheduleAction {
    WALK_TO,
    PATROL,
    ENTER_HOME;

    companion object {
        fun parse(raw: String?): ScheduleAction = when (raw?.trim()?.uppercase()) {
            "PATROL" -> PATROL
            "ENTER_HOME", "ENTER_HOME_DESPAWN", "SLEEP", "HOME" -> ENTER_HOME
            else -> WALK_TO
        }
    }
}

data class ScheduleSlot(
    val timeLabel: String,
    val startTick: Long, // 0..23999 (0 = 06:00 AM, 6000 = 12:00 PM, 12000 = 06:00 PM, 18000 = 12:00 AM)
    val targetNodeId: String,
    val action: ScheduleAction,
    val activity: String
)

data class NpcPersonality(
    val traits: List<String> = listOf("neutral"),
    val speechStyle: String = "casual",
    val favoriteItem: String = "coffee",
    val hatedItem: String = "weapon",
    val knifeChanceOverride: Double? = null,
    val nocturnal: Boolean = false
)

data class NpcProfile(
    val id: String,
    val name: String,
    val role: NpcRole,
    val jobId: String,
    val story: String,
    val dialogueId: String?,
    val shopId: String?,
    val homeNodeId: String,
    val personality: NpcPersonality,
    val schedule: List<ScheduleSlot>
)

data class WaypointNode(
    val id: String,
    val worldName: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float = 0f,
    val neighbors: MutableSet<String> = linkedSetOf()
) {
    fun toLocation(): Location? {
        val world = Bukkit.getWorld(worldName) ?: return null
        return Location(world, x, y, z, yaw, 0f)
    }
}

data class NpcRuntimeState(
    val profileId: String,
    var entityUuid: UUID? = null,
    var currentNodeId: String = "",
    var targetNodeId: String = "",
    var currentActivity: String = "idle",
    var isInsideHome: Boolean = false,
    var deadUntilEpochMs: Long = 0L,
    var disarmedUntilDay: Long = 0L,
    var activeRoute: MutableList<String> = mutableListOf(),
    var routeIndex: Int = 0,
    var worldName: String = "",
    var virtualX: Double = 0.0,
    var virtualY: Double = 64.0,
    var virtualZ: Double = 0.0
) {
    fun isDead(nowMs: Long = System.currentTimeMillis()): Boolean = deadUntilEpochMs > nowMs

    fun remainingDeadSeconds(nowMs: Long = System.currentTimeMillis()): Long =
        ((deadUntilEpochMs - nowMs) / 1000L).coerceAtLeast(0L)

    fun isDisarmed(currentInGameDay: Long): Boolean = disarmedUntilDay > currentInGameDay

    fun remainingDisarmedDays(currentInGameDay: Long): Long =
        (disarmedUntilDay - currentInGameDay).coerceAtLeast(0L)

    fun virtualLocation(): Location? {
        val w = Bukkit.getWorld(worldName) ?: return null
        return Location(w, virtualX, virtualY, virtualZ)
    }
}
