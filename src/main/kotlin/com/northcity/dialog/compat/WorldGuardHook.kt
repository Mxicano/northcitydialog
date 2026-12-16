package com.northcity.dialog.compat

import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.Player

object WorldGuardHook {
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
