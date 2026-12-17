package com.northcity.dialog.phone

import com.northcity.dialog.npc.WaypointGraph
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

data class ComputedGpsPath(
    val points: List<Location>,
    val totalDistance: Double,
    val usedRoadGraph: Boolean
)

data class TurnGuidance(
    val arrow: String,
    val instruction: String,
    val distanceToTurn: Int,
    val remainingTotal: Int
)

object SmartGpsRouter {
    private data class GridPos(val x: Int, val y: Int, val z: Int)

    private data class AStarNode(
        val pos: GridPos,
        val g: Double,
        val f: Double
    )

    private val DIRS = arrayOf(
        intArrayOf(1, 0),
        intArrayOf(-1, 0),
        intArrayOf(0, 1),
        intArrayOf(0, -1),
        intArrayOf(1, 1),
        intArrayOf(1, -1),
        intArrayOf(-1, 1),
        intArrayOf(-1, -1)
    )

    /**
     * Computes a realistic walkable route from `start` to `goal`:
     * 1. Uses the city's connected street `WaypointGraph` for macro routing when available.
     * 2. Runs real 3D obstacle-avoiding, road-preferring A* over terrain for every segment
     *    so the GPS follows roads/sidewalks and cleanly dodges buildings, walls, fences, trees & water!
     */
    fun computeRoute(start: Location, goal: Location): ComputedGpsPath {
        val world = start.world ?: return ComputedGpsPath(listOf(goal.clone()), 0.0, false)
        if (goal.world != world) return ComputedGpsPath(listOf(goal.clone()), 0.0, false)

        val directDist = start.distance(goal)
        if (directDist <= 5.0) {
            return ComputedGpsPath(listOf(goal.clone()), directDist, false)
        }

        // Tier 1: Macro Street Graph routing if admin placed street nodes in the city
        val sNode = if (directDist > 26.0) WaypointGraph.nearestNode(start, 90.0) else null
        val eNode = if (directDist > 26.0) WaypointGraph.nearestNode(goal, 90.0) else null

        if (sNode != null && eNode != null && sNode.id != eNode.id) {
            val nodeIds = WaypointGraph.findShortestPath(sNode.id, eNode.id)
            // Only use macro graph if nodes are actually connected (not an unconnected 2-node fallback far apart)
            val graphConnected = nodeIds.size >= 2 && (nodeIds.size > 2 || eNode.id in sNode.neighbors)
            if (graphConnected) {
                val anchors = mutableListOf<Location>()
                anchors.add(start.clone())
                for (nid in nodeIds) {
                    WaypointGraph.get(nid)?.toLocation()?.let { loc ->
                        if (anchors.last().distanceSquared(loc) > 9.0) anchors.add(loc)
                    }
                }
                if (anchors.last().distanceSquared(goal) > 4.0) anchors.add(goal.clone())

                val fullPoints = mutableListOf<Location>()
                for (i in 0 until anchors.size - 1) {
                    val segA = anchors[i]
                    val segB = anchors[i + 1]
                    val segPath = runTerrainAStar(world, segA, segB, maxExpansions = 950)
                    for (pt in segPath) {
                        if (fullPoints.isEmpty() || fullPoints.last().distanceSquared(pt) > 1.2) {
                            fullPoints.add(pt)
                        }
                    }
                }
                if (fullPoints.isNotEmpty()) {
                    val total = computeTotalDistance(start, fullPoints)
                    return ComputedGpsPath(fullPoints, total, usedRoadGraph = true)
                }
            }
        }

        // Tier 2: Direct Road-Aware Terrain A* (works even without any WaypointGraph nodes!)
        val rawPath = runTerrainAStar(world, start, goal, maxExpansions = 2200)
        val total = computeTotalDistance(start, rawPath)
        return ComputedGpsPath(rawPath, total, usedRoadGraph = false)
    }

