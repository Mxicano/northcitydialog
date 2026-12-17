package com.northcity.dialog.compat

import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.entity.Player
import java.util.Random

data class RegionBounds(
    val id: String,
    val worldName: String,
    val minX: Int,
    val minY: Int,
    val minZ: Int,
    val maxX: Int,
    val maxY: Int,
    val maxZ: Int
) {
    fun centerLocation(fallbackY: Double? = null): Location? {
        val w = Bukkit.getWorld(worldName) ?: return null
        val cx = (minX + maxX) / 2.0 + 0.5
        val cz = (minZ + maxZ) / 2.0 + 0.5
        val cy = fallbackY ?: (w.getHighestBlockYAt(cx.toInt(), cz.toInt()) + 1.0).coerceIn(w.minHeight + 2.0, w.maxHeight - 3.0)
        return Location(w, cx, cy, cz)
    }

    fun containsBlock(x: Int, z: Int): Boolean = x in minX..maxX && z in minZ..maxZ
}

object WorldGuardHook {
    private val rng = Random()

    @Volatile
    private var checked = false
    @Volatile
    private var available = false

    fun refresh() {
        checked = false
        available = false
        isAvailable()
    }

    fun isAvailable(): Boolean {
        if (checked) return available
        checked = true
        available = Bukkit.getPluginManager().getPlugin("WorldGuard") != null && runCatching {
            Class.forName("com.sk89q.worldguard.WorldGuard")
            Class.forName("com.sk89q.worldedit.bukkit.BukkitAdapter")
            true
        }.getOrDefault(false)
        return available
    }

    private fun getRegionManagerFor(world: World): Any? {
        if (!isAvailable()) return null
        return runCatching {
            val wgClass = Class.forName("com.sk89q.worldguard.WorldGuard")
            val wg = wgClass.getMethod("getInstance").invoke(null) ?: return null
            val platform = wg.javaClass.getMethod("getPlatform").invoke(wg) ?: return null
            val container = platform.javaClass.getMethod("getRegionContainer").invoke(platform) ?: return null
            val adapterClass = Class.forName("com.sk89q.worldedit.bukkit.BukkitAdapter")
            val weWorldClass = Class.forName("com.sk89q.worldedit.world.World")
            val weWorld = adapterClass.getMethod("adapt", World::class.java).invoke(null, world) ?: return null
            container.javaClass.getMethod("get", weWorldClass).invoke(container, weWorld)
        }.getOrNull()
    }

    private fun extractCoord(vec: Any, primaryName: String, fallbackName: String): Int? {
        return runCatching {
            (vec.javaClass.getMethod(primaryName).invoke(vec) as? Number)?.toInt()
        }.getOrNull() ?: runCatching {
            (vec.javaClass.getMethod(fallbackName).invoke(vec) as? Number)?.toInt()
        }.getOrNull()
    }

    fun getRegionIdsAt(location: Location): Set<String> {
        if (!isAvailable()) return emptySet()
        return runCatching {
            val wgClass = Class.forName("com.sk89q.worldguard.WorldGuard")
            val wg = wgClass.getMethod("getInstance").invoke(null) ?: return emptySet()
            val platform = wg.javaClass.getMethod("getPlatform").invoke(wg) ?: return emptySet()
            val container = platform.javaClass.getMethod("getRegionContainer").invoke(platform) ?: return emptySet()
            val query = container.javaClass.getMethod("createQuery").invoke(container) ?: return emptySet()

            val adapterClass = Class.forName("com.sk89q.worldedit.bukkit.BukkitAdapter")
            val weLocClass = Class.forName("com.sk89q.worldedit.util.Location")
            val adapted = adapterClass.getMethod("adapt", Location::class.java).invoke(null, location) ?: return emptySet()
            val regionSet = query.javaClass.getMethod("getApplicableRegions", weLocClass).invoke(query, adapted) ?: return emptySet()
            val regions = regionSet.javaClass.getMethod("getRegions").invoke(regionSet) as? Iterable<*> ?: return emptySet()

            val out = LinkedHashSet<String>()
            for (r in regions) {
                if (r == null) continue
                val id = r.javaClass.getMethod("getId").invoke(r) as? String
                if (!id.isNullOrBlank()) out.add(id.lowercase())
            }
            out
        }.getOrDefault(emptySet())
    }

    fun listRegionsInWorld(world: World): List<String> {
        val rm = getRegionManagerFor(world) ?: return emptyList()
        return runCatching {
            val map = rm.javaClass.getMethod("getRegions").invoke(rm) as? Map<*, *> ?: return emptyList()
            map.keys.mapNotNull { it?.toString()?.lowercase() }
                .filter { it != "__global__" }
                .sorted()
        }.getOrDefault(emptyList())
    }

