package com.northcity.dialog.npc

import com.northcity.dialog.util.SafeStorage
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Particle
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.io.File
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

data class GraphConnectivityReport(
    val totalNodes: Int,
    val totalLinks: Int,
    val componentCount: Int,
    val isolatedNodeIds: List<String>,
    val largestComponentSize: Int
)

object WaypointGraph {
    private val nodes = ConcurrentHashMap<String, WaypointNode>()
    private var file: File? = null

    fun load(plugin: Plugin) {
        val f = File(plugin.dataFolder, "nodes.yml")
        file = f
        nodes.clear()
        val yaml = SafeStorage.loadYaml(f)
        if (!f.exists() && yaml.getConfigurationSection("nodes") == null) {
            f.parentFile?.mkdirs()
            f.writeText("# North City Waypoint Graph — Create nodes via /ncadmin or /ncdialog node add <id>\nnodes: {}\n", Charsets.UTF_8)
            return
        }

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
        SafeStorage.saveYamlAsync(f, yaml)
    }

    fun addNode(id: String, loc: Location): WaypointNode {
        val key = id.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "_")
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
        return true
    }

    fun removeNearestNode(origin: Location, maxRadius: Double = 6.0): WaypointNode? {
        val found = nearestNode(origin, maxRadius) ?: return null
        removeNode(found.id)
        return found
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

    fun unlink(idA: String, idB: String): Boolean {
        val a = nodes[idA.lowercase()] ?: return false
        val b = nodes[idB.lowercase()] ?: return false
        val r1 = a.neighbors.remove(b.id)
        val r2 = b.neighbors.remove(a.id)
        if (r1 || r2) save()
        return r1 || r2
    }

    /**
     * Automatically connects pairs of nodes in the same world within `maxRadius` blocks
     * (useful for quickly building connected street grids from the Admin Setup Menu).
     */
    fun autoLinkNearby(worldName: String? = null, maxRadius: Double = 24.0): Int {
        val maxSq = maxRadius * maxRadius
        val list = if (worldName != null) {
            nodes.values.filter { it.worldName.equals(worldName, ignoreCase = true) }
        } else {
            nodes.values.toList()
        }
        var added = 0
        for (i in list.indices) {
            for (j in i + 1 until list.size) {
                val a = list[i]
                val b = list[j]
                if (!a.worldName.equals(b.worldName, ignoreCase = true)) continue
                if (b.id in a.neighbors) continue
                val dSq = distanceSq(a, b)
                if (dSq <= maxSq) {
                    a.neighbors.add(b.id)
                    b.neighbors.add(a.id)
                    added++
                }
            }
        }
        if (added > 0) save()
        return added
    }

    fun get(id: String): WaypointNode? = nodes[id.lowercase()]

    fun allIds(): List<String> = nodes.keys.sorted()

    fun allNodes(worldName: String? = null): List<WaypointNode> =
        if (worldName != null) {
            nodes.values.filter { it.worldName.equals(worldName, ignoreCase = true) }.sortedBy { it.id }
        } else {
            nodes.values.sortedBy { it.id }
        }

    fun count(): Int = nodes.size

    fun nearestNode(origin: Location, maxDist: Double = 250.0): WaypointNode? {
        val wName = origin.world.name
        val maxSq = maxDist * maxDist
        var best: WaypointNode? = null
        var bestSq = maxSq
        for (node in nodes.values) {
            if (!node.worldName.equals(wName, ignoreCase = true)) continue
            val dx = node.x - origin.x
            val dy = node.y - origin.y
            val dz = node.z - origin.z
            val dSq = dx * dx + dy * dy + dz * dz
            if (dSq <= bestSq) {
                bestSq = dSq
                best = node
            }
        }
        return best
    }

    fun nearestNodes(origin: Location, minDist: Double, maxDist: Double, limit: Int): List<WaypointNode> {
        val wName = origin.world.name
        val minSq = minDist * minDist
        val maxSq = maxDist * maxDist
        return nodes.values
            .filter { it.worldName.equals(wName, ignoreCase = true) }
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
     * Checks connectivity of the entire street graph (finds disconnected islands & orphan nodes).
     */
    fun checkConnectivity(worldName: String): GraphConnectivityReport {
        val wNodes = allNodes(worldName)
        if (wNodes.isEmpty()) {
            return GraphConnectivityReport(0, 0, 0, emptyList(), 0)
        }
        val byId = wNodes.associateBy { it.id }
        var edgeSum = 0
        val isolated = mutableListOf<String>()
        for (n in wNodes) {
            val validNeighbors = n.neighbors.filter { it in byId }
            edgeSum += validNeighbors.size
            if (validNeighbors.isEmpty()) isolated.add(n.id)
        }
        val visited = HashSet<String>()
        var components = 0
        var largest = 0
        for (n in wNodes) {
            if (n.id in visited) continue
            components++
            var size = 0
            val queue = ArrayDeque<String>()
            queue.add(n.id)
            visited.add(n.id)
            while (queue.isNotEmpty()) {
                val cur = byId[queue.removeFirst()] ?: continue
                size++
                for (nb in cur.neighbors) {
                    if (nb in byId && visited.add(nb)) {
                        queue.add(nb)
                    }
                }
            }
            if (size > largest) largest = size
        }
        return GraphConnectivityReport(wNodes.size, edgeSum / 2, components, isolated, largest)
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
        if (!startNode.worldName.equals(endNode.worldName, ignoreCase = true)) return listOf(eKey)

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

    /**
     * Finds a smooth sequence of world Locations walking from `start` to `end` via the nearest connected graph nodes.
     */
    fun findPathBetweenLocations(start: Location, end: Location): List<Location> {
        if (start.world != end.world) return listOf(end.clone())
        val directDist = start.distance(end)
        if (directDist <= 10.0) return listOf(end.clone())

        val sNode = nearestNode(start, maxDist = 140.0)
        val eNode = nearestNode(end, maxDist = 140.0)
        if (sNode == null || eNode == null) {
            return listOf(end.clone())
        }

        val idPath = findShortestPath(sNode.id, eNode.id)
        val result = mutableListOf<Location>()
        for (nid in idPath) {
            nodes[nid]?.toLocation()?.let { result.add(it) }
        }
        // Avoid backtracking to sNode if the second node is already closer to start
        if (result.size >= 2 && result[0].distanceSquared(end) > start.distanceSquared(end) &&
            result[1].distanceSquared(start) < result[0].distanceSquared(end)
        ) {
            result.removeAt(0)
        }
        if (result.isEmpty() || result.last().distanceSquared(end) > 2.25) {
            result.add(end.clone())
        }
        return result
    }

    fun totalDistance(points: List<Location>, startFrom: Location? = null): Double {
        if (points.isEmpty()) return 0.0
        var total = 0.0
        var prev = startFrom ?: points.first()
        val startIdx = if (startFrom == null) 1 else 0
        for (i in startIdx until points.size) {
            val cur = points[i]
            if (prev.world == cur.world) {
                total += prev.distance(cur)
            }
            prev = cur
        }
        return total
    }

    fun totalPathLength(pathIds: List<String>): Double {
        if (pathIds.size < 2) return 0.0
        var total = 0.0
        for (i in 0 until pathIds.size - 1) {
            val a = nodes[pathIds[i].lowercase()] ?: continue
            val b = nodes[pathIds[i + 1].lowercase()] ?: continue
            if (a.worldName.equals(b.worldName, ignoreCase = true)) {
                total += distance(a, b)
            }
        }
        return total
    }

    /**
     * Renders glowing node beacons & link ribbons ONLY to the requesting admin (zero lag!).
     */
    fun renderDebugParticles(player: Player) {
        val w = player.world
        val pLoc = player.location
        val nodeDust = Particle.DustOptions(Color.fromRGB(0x5BFF82), 1.4f)
        val orphanDust = Particle.DustOptions(Color.fromRGB(0xFF5E5E), 1.6f)
        val linkDust = Particle.DustOptions(Color.fromRGB(0x58C4F6), 0.9f)
        val drawnEdges = HashSet<String>()

        for (node in allNodes(w.name)) {
            val loc = node.toLocation() ?: continue
            if (loc.distanceSquared(pLoc) > 64.0 * 64.0) continue
            val dust = if (node.neighbors.isEmpty()) orphanDust else nodeDust
            player.spawnParticle(Particle.DUST, loc.x, loc.y + 0.6, loc.z, 2, 0.08, 0.25, 0.08, 0.0, dust)

            for (nbId in node.neighbors) {
                val edgeKey = if (node.id < nbId) "${node.id}:$nbId" else "$nbId:${node.id}"
                if (!drawnEdges.add(edgeKey)) continue
                val nb = nodes[nbId] ?: continue
                val nbLoc = nb.toLocation() ?: continue
                val dist = loc.distance(nbLoc).coerceAtLeast(1.0)
                val steps = (dist / 1.8).toInt().coerceIn(2, 18)
                for (s in 1 until steps) {
                    val t = s.toDouble() / steps.toDouble()
                    val lx = loc.x + (nbLoc.x - loc.x) * t
                    val ly = loc.y + (nbLoc.y - loc.y) * t + 0.5
                    val lz = loc.z + (nbLoc.z - loc.z) * t
                    player.spawnParticle(Particle.DUST, lx, ly, lz, 1, 0.0, 0.0, 0.0, 0.0, linkDust)
                }
            }
        }
    }

    private fun distanceSq(a: WaypointNode, b: WaypointNode): Double {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return dx * dx + dy * dy + dz * dz
    }

    private fun distance(a: WaypointNode, b: WaypointNode): Double = sqrt(distanceSq(a, b))
}