    private fun runTerrainAStar(world: World, start: Location, goal: Location, maxExpansions: Int): List<Location> {
        val horizDist = hypot2d(start.x - goal.x, start.z - goal.z)
        // Use 2-block stride for long spans (> 65m) to cover large cities effortlessly with tiny CPU cost
        val stride = when {
            horizDist > 120.0 -> 3
            horizDist > 60.0 -> 2
            else -> 1
        }

        val sx = alignToStride(floor(start.x).toInt(), stride)
        val sz = alignToStride(floor(start.z).toInt(), stride)
        val sy = resolveWalkableY(world, sx, floor(start.y).toInt(), sz) ?: floor(start.y).toInt()

        val gx = alignToStride(floor(goal.x).toInt(), stride)
        val gz = alignToStride(floor(goal.z).toInt(), stride)
        val gy = resolveWalkableY(world, gx, floor(goal.y).toInt(), gz) ?: floor(goal.y).toInt()

        val startPos = GridPos(sx, sy, sz)
        val goalPos = GridPos(gx, gy, gz)
        if (startPos.x == goalPos.x && startPos.z == goalPos.z) {
            return listOf(goal.clone())
        }

        val open = PriorityQueue<AStarNode>(compareBy { it.f })
        val gScore = HashMap<Long, Double>(512)
        val cameFrom = HashMap<Long, GridPos>(512)
        val closed = HashSet<Long>(512)

        val startKey = packKey(sx, sz)
        gScore[startKey] = 0.0
        open.add(AStarNode(startPos, 0.0, heuristic(sx, sz, gx, gz)))

        var bestPos = startPos
        var bestH = heuristic(sx, sz, gx, gz)
        var expansions = 0
        val goalReachSq = (stride * 1.6) * (stride * 1.6)

        while (open.isNotEmpty() && expansions < maxExpansions) {
            val current = open.poll()
            val cur = current.pos
            val cKey = packKey(cur.x, cur.z)
            if (!closed.add(cKey)) continue
            expansions++

            val dGoalSq = ((cur.x - gx).toDouble() * (cur.x - gx) + (cur.z - gz).toDouble() * (cur.z - gz))
            if (dGoalSq <= goalReachSq) {
                bestPos = cur
                break
            }

            val curH = heuristic(cur.x, cur.z, gx, gz)
            if (curH < bestH) {
                bestH = curH
                bestPos = cur
            }

            for (d in DIRS) {
                val dx = d[0]
                val dz = d[1]
                val nx = cur.x + dx * stride
                val nz = cur.z + dz * stride
                val nKey = packKey(nx, nz)
                if (nKey in closed) continue
                if (!world.isChunkLoaded(nx shr 4, nz shr 4)) continue

                // Prevent diagonal corner-cutting through building corners or walls!
                if (dx != 0 && dz != 0) {
                    val sideA = resolveWalkableY(world, cur.x + dx * stride, cur.y, cur.z)
                    val sideB = resolveWalkableY(world, cur.x, cur.y, cur.z + dz * stride)
                    if (sideA == null || sideB == null) continue
                }

                // For stride > 1, also check the midpoint block so thin 1-block walls/fences are NEVER jumped through!
                if (stride >= 2) {
                    val mx = cur.x + dx * (stride / 2)
                    val mz = cur.z + dz * (stride / 2)
                    if (resolveWalkableY(world, mx, cur.y, mz) == null) continue
                }

                val ny = resolveWalkableY(world, nx, cur.y, nz) ?: continue
                val stepLen = if (dx != 0 && dz != 0) 1.4142 * stride else 1.0 * stride
                val surfaceMult = surfaceCostMultiplier(world, nx, ny, nz)
                val climbPenalty = if (ny > cur.y) 0.35 * (ny - cur.y) else 0.0
                val tentativeG = current.g + (stepLen * surfaceMult) + climbPenalty

                val prevG = gScore[nKey]
                if (prevG == null || tentativeG < prevG) {
                    gScore[nKey] = tentativeG
                    cameFrom[nKey] = cur
                    val f = tentativeG + heuristic(nx, nz, gx, gz) * 0.92
                    open.add(AStarNode(GridPos(nx, ny, nz), tentativeG, f))
                }
            }
        }

        // Reconstruct path from bestPos back to startPos
        val raw = ArrayDeque<Location>()
        var trace: GridPos? = bestPos
        var guard = 0
        while (trace != null && guard < 1500) {
            raw.addFirst(Location(world, trace.x + 0.5, trace.y.toDouble(), trace.z + 0.5))
            val k = packKey(trace.x, trace.z)
            trace = if (k == startKey) null else cameFrom[k]
            guard++
        }

        val list = raw.toMutableList()
        if (list.isNotEmpty()) {
            // Drop start block itself so trail begins cleanly ahead of player
            if (list.size > 1) list.removeAt(0)
        }
        // Only append final goal if we actually got close or path is empty
        if (list.isEmpty() || list.last().distanceSquared(goal) <= (stride * 4.0) * (stride * 4.0)) {
            list.add(goal.clone())
        }
        return densifyAndSmooth(world, list)
    }

