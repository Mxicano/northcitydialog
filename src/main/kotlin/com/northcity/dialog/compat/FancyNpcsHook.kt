package com.northcity.dialog.compat

import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.gameplay.IntroManager
import com.northcity.dialog.npc.NpcAmbientAiManager
import com.northcity.dialog.npc.NpcLifeManager
import com.northcity.dialog.npc.NpcVoiceManager
import com.northcity.dialog.npc.NpcVoiceType
import com.northcity.dialog.phone.AerialMapManager
import com.northcity.dialog.phone.CustomerOrderManager
import com.northcity.dialog.phone.SupplierManager
import com.northcity.dialog.police.PoliceWantedManager
import com.northcity.dialog.police.WantedPhase
import com.northcity.dialog.sales.DealerManager
import com.northcity.dialog.sales.StreetSaleManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.DialogSession
import com.northcity.dialog.shop.ShopManager
import com.northcity.dialog.steal.StealManager
import com.northcity.dialog.util.SafeStorage
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.FluidCollisionMode
import org.bukkit.Location
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.plugin.EventExecutor
import org.bukkit.plugin.Plugin
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.atan2
import kotlin.math.sqrt

enum class ManagedNpcRole {
    SHOP,
    DEALER,
    CUSTOMER,
    ORDER_MEETUP,
    SUPPLIER_MEETUP,
    LIFE_NPC,
    CITIZEN,
    COP,
    BACKUP_COP,
    LANDLORD
}

data class ManagedFancyNpc(
    val key: String,
    val entityUuid: UUID,
    val role: ManagedNpcRole,
    val refId: String,
    var displayName: String,
    var miniMessageName: String,
    var jobId: String,
    var location: Location,
    var skin: String,
    val stealable: Boolean,
    val turnToPlayer: Boolean,
    var health: Double = 20.0,
    var disarmedUntilDay: Long = 0L,
    var fancyNpcObj: Any? = null,
    val privateOwnerUuid: UUID? = null,
    val hiddenFromPlayers: MutableSet<UUID> = ConcurrentHashMap.newKeySet()
) {
    fun isCopRole(): Boolean = role == ManagedNpcRole.COP || role == ManagedNpcRole.BACKUP_COP || jobId.equals("cop", ignoreCase = true)
    fun eyeLocation(): Location = location.clone().add(0.0, 1.62, 0.0)
}

data class StealableFancyTarget(
    val key: String,
    val uuid: UUID,
    val displayName: String,
    val jobId: String,
    val isCop: Boolean,
    val profileId: String?,
    val location: Location
)

object FancyNpcsHook : Listener {
    private val managedNpcs = ConcurrentHashMap<String, ManagedFancyNpc>() // lowercase key -> npc
    private val managedByUuid = ConcurrentHashMap<UUID, String>() // entityUuid -> lowercase key
    private val customerLinks = ConcurrentHashMap<String, String>()
    private val citizenSaleLinks = ConcurrentHashMap<String, String>()
    private val readyCallbacks = CopyOnWriteArrayList<() -> Unit>()

    private lateinit var plugin: Plugin
    private lateinit var linksFile: File
    private var visibilityTask: org.bukkit.scheduler.BukkitTask? = null

    @Volatile
    private var registered = false

    @Volatile
    private var hookedEvent = false

    @Volatile
    private var npcsLoaded = false

    fun isAvailable(): Boolean =
        Bukkit.getPluginManager().getPlugin("FancyNpcs") != null

    fun isEventHooked(): Boolean = hookedEvent
    fun isReady(): Boolean = npcsLoaded && isAvailable()

    fun onReady(callback: () -> Unit) {
        if (npcsLoaded) {
            Bukkit.getScheduler().runTask(plugin, Runnable { callback() })
        } else {
            readyCallbacks.add(callback)
        }
    }

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.linksFile = File(plugin.dataFolder, "fancy_npcs_links.yml")
        loadLinks()
        com.northcity.dialog.npc.CityRosterBatch1.extractSkinsToFancyNpcs(plugin)

        if (!isAvailable()) {
            plugin.logger.warning("[FancyNpcsHook] FancyNpcs plugin is NOT installed! Install FancyNpcs so all North City NPCs can spawn with human skins.")
            return
        }

        // 1. Hook NpcInteractEvent via reflection (zero hard dependency!)
        hookedEvent = runCatching {
            @Suppress("UNCHECKED_CAST")
            val eventClass = Class.forName("de.oliver.fancynpcs.api.events.NpcInteractEvent") as Class<out Event>
            val executor = EventExecutor { _, event ->
                if (eventClass.isInstance(event)) {
                    handleFancyInteractEvent(event)
                }
            }
            Bukkit.getPluginManager().registerEvent(
                eventClass,
                this,
                EventPriority.NORMAL,
                executor,
                plugin,
                true
            )
            true
        }.onFailure { ex ->
            plugin.logger.warning("[FancyNpcsHook] Could not hook NpcInteractEvent: ${ex.message}")
        }.getOrDefault(false)

