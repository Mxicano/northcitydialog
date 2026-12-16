package com.northcity.dialog.npc

import org.bukkit.Location
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.Plugin
import java.io.File
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

object WaypointGraph {
    private val nodes = ConcurrentHashMap<String, WaypointNode>()
    private var file: File? = null

    fun load(plugin: Plugin) {
        val f = File(plugin.dataFolder, "nodes.yml")
        file = f
        nodes.clear()
        if (!f.exists()) {
            f.parentFile?.mkdirs()
            f.writeText("# North City Waypoint Graph — Create nodes in-game with /ncdialog node add <id> and /ncdialog node link <id1> <id2>\nnodes: {}\n", Charsets.UTF_8)
            return
        }

        val yaml = YamlConfiguration.loadConfiguration(f)
        val sec = yaml.getConfigurationSection("nodes") ?: return
        for (id in sec.getKeys(false)) {
            val sub = sec.getConfigurationSection(id) ?: continue
            val world = sub.getString("world") ?: continue
            val node = WaypointNode(
                id = id.lowercase(),
                worldName = world,
                x = sub.getDouble("x"),
                y = sub.getDouble("y"),
                z = sub.getDouble("z"),
                yaw = sub.getDouble("yaw", 0.0).toFloat(),
                neighbors = sub.getStringList("neighbors").map { it.lowercase() }.toMutableSet()
            )
            nodes[node.id] = node
        }
    }

    fun save() {
        val f = file ?: return
        val yaml = YamlConfiguration()
        for ((id, node) in nodes.toSortedMap()) {
            val base = "nodes.$id"
            yaml.set("$base.world", node.worldName)
            yaml.set("$base.x", node.x)
            yaml.set("$base.y", node.y)
            yaml.set("$base.z", node.z)
            yaml.set("$base.yaw", node.yaw.toDouble())
            yaml.set("$base.neighbors", node.neighbors.sorted())
        }
        runCatching { yaml.save(f) }
    }

    fun addNode(id: String, loc: Location): WaypointNode {
        val key = id.lowercase()
        val existingNeighbors = nodes[key]?.neighbors ?: linkedSetOf()
        val node = WaypointNode(
            id = key,
            worldName = loc.world.name,
            x = loc.x,
            y = loc.y,
            z = loc.z,
            yaw = loc.yaw,
            neighbors = existingNeighbors
        )
        nodes[key] = node
        save()
        return node
    }

    fun removeNode(id: String): Boolean {
        val key = id.lowercase()
        val removed = nodes.remove(key) ?: return false
        for (other in nodes.values) {
            other.neighbors.remove(key)
        }
        save()
        return removed != null
    }

    fun link(idA: String, idB: String): Boolean {
        val a = nodes[idA.lowercase()] ?: return false
        val b = nodes[idB.lowercase()] ?: return false
        if (a.id == b.id || a.worldName != b.worldName) return false
        a.neighbors.add(b.id)
        b.neighbors.add(a.id)
        save()
        return true
    }

    fun get(id: String): WaypointNode? = nodes[id.lowercase()]

    fun allIds(): List<String> = nodes.keys.sorted()

    fun count(): Int = nodes.size

    fun nearestNodes(origin: Location, minDist: Double, maxDist: Double, limit: Int): List<WaypointNode> {
        val wName = origin.world.name
        val minSq = minDist * minDist
        val maxSq = maxDist * maxDist
        return nodes.values
            .filter { it.worldName == wName }
            .map { node ->
                val dx = node.x - origin.x
                val dy = node.y - origin.y
                val dz = node.z - origin.z
                node to (dx * dx + dy * dy + dz * dz)
            }
            .filter { (_, dSq) -> dSq in minSq..maxSq }
            .sortedBy { it.second }
            .take(limit)
            .map { it.first }
    }

    /**
     * Computes shortest street path along connected North City waypoint nodes using Dijkstra.
     * Falls back cleanly to direct [startId, endId] if nodes are not linked yet.
     */
    fun findShortestPath(startId: String, endId: String): List<String> {
        val sKey = startId.lowercase()
        val eKey = endId.lowercase()
        if (sKey == eKey) return listOf(eKey)
        val startNode = nodes[sKey] ?: return listOf(eKey)
        val endNode = nodes[eKey] ?: return listOf(eKey)
        if (startNode.worldName != endNode.worldName) return listOf(eKey)

        val dist = HashMap<String, Double>()
        val prev = HashMap<String, String>()
        val pq = PriorityQueue<Pair<String, Double>>(compareBy { it.second })

        dist[sKey] = 0.0
        pq.add(sKey to 0.0)

        while (pq.isNotEmpty()) {
            val (uId, d) = pq.poll()
            if (uId == eKey) break
            if (d > (dist[uId] ?: Double.MAX_VALUE)) continue
            val u = nodes[uId] ?: continue

            for (vId in u.neighbors) {
                val v = nodes[vId] ?: continue
                val edgeCost = distance(u, v)
                val nd = d + edgeCost
                if (nd < (dist[vId] ?: Double.MAX_VALUE)) {
                    dist[vId] = nd
                    prev[vId] = uId
                    pq.add(vId to nd)
                }
            }
        }

        if (!prev.containsKey(eKey)) {
            return listOf(sKey, eKey)
        }

        val path = ArrayDeque<String>()
        var cur: String? = eKey
        while (cur != null) {
            path.addFirst(cur)
            cur = prev[cur]
        }
        return path.toList()
    }

    private fun distance(a: WaypointNode, b: WaypointNode): Double {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }
}