    /**
     * Keeps path corners sharp around obstacles while removing zig-zag staircase jitter on straight road stretches.
     */
    private fun densifyAndSmooth(world: World, pts: List<Location>): List<Location> {
        if (pts.size <= 2) return pts
        val out = mutableListOf<Location>()
        out.add(pts.first())
        var i = 0
        while (i < pts.size - 1) {
            var furthest = i + 1
            val maxLook = minOf(pts.size - 1, i + 5)
            for (j in maxLook downTo i + 2) {
                if (isStraightWalkable(world, pts[i], pts[j])) {
                    furthest = j
                    break
                }
            }
            out.add(pts[furthest])
            i = furthest
        }
        return out
    }

    private fun isStraightWalkable(world: World, a: Location, b: Location): Boolean {
        val dist = hypot2d(b.x - a.x, b.z - a.z)
        if (dist > 14.0) return false
        val steps = max(2, (dist * 1.4).toInt())
        var lastY = floor(a.y).toInt()
        for (s in 1 until steps) {
            val t = s.toDouble() / steps.toDouble()
            val x = floor(a.x + (b.x - a.x) * t).toInt()
            val z = floor(a.z + (b.z - a.z) * t).toInt()
            val wy = resolveWalkableY(world, x, lastY, z) ?: return false
            if (abs(wy - lastY) > 1) return false
            lastY = wy
        }
        return true
    }

    /**
     * Checks if block column (x, z) near `refY` is a safe walkable position for a player
     * (solid non-hazardous floor + 2 clear non-liquid blocks for feet & head).
     */
    fun resolveWalkableY(world: World, x: Int, refY: Int, z: Int): Int? {
        val minY = world.minHeight + 1
        val maxY = world.maxHeight - 2
        for (dy in intArrayOf(0, 1, -1, -2)) {
            val y = refY + dy
            if (y !in minY..maxY) continue
            val floorBlock = world.getBlockAt(x, y - 1, z)
            val feetBlock = world.getBlockAt(x, y, z)
            val headBlock = world.getBlockAt(x, y + 1, z)
            if (isWalkableFloor(floorBlock.type) && isPassableForPlayer(feetBlock.type, feetBlock.isPassable, feetBlock.isLiquid) && isPassableForPlayer(headBlock.type, headBlock.isPassable, headBlock.isLiquid)) {
                return y
            }
        }
        return null
    }

    private fun isWalkableFloor(mat: Material): Boolean {
        if (!mat.isSolid || mat == Material.AIR || mat == Material.BARRIER) return false
        val n = mat.name
        if (n.contains("FENCE") || n.contains("WALL") || n.contains("GATE") ||
            n.contains("LEAVES") || n.contains("LAVA") || n.contains("WATER") ||
            n.contains("MAGMA") || n.contains("CACTUS") || n.contains("FIRE") ||
            n.contains("CAMPFIRE") || n.contains("PANE") || n.contains("IRON_BARS") ||
            n.contains("DOOR") || n.contains("TRAPDOOR") || n.contains("CHAIN")
        ) return false
        return true
    }

    private fun isPassableForPlayer(mat: Material, bukkitPassable: Boolean, isLiquid: Boolean): Boolean {
        if (isLiquid) return false
        val n = mat.name
        if (n.contains("LAVA") || n.contains("WATER") || n.contains("FIRE") ||
            n.contains("CAMPFIRE") || n.contains("CACTUS") || n.contains("SWEET_BERRY") ||
            n.contains("COBWEB") || n.contains("FENCE") || n.contains("WALL") ||
            n.contains("PANE") || n.contains("IRON_BARS")
        ) return false
        if (bukkitPassable) return true
        // Allow walking through doors/gates (costed slightly higher so street routes win)
        if (n.contains("DOOR") || n.contains("CARPET") || n.contains("PRESSURE_PLATE") || n.contains("BUTTON")) return true
        return false
    }

    /**
     * Road-Aware Cost Model:
     * - City roads / asphalt / concrete / stone / brick / path / stairs / slabs = 0.62 (strongly preferred!)
     * - Sidewalk / wood / terracotta / quartz = 0.90
     * - Grass / dirt / leaves / lawns = 1.55 (penalized so GPS stays on real streets!)
     * - Doors = 1.35
     */
    private fun surfaceCostMultiplier(world: World, x: Int, y: Int, z: Int): Double {
        val feetMat = world.getBlockAt(x, y, z).type
        if (feetMat.name.contains("DOOR")) return 1.35

        val floorName = world.getBlockAt(x, y - 1, z).type.name
        return when {
            floorName.contains("CONCRETE") || floorName.contains("STONE") || floorName.contains("DEEPSLATE") ||
                floorName.contains("ANDESITE") || floorName.contains("BASALT") || floorName.contains("BLACKSTONE") ||
                floorName.contains("BRICK") || floorName.contains("GRAVEL") || floorName.contains("DIRT_PATH") ||
                floorName.contains("SLAB") || floorName.contains("STAIRS") || floorName.contains("TERRACOTTA") ||
                floorName.contains("QUARTZ") || floorName.contains("POLISHED") || floorName.contains("WOOL") -> 0.62
            floorName.contains("PLANKS") || floorName.contains("SANDSTONE") || floorName.contains("SAND") -> 0.95
            floorName.contains("GRASS") || floorName.contains("DIRT") || floorName.contains("PODZOL") ||
                floorName.contains("MYCELIUM") || floorName.contains("FARMLAND") || floorName.contains("MOSS") -> 1.55
            else -> 1.15
        }
    }