    fun regionExists(world: World, regionId: String): Boolean {
        if (regionId.isBlank()) return false
        return getRegionBounds(world, regionId) != null
    }

    fun getRegionBounds(world: World, regionId: String): RegionBounds? {
        if (regionId.isBlank()) return null
        val rm = getRegionManagerFor(world) ?: return null
        val clean = regionId.trim().lowercase()
        return runCatching {
            val region = rm.javaClass.getMethod("getRegion", String::class.java).invoke(rm, clean) ?: return null
            val minVec = region.javaClass.getMethod("getMinimumPoint").invoke(region) ?: return null
            val maxVec = region.javaClass.getMethod("getMaximumPoint").invoke(region) ?: return null

            val minX = extractCoord(minVec, "x", "getX") ?: return null
            val minY = extractCoord(minVec, "y", "getY") ?: return null
            val minZ = extractCoord(minVec, "z", "getZ") ?: return null
            val maxX = extractCoord(maxVec, "x", "getX") ?: return null
            val maxY = extractCoord(maxVec, "y", "getY") ?: return null
            val maxZ = extractCoord(maxVec, "z", "getZ") ?: return null

            RegionBounds(clean, world.name, minX, minY, minZ, maxX, maxY, maxZ)
        }.getOrNull()
    }

    /**
     * Picks a random safe walkable block inside a WorldGuard region (solid non-leaf/non-liquid floor + 2 air headroom blocks).
     * Used as an intelligent fallback if an admin has not manually placed a MeetupSpot inside the region yet.
     */
    fun pickRandomSafeLocationInRegion(world: World, regionId: String, nearY: Double? = null, maxAttempts: Int = 28): Location? {
        val bounds = getRegionBounds(world, regionId) ?: return null
        val spanX = (bounds.maxX - bounds.minX - 1).coerceAtLeast(1)
        val spanZ = (bounds.maxZ - bounds.minZ - 1).coerceAtLeast(1)
        val baseX = if (bounds.maxX - bounds.minX >= 2) bounds.minX + 1 else bounds.minX
        val baseZ = if (bounds.maxZ - bounds.minZ >= 2) bounds.minZ + 1 else bounds.minZ

        for (attempt in 0 until maxAttempts) {
            val rx = baseX + rng.nextInt(spanX)
            val rz = baseZ + rng.nextInt(spanZ)
            if (!world.isChunkLoaded(rx shr 4, rz shr 4) && attempt < maxAttempts - 4) continue

            val candidateY = findSafeWalkableY(world, rx, rz, nearY, bounds.minY, bounds.maxY)
            if (candidateY != null) {
                return Location(world, rx + 0.5, candidateY.toDouble(), rz + 0.5)
            }
        }
        return null
    }

    private fun findSafeWalkableY(world: World, x: Int, z: Int, nearY: Double?, minY: Int, maxY: Int): Int? {
        val topY = world.getHighestBlockYAt(x, z)
        val checkHeights = mutableListOf<Int>()
        if (nearY != null) {
            val ny = nearY.toInt()
            for (dy in listOf(0, 1, -1, 2, -2, 3, -3, 4, -4)) {
                checkHeights.add(ny + dy)
            }
        }
        checkHeights.add(topY + 1)

        val lo = maxOf(world.minHeight + 1, minY)
        val hi = minOf(world.maxHeight - 2, maxY + 3)

        for (y in checkHeights) {
            if (y !in lo..hi) continue
            val floor = world.getBlockAt(x, y - 1, z)
            val feet = world.getBlockAt(x, y, z)
            val head = world.getBlockAt(x, y + 1, z)
            if (isSafeFloor(floor.type) && feet.isPassable && !feet.isLiquid && head.isPassable && !head.isLiquid) {
                return y
            }
        }
        return null
    }

    private fun isSafeFloor(mat: Material): Boolean {
        if (!mat.isSolid || mat == Material.AIR || mat == Material.BARRIER) return false
        val name = mat.name
        if (name.contains("LEAVES") || name.contains("LAVA") || name.contains("WATER") ||
            name.contains("MAGMA") || name.contains("CACTUS") || name.contains("FIRE") ||
            name.contains("CAMPFIRE") || name.contains("FENCE") || name.contains("WALL")
        ) return false
        return true
    }

    fun isInRegion(player: Player, regionId: String): Boolean {
        if (regionId.isBlank()) return false
        val target = regionId.trim().lowercase()
        return getRegionIdsAt(player.location).any { it.equals(target, ignoreCase = true) }
    }

    fun primaryRegionName(location: Location): String {
        val ids = getRegionIdsAt(location)
        return ids.firstOrNull { !it.equals("__global__", ignoreCase = true) } ?: "Wilderness"
    }
}