        // 2. Hook NpcsLoadedEvent so all NorthCity FancyNpcs spawn right after FancyNpcs finishes booting!
        runCatching {
            @Suppress("UNCHECKED_CAST")
            val loadedClass = Class.forName("de.oliver.fancynpcs.api.events.NpcsLoadedEvent") as Class<out Event>
            val exec = EventExecutor { _, event ->
                if (loadedClass.isInstance(event)) {
                    markReadyAndFlush()
                }
            }
            Bukkit.getPluginManager().registerEvent(
                loadedClass,
                this,
                EventPriority.MONITOR,
                exec,
                plugin,
                true
            )
        }

        // 3. Fallback safety timer (11 seconds) in case NpcsLoadedEvent already fired before our plugin enabled
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            if (!npcsLoaded) markReadyAndFlush()
        }, 220L)

        // 4. Per-player visibility enforcer (keeps isolated private order NPCs visible ONLY to their owner!)
        visibilityTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            enforcePerPlayerVisibility()
        }, 10L, 10L)

        plugin.logger.info("[FancyNpcsHook] FancyNpcs Engine active! (eventHook=$hookedEvent, customerLinks=${customerLinks.size}, citizenLinks=${citizenSaleLinks.size})")
    }

    private fun markReadyAndFlush() {
        if (npcsLoaded) return
        npcsLoaded = true
        // Materialize any managed NPCs that were created before FancyNpcs finished loading
        for (rec in managedNpcs.values.toList()) {
            if (rec.fancyNpcObj == null) {
                materializeFancyNpc(rec)
            }
        }
        val cbs = readyCallbacks.toList()
        readyCallbacks.clear()
        for (cb in cbs) {
            runCatching { cb() }
        }
        plugin.logger.info("[FancyNpcsHook] FancyNpcs ready — spawned ${managedNpcs.size} managed North City NPC(s) with zero Villagers!")
    }

    fun shutdown() {
        visibilityTask?.cancel()
        visibilityTask = null
        saveLinks()
        for (key in managedNpcs.keys.toList()) {
            removeManagedNpc(key)
        }
        managedNpcs.clear()
        managedByUuid.clear()
        readyCallbacks.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
            hookedEvent = false
            npcsLoaded = false
        }
        customerLinks.clear()
        citizenSaleLinks.clear()
    }

    // ==========================================================
    // 1. Core FancyNpcs Java API Reflection Engine (Create / Move / Rotate / Remove)
    // ==========================================================
    fun deterministicUuid(seed: String): UUID =
        UUID.nameUUIDFromBytes("northcity_fancynpc:${seed.lowercase()}".toByteArray(StandardCharsets.UTF_8))

    fun defaultSkinFor(role: ManagedNpcRole, jobId: String): String {
        // Leave empty by default so FancyNpcs renders standard Steve/Alex skin natively
        // without triggering Mojang UUIDFetcher 404 lookups on legacy MHF_* names.
        // Admins can set any real Minecraft username or PNG URL in `skin:` per NPC/Customer/Shop/Dealer!
        return ""
    }

    fun spawnManagedNpc(
        key: String,
        role: ManagedNpcRole,
        refId: String,
        displayName: String,
        miniMessageName: String,
        jobId: String,
        location: Location,
        skin: String = "",
        stealable: Boolean = false,
        turnToPlayer: Boolean = false,
        fixedUuid: UUID? = null,
        privateOwnerUuid: UUID? = null
    ): ManagedFancyNpc {
        val normKey = key.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "_")
        // Clean any old instance with same key first
        if (managedNpcs.containsKey(normKey)) {
            removeManagedNpc(normKey)
        }

        val uid = fixedUuid ?: deterministicUuid(normKey)
        val chosenSkin = skin.ifBlank { defaultSkinFor(role, jobId) }
        val rec = ManagedFancyNpc(
            key = normKey,
            entityUuid = uid,
            role = role,
            refId = refId,
            displayName = displayName,
            miniMessageName = miniMessageName,
            jobId = jobId.lowercase(),
            location = location.clone(),
            skin = chosenSkin,
            stealable = stealable,
            turnToPlayer = turnToPlayer,
            privateOwnerUuid = privateOwnerUuid
        )
        managedNpcs[normKey] = rec
        managedByUuid[uid] = normKey

        if (isAvailable() && npcsLoaded) {
            materializeFancyNpc(rec)
        }
        return rec
    }

    private fun materializeFancyNpc(rec: ManagedFancyNpc): Boolean {
        if (!isAvailable()) return false
        return runCatching {
            // ALWAYS invoke through public FancyNpcs API interfaces — NEVER concrete impl / synthetic $$Lambda classes!
            val pluginIface = Class.forName("de.oliver.fancynpcs.api.FancyNpcsPlugin")
            val managerIface = Class.forName("de.oliver.fancynpcs.api.NpcManager")
            val npcIface = Class.forName("de.oliver.fancynpcs.api.Npc")
            val npcDataClass = Class.forName("de.oliver.fancynpcs.api.NpcData")

            val fancyPlugin = pluginIface.getMethod("get").invoke(null) ?: return false
            val npcManager = pluginIface.getMethod("getNpcManager").invoke(fancyPlugin) ?: return false

            // Remove any stale FancyNpc with the exact same name before re-registering
            val existing = runCatching {
                managerIface.getMethod("getNpc", String::class.java).invoke(npcManager, rec.key)
            }.getOrNull()
            if (existing != null) {
                runCatching { managerIface.getMethod("removeNpc", npcIface).invoke(npcManager, existing) }
                runCatching { npcIface.getMethod("removeForAll").invoke(existing) }
            }

            val ctor = npcDataClass.getConstructor(String::class.java, UUID::class.java, Location::class.java)
            val data = ctor.newInstance(rec.key, UUID(0L, 0L), rec.location.clone())

            runCatching { npcDataClass.getMethod("setDisplayName", String::class.java).invoke(data, rec.miniMessageName) }
            val skinClean = rec.skin.trim()
            if (skinClean.isNotBlank() && !skinClean.equals("MHF_Steve", ignoreCase = true) && !skinClean.equals("MHF_Alex", ignoreCase = true)) {
                runCatching { npcDataClass.getMethod("setSkin", String::class.java).invoke(data, skinClean) }
            }
            runCatching { npcDataClass.getMethod("setTurnToPlayer", Boolean::class.javaPrimitiveType).invoke(data, rec.turnToPlayer) }
            runCatching { npcDataClass.getMethod("setShowInTab", Boolean::class.javaPrimitiveType).invoke(data, false) }

            val adapter = pluginIface.getMethod("getNpcAdapter").invoke(fancyPlugin) ?: return false
            @Suppress("UNCHECKED_CAST")
            val npcObj = when (adapter) {
                is java.util.function.Function<*, *> -> (adapter as java.util.function.Function<Any, Any>).apply(data)
                else -> java.util.function.Function::class.java.getMethod("apply", Any::class.java).invoke(adapter, data)
            } ?: return false

            // Prevent FancyNpcs from saving NorthCity's dynamic managed NPCs into FancyNpcs/npcs.yml
            runCatching { npcIface.getMethod("setSaveToFile", Boolean::class.javaPrimitiveType).invoke(npcObj, false) }

            if (rec.privateOwnerUuid != null) {
                trySetManualVisibility(npcDataClass, data)
            }

            managerIface.getMethod("registerNpc", npcIface).invoke(npcManager, npcObj)
            npcIface.getMethod("create").invoke(npcObj)

            if (rec.privateOwnerUuid != null) {
                val owner = Bukkit.getPlayer(rec.privateOwnerUuid)
                if (owner != null && owner.isOnline) {
                    invokePerPlayerNpc(npcIface, npcObj, "spawn", owner)
                }
                for (other in Bukkit.getOnlinePlayers()) {
                    if (other.uniqueId != rec.privateOwnerUuid) {
                        invokePerPlayerNpc(npcIface, npcObj, "remove", other)
                    }
                }
            } else {
                npcIface.getMethod("spawnForAll").invoke(npcObj)
                for (hidUid in rec.hiddenFromPlayers) {
                    Bukkit.getPlayer(hidUid)?.let { invokePerPlayerNpc(npcIface, npcObj, "remove", it) }
                }
            }

            rec.fancyNpcObj = npcObj
            true
        }.onFailure { ex ->
            plugin.logger.warning("[FancyNpcsHook] Failed to materialize FancyNpc '${rec.key}': ${ex.message}")
        }.getOrDefault(false)
    }

    private fun trySetManualVisibility(npcDataClass: Class<*>, data: Any) {
        runCatching {
            val visClass = Class.forName("de.oliver.fancynpcs.api.data.property.NpcVisibility")
            val manualField = visClass.getField("MANUAL").get(null)
            npcDataClass.getMethod("setVisibility", visClass).invoke(data, manualField)
        }
    }

    private fun invokePerPlayerNpc(npcIface: Class<*>, npcObj: Any, methodName: String, player: Player): Boolean {
        return runCatching {
            npcIface.getMethod(methodName, Player::class.java).invoke(npcObj, player)
            true
        }.getOrDefault(false)
    }

    fun hideNpcForPlayer(key: String, player: Player) {
        val rec = managedNpcs[key.trim().lowercase()] ?: return
        rec.hiddenFromPlayers.add(player.uniqueId)
        val npcObj = rec.fancyNpcObj ?: return
        runCatching {
            val npcIface = Class.forName("de.oliver.fancynpcs.api.Npc")
            invokePerPlayerNpc(npcIface, npcObj, "remove", player)
        }
    }

    fun showNpcForPlayer(key: String, player: Player) {
        val rec = managedNpcs[key.trim().lowercase()] ?: return
        rec.hiddenFromPlayers.remove(player.uniqueId)
        val npcObj = rec.fancyNpcObj ?: return
        runCatching {
            val npcIface = Class.forName("de.oliver.fancynpcs.api.Npc")
            invokePerPlayerNpc(npcIface, npcObj, "spawn", player)
        }
    }

    fun clearAllHiddenForPlayer(playerUuid: UUID) {
        val p = Bukkit.getPlayer(playerUuid)
        for (rec in managedNpcs.values) {
            if (rec.hiddenFromPlayers.remove(playerUuid) && p != null && p.isOnline) {
                rec.fancyNpcObj?.let { npcObj ->
                    runCatching {
                        val npcIface = Class.forName("de.oliver.fancynpcs.api.Npc")
                        invokePerPlayerNpc(npcIface, npcObj, "spawn", p)
                    }
                }
            }
        }
    }

    private fun enforcePerPlayerVisibility() {
        if (!isAvailable() || !npcsLoaded) return
        val npcIface = runCatching { Class.forName("de.oliver.fancynpcs.api.Npc") }.getOrNull() ?: return
        val online = Bukkit.getOnlinePlayers()
        if (online.isEmpty()) return

        for (rec in managedNpcs.values) {
            val npcObj = rec.fancyNpcObj ?: continue
            val ownerUid = rec.privateOwnerUuid
            if (ownerUid != null) {
                for (p in online) {
                    if (p.uniqueId != ownerUid) {
                        invokePerPlayerNpc(npcIface, npcObj, "remove", p)
                    }
                }
            } else if (rec.hiddenFromPlayers.isNotEmpty()) {
                for (hidUid in rec.hiddenFromPlayers) {
                    val p = Bukkit.getPlayer(hidUid) ?: continue
                    if (p.isOnline) {
                        invokePerPlayerNpc(npcIface, npcObj, "remove", p)
                    }
                }
            }
        }
    }

    fun moveManagedNpc(key: String, newLoc: Location) {
        val rec = managedNpcs[key.lowercase()] ?: return
        rec.location = newLoc.clone()
        val npcObj = rec.fancyNpcObj ?: return
        runCatching {
            val npcIface = Class.forName("de.oliver.fancynpcs.api.Npc")
            val npcDataClass = Class.forName("de.oliver.fancynpcs.api.NpcData")
            val data = npcIface.getMethod("getData").invoke(npcObj) ?: return
            npcDataClass.getMethod("setLocation", Location::class.java).invoke(data, newLoc.clone())

            val ownerUid = rec.privateOwnerUuid
            if (ownerUid != null) {
                val owner = Bukkit.getPlayer(ownerUid)
                if (owner != null && owner.isOnline) {
                    val moved = runCatching {
                        npcIface.getMethod("move", Player::class.java, Boolean::class.javaPrimitiveType).invoke(npcObj, owner, false)
                        true
                    }.getOrDefault(false) || invokePerPlayerNpc(npcIface, npcObj, "move", owner)
                    if (!moved) {
                        invokePerPlayerNpc(npcIface, npcObj, "update", owner)
                    }
                }
                return
            }

            val moved = runCatching {
                npcIface.getMethod("moveForAll").invoke(npcObj)
                true
            }.getOrDefault(false)
            if (!moved) {
                runCatching { npcIface.getMethod("updateForAll").invoke(npcObj) }
            }
            if (rec.hiddenFromPlayers.isNotEmpty()) {
                for (hidUid in rec.hiddenFromPlayers) {
                    Bukkit.getPlayer(hidUid)?.let { invokePerPlayerNpc(npcIface, npcObj, "remove", it) }
                }
            }
        }
    }

    fun faceTowards(key: String, target: Location) {
        val rec = managedNpcs[key.lowercase()] ?: return
        val loc = rec.location.clone()
        val dx = target.x - loc.x
        val dz = target.z - loc.z
        val dy = target.y - loc.y
        val horiz = sqrt(dx * dx + dz * dz).coerceAtLeast(0.001)
        loc.yaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
        loc.pitch = (-Math.toDegrees(atan2(dy, horiz))).toFloat().coerceIn(-45f, 45f)
        moveManagedNpc(key, loc)
    }

    /**
     * Smooth walkable ground-following step for FancyNpcs (patrols, police chases, knife chases, homeless approach).
     */
    fun stepMoveTowards(key: String, target: Location, speedBlocks: Double): Location? {
        val rec = managedNpcs[key.lowercase()] ?: return null
        val cur = rec.location
        if (cur.world != target.world) return null
        val dx = target.x - cur.x
        val dz = target.z - cur.z
        val dist = sqrt(dx * dx + dz * dz)
        if (dist < 0.05) return cur

        val step = minOf(speedBlocks, dist)
        val nx = cur.x + (dx / dist) * step
        val nz = cur.z + (dz / dist) * step
        val world = cur.world
        val bx = kotlin.math.floor(nx).toInt()
        val bz = kotlin.math.floor(nz).toInt()

        // Find nearest walkable Y within [-2, +1] blocks of current Y
        var ny = cur.y
        val baseY = kotlin.math.floor(cur.y).toInt()
        var found = false
        for (dy in listOf(0, 1, -1, -2)) {
            val candY = baseY + dy
            val below = world.getBlockAt(bx, candY - 1, bz)
            val feet = world.getBlockAt(bx, candY, bz)
            val head = world.getBlockAt(bx, candY + 1, bz)
            if (!below.isPassable && feet.isPassable && head.isPassable) {
                ny = candY.toDouble()
                found = true
                break
            }
        }
        if (!found) {
            // Try stepping directly if path slightly blocked, else just rotate toward target
            faceTowards(key, target)
            return rec.location
        }

        val yaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
        val nextLoc = Location(world, nx, ny, nz, yaw, 0f)
        moveManagedNpc(key, nextLoc)
        return nextLoc
    }

    fun hasLineOfSight(fromLoc: Location, target: Player): Boolean {
        if (fromLoc.world != target.world) return false
        val start = fromLoc.clone().add(0.0, 1.62, 0.0)
        val end = target.eyeLocation
        val vec = end.toVector().subtract(start.toVector())
        val dist = vec.length()
        if (dist < 0.5) return true
        val ray = fromLoc.world.rayTraceBlocks(start, vec.normalize(), dist, FluidCollisionMode.NEVER, true)
        return ray == null || ray.hitBlock == null
    }

    fun removeManagedNpc(key: String): Boolean {
        val normKey = key.trim().lowercase()
        val rec = managedNpcs.remove(normKey) ?: return false
        managedByUuid.remove(rec.entityUuid)
        val npcObj = rec.fancyNpcObj
        rec.fancyNpcObj = null
        if (npcObj != null && isAvailable()) {
            runCatching {
                val pluginIface = Class.forName("de.oliver.fancynpcs.api.FancyNpcsPlugin")
                val managerIface = Class.forName("de.oliver.fancynpcs.api.NpcManager")
                val npcIface = Class.forName("de.oliver.fancynpcs.api.Npc")
                val fancyPlugin = pluginIface.getMethod("get").invoke(null)
                val npcManager = pluginIface.getMethod("getNpcManager").invoke(fancyPlugin)
                managerIface.getMethod("removeNpc", npcIface).invoke(npcManager, npcObj)
                npcIface.getMethod("removeForAll").invoke(npcObj)
            }
        }
        return true
    }

    fun removeManagedNpcByUuid(uuid: UUID): Boolean {
        val key = managedByUuid[uuid] ?: return false
        return removeManagedNpc(key)
    }

    fun getManagedByKey(key: String?): ManagedFancyNpc? =
        if (key.isNullOrBlank()) null else managedNpcs[key.trim().lowercase()]

    fun getManagedByUuid(uuid: UUID): ManagedFancyNpc? =
        managedByUuid[uuid]?.let { managedNpcs[it] }

    fun allManagedNpcs(): List<ManagedFancyNpc> = managedNpcs.values.toList()

    fun allManagedByRole(vararg roles: ManagedNpcRole): List<ManagedFancyNpc> {
        val set = roles.toSet()
        return managedNpcs.values.filter { it.role in set }
    }

    fun allStealableTargets(worldName: String): List<StealableFancyTarget> {
        val out = mutableListOf<StealableFancyTarget>()
        val seenKeys = HashSet<String>()

        // 1. All NorthCity-managed stealable FancyNpcs
        for (rec in managedNpcs.values) {
            if (!rec.stealable) continue
            if (!rec.location.world.name.equals(worldName, ignoreCase = true)) continue
            seenKeys.add(rec.key)
            out.add(
                StealableFancyTarget(
                    key = rec.key,
                    uuid = rec.entityUuid,
                    displayName = rec.displayName,
                    jobId = rec.jobId,
                    isCop = rec.isCopRole(),
                    profileId = if (rec.role == ManagedNpcRole.LIFE_NPC) rec.refId else null,
                    location = rec.location
                )
            )
        }

        // 2. Any manually-created FancyNpcs linked as customer/street citizen!
        if (isAvailable()) {
            runCatching {
                val pluginIface = Class.forName("de.oliver.fancynpcs.api.FancyNpcsPlugin")
                val managerIface = Class.forName("de.oliver.fancynpcs.api.NpcManager")
                val npcIface = Class.forName("de.oliver.fancynpcs.api.Npc")
                val npcDataClass = Class.forName("de.oliver.fancynpcs.api.NpcData")
                val fancyPlugin = pluginIface.getMethod("get").invoke(null) ?: return@runCatching
                val npcManager = pluginIface.getMethod("getNpcManager").invoke(fancyPlugin) ?: return@runCatching
                val allNpcs = managerIface.getMethod("getAllNpcs").invoke(npcManager) as? Collection<*> ?: return@runCatching
                for (npcObj in allNpcs) {
                    if (npcObj == null) continue
                    val data = npcIface.getMethod("getData").invoke(npcObj) ?: continue
                    val rawName = (npcDataClass.getMethod("getName").invoke(data) as? String)?.trim()?.lowercase() ?: continue
                    if (rawName in seenKeys) continue
                    // Only stealable if linked as customer/citizen or matches customers.yml (not random shop/dealer)
                    val isLinkedCust = customerLinks.containsKey(rawName) || CustomerOrderManager.getCustomer(rawName) != null
                    val isLinkedCit = citizenSaleLinks.containsKey(rawName) || rawName.startsWith("citizen_")
                    if (!isLinkedCust && !isLinkedCit) continue

                    val loc = data.javaClass.getMethod("getLocation").invoke(data) as? Location ?: continue
                    if (!loc.world.name.equals(worldName, ignoreCase = true)) continue
                    val rawDisp = data.javaClass.getMethod("getDisplayName").invoke(data) as? String
                    val disp = cleanDisplayName(rawDisp, rawName)
                    out.add(
                        StealableFancyTarget(
                            key = rawName,
                            uuid = deterministicUuid("manual:$rawName"),
                            displayName = disp,
                            jobId = "citizen",
                            isCop = false,
                            profileId = null,
                            location = loc
                        )
                    )
                }
            }
        }
        return out
    }

    // ==========================================================
    // 2. Manual Link Management & One-Command Human FancyNpc Spawners
    // ==========================================================
    fun linkCustomer(fancyNpcName: String, customerId: String): Boolean {
        val cust = CustomerOrderManager.getCustomer(customerId) ?: return false
        customerLinks[fancyNpcName.trim().lowercase()] = cust.id
        saveLinks()
        return true
    }

    fun unlinkCustomer(fancyNpcName: String): Boolean {
        val ok = customerLinks.remove(fancyNpcName.trim().lowercase()) != null
        if (ok) saveLinks()
        return ok
    }

    fun linkStreetCitizen(fancyNpcName: String, displayName: String? = null) {
        val key = fancyNpcName.trim().lowercase()
        val label = displayName?.takeIf { it.isNotBlank() } ?: fancyNpcName.trim()
        citizenSaleLinks[key] = label
        saveLinks()
    }

    fun unlinkStreetCitizen(fancyNpcName: String): Boolean {
        val ok = citizenSaleLinks.remove(fancyNpcName.trim().lowercase()) != null
        if (ok) saveLinks()
        return ok
    }

    fun allCustomerLinks(): Map<String, String> = customerLinks.toMap()
    fun allCitizenLinks(): Map<String, String> = citizenSaleLinks.toMap()

    fun spawnFancyCustomer(admin: Player, customerId: String, skinArg: String? = null): Boolean {
        if (!isAvailable()) {
            admin.sendMessage(Component.text("[FancyNpcs] FancyNpcs plugin is not installed on this server!", NamedTextColor.RED))
            return false
        }
        val rec = CustomerOrderManager.spawnCustomerNpc(admin.location, customerId, skinArg)
        return rec != null
    }

    fun spawnFancyStreetCitizen(admin: Player, rawNpcName: String, skinArg: String? = null, customDisplayName: String? = null): Boolean {
        if (!isAvailable()) {
            admin.sendMessage(Component.text("[FancyNpcs] FancyNpcs plugin is not installed on this server!", NamedTextColor.RED))
            return false
        }
        val cleanName = rawNpcName.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "_")
        if (cleanName.isBlank()) return false
        val display = customDisplayName?.takeIf { it.isNotBlank() }
            ?: cleanName.replace("_", " ").split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
        spawnManagedNpc(
            key = "nc_cit_$cleanName",
            role = ManagedNpcRole.CITIZEN,
            refId = cleanName,
            displayName = display,
            miniMessageName = "<#FCC860>$display",
            jobId = "citizen",
            location = admin.location,
            skin = skinArg ?: "",
            stealable = true,
            turnToPlayer = false
        )
        return true
    }

    // ==========================================================
    // 3. Unified FancyNpcs Interaction Router (Right-Click Dialogs, Shift+Right-Click Steal & Left-Click Cop Assault!)
    // ==========================================================
    private fun handleFancyInteractEvent(event: Event) {
        val player = runCatching { event.javaClass.getMethod("getPlayer").invoke(event) as? Player }.getOrNull() ?: return
        if (IntroManager.isInIntro(player.uniqueId) ||
            AerialMapManager.isInAerialMap(player.uniqueId) ||
            StealManager.isStealing(player.uniqueId) ||
            DialogManager.get(player.uniqueId) != null
        ) return

        val triggerName = runCatching {
            val trig = event.javaClass.getMethod("getInteractionType").invoke(event)
            trig?.javaClass?.getMethod("name")?.invoke(trig) as? String
        }.getOrNull()

        val npcIface = runCatching { Class.forName("de.oliver.fancynpcs.api.Npc") }.getOrNull() ?: return
        val npcDataClass = runCatching { Class.forName("de.oliver.fancynpcs.api.NpcData") }.getOrNull() ?: return
        val npcObj = runCatching { event.javaClass.getMethod("getNpc").invoke(event) }.getOrNull() ?: return
        val dataObj = runCatching { npcIface.getMethod("getData").invoke(npcObj) }.getOrNull() ?: return
        val rawName = runCatching { npcDataClass.getMethod("getName").invoke(dataObj) as? String }.getOrNull() ?: return
        val rawDisplay = runCatching { npcDataClass.getMethod("getDisplayName").invoke(dataObj) as? String }.getOrNull()
        val npcLoc = runCatching { npcDataClass.getMethod("getLocation").invoke(dataObj) as? Location }.getOrNull() ?: player.location
        val normName = rawName.trim().lowercase()

        val managed = managedNpcs[normName]

        if (managed != null && managed.privateOwnerUuid != null && managed.privateOwnerUuid != player.uniqueId) {
            managed.fancyNpcObj?.let { npcObj ->
                runCatching {
                    val ni = Class.forName("de.oliver.fancynpcs.api.Npc")
                    invokePerPlayerNpc(ni, npcObj, "remove", player)
                }
            }
            return
        }

        // A. LEFT_CLICK -> Attack / Assault Cop FancyNpc!
        if (triggerName != null && triggerName.equals("LEFT_CLICK", ignoreCase = true)) {
            if (managed != null && managed.isCopRole()) {
                PoliceWantedManager.onFancyCopHit(player, managed)
            }
            return
        }

        // B. SHIFT + RIGHT_CLICK -> Pickpocketing (StealManager) on ANY Stealable FancyNpc!
        if (player.isSneaking) {
            if (managed != null && managed.stealable) {
                val target = StealableFancyTarget(
                    key = managed.key,
                    uuid = managed.entityUuid,
                    displayName = managed.displayName,
                    jobId = managed.jobId,
                    isCop = managed.isCopRole(),
                    profileId = if (managed.role == ManagedNpcRole.LIFE_NPC) managed.refId else null,
                    location = managed.location
                )
                StealManager.tryStartFancySteal(player, target)
                return
            }
            // Also allow pickpocketing manually created FancyNpcs linked as customer/citizen!
            val isManualStealable = customerLinks.containsKey(normName) ||
                CustomerOrderManager.getCustomer(normName) != null ||
                citizenSaleLinks.containsKey(normName) ||
                normName.startsWith("citizen_")
            if (managed == null && isManualStealable) {
                val disp = cleanDisplayName(rawDisplay, rawName)
                val target = StealableFancyTarget(
                    key = normName,
                    uuid = deterministicUuid("manual:$normName"),
                    displayName = disp,
                    jobId = "citizen",
                    isCop = false,
                    profileId = null,
                    location = npcLoc
                )
                StealManager.tryStartFancySteal(player, target)
            }
            return
        }

        // C. NORMAL RIGHT_CLICK on NorthCity-Managed FancyNpcs -> Always Dialog-First!
        if (managed != null) {
            when (managed.role) {
                ManagedNpcRole.SHOP -> ShopManager.openShopDialog(player, managed.refId, managed.location)
                ManagedNpcRole.DEALER -> DealerManager.openDealer(player, managed.refId)
                ManagedNpcRole.CUSTOMER -> {
                    faceTowards(managed.key, player.location)
                    CustomerOrderManager.handleExternalCustomerInteract(player, managed.refId, managed.location)
                }
                ManagedNpcRole.ORDER_MEETUP -> CustomerOrderManager.handleOrderMeetupInteract(player, managed.refId, managed.location)
                ManagedNpcRole.SUPPLIER_MEETUP -> SupplierManager.handleMeetupSupplierInteract(player, managed.refId, managed.location)
                ManagedNpcRole.LIFE_NPC -> {
                    faceTowards(managed.key, player.location)
                    NpcLifeManager.handleFancyLifeInteract(player, managed.refId, managed.location)
                }
                ManagedNpcRole.CITIZEN -> {
                    faceTowards(managed.key, player.location)
                    if (managed.jobId.equals("homeless", ignoreCase = true)) {
                        NpcAmbientAiManager.openHomelessBegDialog(player, managed.key, managed.displayName, managed.location)
                    } else {
                        StreetSaleManager.openCitizenDealDialog(player, null, managed.key, managed.location, null, managed.displayName, null)
                    }
                }
                ManagedNpcRole.COP, ManagedNpcRole.BACKUP_COP -> {
                    faceTowards(managed.key, player.location)
                    handleCopDialogInteract(player, managed)
                }
                ManagedNpcRole.LANDLORD -> {
                    faceTowards(managed.key, player.location)
                    com.northcity.dialog.property.PropertyManager.openLandlordDialog(player, managed.displayName, managed.location)
                }
            }
            return
        }

        // D. NORMAL RIGHT_CLICK on Manually-Created FancyNpcs (Customer links & Citizen links)
        val linkedCustId = customerLinks[normName] ?: if (CustomerOrderManager.getCustomer(normName) != null) normName else null
        if (linkedCustId != null) {
            CustomerOrderManager.handleExternalCustomerInteract(player, linkedCustId, npcLoc)
            return
        }

        val citizenLabel = citizenSaleLinks[normName] ?: if (normName.startsWith("citizen_")) {
            cleanDisplayName(rawDisplay, rawName)
        } else null
        if (citizenLabel != null) {
            StreetSaleManager.openCitizenDealDialog(player, null, "fancy:$normName", npcLoc, null, citizenLabel, null)
        }
    }

    private fun handleCopDialogInteract(player: Player, cop: ManagedFancyNpc) {
        val hand = player.inventory.itemInMainHand
        if (FarmingItems.isPackagedProduct(hand)) {
            NpcVoiceManager.speak(player, NpcVoiceType.COP, cop.displayName, cop.location)
            player.sendMessage(
                Component.text("[${cop.displayName}] ", TextColor.color(0x58C4F6), TextDecoration.BOLD)
                    .append(Component.text("Did you just flash contraband in front of a police officer?! You're under arrest!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            PoliceWantedManager.setPhase(player, WantedPhase.UNDER_ARREST, announce = true)
            return
        }

        NpcVoiceManager.speak(player, NpcVoiceType.COP, cop.displayName, cop.location)
        val theme = DialogConfig.themeForSpeaker(cop.displayName)
        val line = NpcAmbientAiManager.pickPoliceAdviceForPlayer(player)
        val session = DialogSession(
            player = player,
            theme = theme,
            rawSpeakerName = cop.displayName,
            rawText = line,
            rawOptions = listOf("Leave (Yes Officer)"),
            origin = player.location.clone(),
            onSelectOption = {},
            onAdvance = {},
            onCancel = {}
        )
        DialogManager.start(session)
    }

    private fun cleanDisplayName(rawDisplay: String?, fallback: String): String {
        val base = rawDisplay?.takeIf { it.isNotBlank() } ?: fallback
        return base
            .replace(Regex("<[^>]+>"), "")
            .replace(Regex("[&§][0-9a-fk-orA-FK-OR]"), "")
            .trim()
            .ifBlank { fallback }
    }

    private fun loadLinks() {
        customerLinks.clear()
        citizenSaleLinks.clear()
        val yaml = SafeStorage.loadYaml(linksFile)
        val custSec = yaml.getConfigurationSection("customers")
        if (custSec != null) {
            for (k in custSec.getKeys(false)) {
                val cid = custSec.getString(k)?.trim()?.lowercase() ?: continue
                customerLinks[k.lowercase()] = cid
            }
        }
        val citSec = yaml.getConfigurationSection("citizens")
        if (citSec != null) {
            for (k in citSec.getKeys(false)) {
                val lbl = citSec.getString(k) ?: k
                citizenSaleLinks[k.lowercase()] = lbl
            }
        }
    }

    private fun saveLinks() {
        if (!::linksFile.isInitialized) return
        val yaml = YamlConfiguration()
        for ((k, v) in customerLinks) yaml.set("customers.$k", v)
        for ((k, v) in citizenSaleLinks) yaml.set("citizens.$k", v)
        SafeStorage.saveYamlAsync(linksFile, yaml)
    }
}