    /**
     * Computes live Turn-by-Turn instruction relative to the player's current facing yaw & upcoming route corners!
     */
    fun computeTurnGuidance(playerLoc: Location, waypoints: List<Location>, currentIndex: Int, finalGoal: Location): TurnGuidance {
        if (waypoints.isEmpty() || currentIndex >= waypoints.size) {
            val d = hypot2d(finalGoal.x - playerLoc.x, finalGoal.z - playerLoc.z).toInt()
            return TurnGuidance("⬆", "Straight", d, d)
        }

        // Total remaining distance along actual road waypoints
        var rem = hypot2d(waypoints[currentIndex].x - playerLoc.x, waypoints[currentIndex].z - playerLoc.z)
        for (i in currentIndex until waypoints.size - 1) {
            rem += hypot2d(waypoints[i + 1].x - waypoints[i].x, waypoints[i + 1].z - waypoints[i].z)
        }

        // Look ahead ~5-12 blocks along the path for immediate heading vector
        val targetPt = waypoints.getOrNull(minOf(currentIndex + 1, waypoints.lastIndex)) ?: waypoints[currentIndex]
        val dx = targetPt.x - playerLoc.x
        val dz = targetPt.z - playerLoc.z
        val targetYaw = Math.toDegrees(atan2(-dx, dz))
        val playerYaw = playerLoc.yaw.toDouble()
        var rel = ((targetYaw - playerYaw) % 360.0 + 540.0) % 360.0 - 180.0 // [-180, 180]

        // Check if there is a sharper turn coming up within the next few waypoints
        var turnDist = hypot2d(waypoints[currentIndex].x - playerLoc.x, waypoints[currentIndex].z - playerLoc.z)
        if (abs(rel) < 30.0 && currentIndex + 2 < waypoints.size) {
            val p0 = waypoints[currentIndex]
            val p1 = waypoints[currentIndex + 1]
            val p2 = waypoints[currentIndex + 2]
            val yaw1 = Math.toDegrees(atan2(-(p1.x - p0.x), p1.z - p0.z))
            val yaw2 = Math.toDegrees(atan2(-(p2.x - p1.x), p2.z - p1.z))
            val bend = ((yaw2 - yaw1) % 360.0 + 540.0) % 360.0 - 180.0
            if (abs(bend) >= 42.0) {
                rel = bend
                turnDist += hypot2d(p1.x - p0.x, p1.z - p0.z)
            }
        }

        val (arrow, instr) = when {
            abs(rel) <= 22.0 -> "⬆" to "Straight"
            rel in 22.0..60.0 -> "⬈" to "Bear Right"
            rel in 60.0..135.0 -> "↱" to "Turn Right"
            rel in -60.0..-22.0 -> "⬉" to "Bear Left"
            rel in -135.0..-60.0 -> "↰" to "Turn Left"
            else -> "⤾" to "Turn Around"
        }
        return TurnGuidance(arrow, instr, turnDist.toInt().coerceAtLeast(1), rem.toInt().coerceAtLeast(1))
    }

    private fun computeTotalDistance(start: Location, pts: List<Location>): Double {
        if (pts.isEmpty()) return 0.0
        var sum = hypot2d(pts[0].x - start.x, pts[0].z - start.z)
        for (i in 0 until pts.size - 1) {
            sum += hypot2d(pts[i + 1].x - pts[i].x, pts[i + 1].z - pts[i].z)
        }
        return sum
    }

    private fun alignToStride(v: Int, stride: Int): Int =
        if (stride <= 1) v else Math.floorDiv(v, stride) * stride

    private fun packKey(x: Int, z: Int): Long =
        (x.toLong() shl 32) xor (z.toLong() and 0xFFFFFFFFL)

    private fun heuristic(x1: Int, z1: Int, x2: Int, z2: Int): Double =
        hypot2d((x2 - x1).toDouble(), (z2 - z1).toDouble()) * 0.62

    private fun hypot2d(dx: Double, dz: Double): Double = sqrt(dx * dx + dz * dz)
}
