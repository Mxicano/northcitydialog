package com.northcity.dialog.property

import org.bukkit.Bukkit
import org.bukkit.Location
import java.util.UUID

data class BlockOffset(
    val x: Int,
    val y: Int,
    val z: Int
)

data class SpawnOffset(
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float = 0f
)

data class InteriorTemplate(
    val id: String,
    val sizeX: Int,
    val sizeY: Int,
    val sizeZ: Int,
    val spawnOffset: SpawnOffset,
    val exitDoorOffset: BlockOffset,
    val buildMin: BlockOffset,
    val buildMax: BlockOffset,
    val hasCustomStructureFile: Boolean = false
)

data class PropertyDefinition(
    val id: String,
    val displayName: String,
    val price: Double,
    val templateId: String,
    val worldName: String,
    val doorX: Int,
    val doorY: Int,
    val doorZ: Int,
    val exitX: Double,
    val exitY: Double,
    val exitZ: Double,
    val exitYaw: Float
) {
    fun matchesDoor(loc: Location): Boolean {
        if (loc.world?.name != worldName) return false
        if (loc.blockX != doorX || loc.blockZ != doorZ) return false
        // Doors are 2 blocks tall (lower + upper half)
        return loc.blockY == doorY || loc.blockY == doorY + 1 || loc.blockY == doorY - 1
    }

    fun exteriorExitLocation(): Location? {
        val world = Bukkit.getWorld(worldName) ?: return null
        return Location(world, exitX, exitY, exitZ, exitYaw, 0f)
    }
}

/**
 * Lightweight timestamp-based machine record stored per property instance so machines & plants
 * catch up automatically when the owner returns — without force-loading empty chunks!
 */
data class PropertyMachineData(
    val type: String,
    val level: Int = 1,
    val lastUpdatedMs: Long = System.currentTimeMillis(),
    val progress: Double = 0.0
)

data class PropertyInstance(
    val propertyId: String,
    val ownerUuid: UUID,
    val ownerName: String,
    val gridIndex: Int,
    val originX: Int,
    val originY: Int,
    val originZ: Int,
    val guests: MutableSet<UUID> = linkedSetOf(),
    var lastVisitedMs: Long = System.currentTimeMillis(),
    val machines: MutableMap<String, PropertyMachineData> = linkedMapOf()
) {
    fun instanceKey(): String = "${propertyId.lowercase()}:$ownerUuid"

    fun canAccess(playerUuid: UUID): Boolean =
        playerUuid == ownerUuid || playerUuid in guests
}
