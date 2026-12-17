package com.northcity.dialog.phone

import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.farming.CustomItemKind
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.farming.ProductRarity
import com.northcity.dialog.farming.StrainType
import com.northcity.dialog.compat.WorldGuardHook
import com.northcity.dialog.npc.NpcLifeManager
import com.northcity.dialog.npc.WaypointGraph
import com.northcity.dialog.npc.NpcRole
import com.northcity.dialog.npc.NpcVoiceManager
import com.northcity.dialog.npc.NpcVoiceType
import com.northcity.dialog.sales.DealerManager
import com.northcity.dialog.gameplay.IntroManager
import com.northcity.dialog.sales.StreetSaleManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.DialogSession
import com.northcity.dialog.session.MoneyEffectManager
import com.northcity.dialog.session.MoneySlot
import com.northcity.dialog.steal.StealManager
import com.northcity.dialog.util.SafeStorage
import org.bukkit.event.player.PlayerQuitEvent
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Display
import com.northcity.dialog.compat.FancyNpcsHook
import com.northcity.dialog.compat.ManagedNpcRole
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import java.util.Locale
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.io.File
import java.util.Random
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

class FreeSampleHolder(
    val customer: CustomerProfile,
    val npcUuid: UUID?,
    val npcLocation: Location,
    val sampleStrain: StrainType,
    val sampleRarity: ProductRarity,
    val sampleMixed: Boolean,
    val sampleKind: CustomItemKind,
    val sampleEffects: List<String>,
    val successChance: Int
) : InventoryHolder {
    lateinit var inv: Inventory
    override fun getInventory(): Inventory = inv
}

data class SpawnedCustomerNpc(
    val entityUuid: UUID,
    val fancyKey: String,
    val customerId: String,
    val skin: String,
    val worldName: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float,
    var holoUuid: UUID? = null
) {
    fun toLocation(): Location? {
        val w = Bukkit.getWorld(worldName) ?: return null
        return Location(w, x, y, z, yaw, 0f)
    }
}

object CustomerOrderManager : Listener {
    private val ACCENT = TextColor.color(0xFCC860)
    private val GREEN = TextColor.color(0x5BFF82)
    private val BLUE = TextColor.color(0x58C4F6)
    private val RED = TextColor.color(0xFF5E5E)

    private val customers = LinkedHashMap<String, CustomerProfile>()
    private val unlockedByPlayer = ConcurrentHashMap<UUID, MutableSet<String>>()
    private val spawnedCustomers = ConcurrentHashMap<UUID, SpawnedCustomerNpc>()
    private data class ActiveOrderWalk(
        val fancyKey: String,
        val waypoints: MutableList<Location>,
        var index: Int = 0,
        var returningHome: Boolean = false,
        var lastX: Double = 0.0,
        var lastZ: Double = 0.0,
        var stuckTicks: Int = 0
    )

    private data class ResolvedMeetupDestination(
        val spotId: String?,
        val label: String,
        val location: Location,
        val source: String // "spot_region" | "wg_random" | "spot_nearest" | "spot_any" | "fallback"
    )

    private val orders = ConcurrentHashMap<String, CustomerOrder>()
    private val activeWalks = ConcurrentHashMap<String, ActiveOrderWalk>()
    private val sampleCooldowns = ConcurrentHashMap<String, Long>()
    private val externalInteractDebounceMs = ConcurrentHashMap<UUID, Long>()
    private val rng = Random()

    private lateinit var plugin: Plugin
    lateinit var orderNpcKey: NamespacedKey
        private set
    lateinit var customerNpcKey: NamespacedKey
        private set

    private lateinit var customersFile: File
    private lateinit var unlocksFile: File
    private lateinit var spawnedFile: File
    private lateinit var ordersFile: File
    private var tickTask: BukkitTask? = null
    private var tickCounter = 0

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.orderNpcKey = NamespacedKey(plugin, "nc_order_id")
        this.customerNpcKey = NamespacedKey(plugin, "nc_customer_id")
        this.customersFile = File(plugin.dataFolder, "customers.yml")
        this.unlocksFile = File(plugin.dataFolder, "player_customers.yml")
        this.spawnedFile = File(plugin.dataFolder, "customer_npcs.yml")
        this.ordersFile = File(plugin.dataFolder, "player_orders.yml")
        loadCustomers()
        loadUnlocks()
        loadSpawnedCustomers()
        loadOrders()
        FancyNpcsHook.onReady { materializeAllPersistedCustomers() }
        Bukkit.getPluginManager().registerEvents(this, plugin)

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickCounter++
            tickScheduledMeetups()
            if (tickCounter % 30 == 0) {
                ensureCustomerHolograms()
            }
            if (tickCounter % 1200 == 0) {
                val now = System.currentTimeMillis()
                sampleCooldowns.entries.removeIf { it.value < now }
                orders.entries.removeIf { (_, o) -> o.state == OrderState.COMPLETED || o.state == OrderState.EXPIRED }
            }
            val orderIntervalTicks = DialogConfig.phone.customerOrderIntervalSeconds.coerceAtLeast(15) * 10
            if (tickCounter % orderIntervalTicks == 0) {
                generateCustomerOrdersForOnlinePlayers()
            }
        }, 2L, 2L)
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        saveOrders()
        saveUnlocks()
        saveSpawnedCustomers()
        for (ord in orders.values) {
            despawnOrderNpc(ord)
        }
        for (sc in spawnedCustomers.values) {
            FancyNpcsHook.removeManagedNpc(sc.fancyKey)
            sc.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
            sc.holoUuid = null
        }
        activeWalks.clear()
        orders.clear()
        spawnedCustomers.clear()
        sampleCooldowns.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun allCustomers(): List<CustomerProfile> {
        val merged = LinkedHashMap<String, CustomerProfile>(customers)
        for (prof in NpcLifeManager.allProfiles()) {
            if (prof.role == NpcRole.CITIZEN && !prof.jobId.equals("homeless", ignoreCase = true) && !merged.containsKey(prof.id.lowercase())) {
                val autoReg = prof.regionId.ifBlank { prof.jobId.lowercase() }
                merged[prof.id.lowercase()] = CustomerProfile(
                    id = prof.id.lowercase(),
                    name = prof.name,
                    district = prof.regionId.ifBlank { prof.jobId.replaceFirstChar { it.uppercase() } },
                    status = LivingStatus.MIDDLE,
                    favoriteStrain = StrainType.OG_KUSH,
                    preferredEffects = listOf("Calming", "Energizing"),
                    skin = prof.skin,
                    regionId = autoReg,
                    lifeNpcId = prof.id
                )
            }
        }
        return merged.values.toList()
    }

    fun customerIds(): List<String> = allCustomers().map { it.id }

    fun getCustomer(id: String?): CustomerProfile? {
        if (id.isNullOrBlank()) return null
        return allCustomers().firstOrNull { it.id.equals(id, ignoreCase = true) }
    }

    fun getCustomerIdOf(entity: LivingEntity): String? {
        entity.persistentDataContainer.get(customerNpcKey, PersistentDataType.STRING)?.let { return it }
        val pid = NpcLifeManager.getProfileId(entity) ?: return null
        return if (getCustomer(pid) != null) pid.lowercase() else null
    }

    fun isCustomerUnlocked(playerUuid: UUID, customerId: String): Boolean =
        unlockedByPlayer[playerUuid]?.contains(customerId.lowercase()) == true

    fun unlockedCustomersOf(playerUuid: UUID): Set<String> =
        unlockedByPlayer[playerUuid]?.toSet() ?: emptySet()

    fun unlockCustomer(playerUuid: UUID, customerId: String): Boolean {
        val set = unlockedByPlayer.computeIfAbsent(playerUuid) { ConcurrentHashMap.newKeySet() }
        val added = set.add(customerId.lowercase())
        if (added) saveUnlocks()
        return added
    }

    fun resetPlayer(playerUuid: UUID) {
        unlockedByPlayer.remove(playerUuid)
        val iter = orders.entries.iterator()
        while (iter.hasNext()) {
            val (_, ord) = iter.next()
            if (ord.playerUuid == playerUuid) {
                despawnOrderNpc(ord)
                iter.remove()
            }
        }
        saveUnlocks()
        saveOrders()
    }

    fun unlockAllCustomers(playerUuid: UUID): Int {
        val set = unlockedByPlayer.computeIfAbsent(playerUuid) { ConcurrentHashMap.newKeySet() }
        var added = 0
        for (c in allCustomers()) {
            if (set.add(c.id)) added++
        }
        if (added > 0) saveUnlocks()
        return added
    }

    fun findActiveOrderForLifeNpc(playerUuid: UUID, lifeNpcId: String): CustomerOrder? {
        val targetLife = lifeNpcId.lowercase()
        return orders.values.firstOrNull { ord ->
            if (ord.playerUuid != playerUuid || ord.state != OrderState.SCHEDULED) return@firstOrNull false
            if (ord.walkPhase != MeetupWalkPhase.WALKING_TO_MEETUP && ord.walkPhase != MeetupWalkPhase.ARRIVED) return@firstOrNull false
            val cust = getCustomer(ord.customerId)
            cust?.lifeNpcId.equals(targetLife, ignoreCase = true) || ord.customerId.equals(targetLife, ignoreCase = true)
        }
    }

    fun setCustomerRegion(customerId: String, regionId: String): Boolean {
        val key = customerId.trim().lowercase()
        val cleanReg = regionId.trim().lowercase()
        val existing = customers[key]
        if (existing != null) {
            customers[key] = existing.copy(regionId = cleanReg)
            if (customersFile.exists()) {
                val yaml = YamlConfiguration.loadConfiguration(customersFile)
                yaml.set("customers.$key.region-id", cleanReg)
                runCatching { yaml.save(customersFile) }
            }
            return true
        }
        return NpcLifeManager.setProfileRegion(key, cleanReg)
    }

    fun setCustomerSkin(customerId: String, skin: String): Boolean {
        val key = customerId.trim().lowercase()
        val existing = customers[key]
        if (existing != null) {
            customers[key] = existing.copy(skin = skin.trim())
            if (customersFile.exists()) {
                val yaml = YamlConfiguration.loadConfiguration(customersFile)
                yaml.set("customers.$key.skin", skin.trim())
                runCatching { yaml.save(customersFile) }
            }
            return true
        }
        return NpcLifeManager.setProfileSkin(key, skin)
    }

    fun getCustomerOriginLocation(cust: CustomerProfile, fallbackWorldName: String? = null): Location? {
        // 1. Live scheduled NPC location (e.g., Dr. Lena currently working at Hospital!)
        cust.lifeNpcId?.let { lid -> NpcLifeManager.getCurrentLocationOf(lid) }?.let { return it }
        // 2. Permanent spawned customer NPC location
        spawnedCustomers.values.firstOrNull { it.customerId.equals(cust.id, ignoreCase = true) }?.toLocation()?.let { return it }
        // 3. Center of customer's WorldGuard region
        val regId = cust.effectiveRegionId()
        val world = fallbackWorldName?.let { Bukkit.getWorld(it) } ?: Bukkit.getWorlds().firstOrNull()
        if (world != null && regId.isNotBlank() && WorldGuardHook.isAvailable()) {
            WorldGuardHook.getRegionBounds(world, regId)?.centerLocation()?.let { return it }
        }
        return null
    }

    private fun resolveMeetupDestination(cust: CustomerProfile, world: org.bukkit.World, startLoc: Location?): ResolvedMeetupDestination? {
        val regId = cust.effectiveRegionId()
        // 1. Admin-curated MeetupSpot INSIDE customer's WorldGuard region!
        if (regId.isNotBlank()) {
            val regSpots = SupplierManager.allMeetupSpotsInRegion(world.name, regId)
            if (regSpots.isNotEmpty()) {
                val sp = regSpots[rng.nextInt(regSpots.size)]
                sp.toLocation()?.let { return ResolvedMeetupDestination(sp.id, sp.label, it, "spot_region") }
            }
            // 2. Safe random walkable block directly inside that WorldGuard region!
            if (DialogConfig.phone.allowWgFallbackSpot && WorldGuardHook.isAvailable()) {
                val sampled = WorldGuardHook.pickRandomSafeLocationInRegion(world, regId, startLoc?.y)
                if (sampled != null) {
                    return ResolvedMeetupDestination(null, "$regId (${sampled.blockX},${sampled.blockZ})", sampled, "wg_random")
                }
            }
        }
        // 3. Nearest admin MeetupSpot to customer's current workplace/home
        val fallbackSpot = SupplierManager.pickMeetupSpotForRegion(world.name, regId, startLoc)
        if (fallbackSpot != null) {
            fallbackSpot.toLocation()?.let {
                val src = if (startLoc != null && it.distanceSquared(startLoc) <= 120.0 * 120.0) "spot_nearest" else "spot_any"
                return ResolvedMeetupDestination(fallbackSpot.id, fallbackSpot.label, it, src)
            }
        }
        // 4. Last-resort safe fallback near customer origin
        if (startLoc != null) {
            return ResolvedMeetupDestination(null, "${cust.district} Corner", startLoc.clone().add(8.0, 0.0, 8.0), "fallback")
        }
        return null
    }

    fun getOrder(orderId: String?): CustomerOrder? =
        if (orderId.isNullOrBlank()) null else orders[orderId]

    fun getActiveOrders(playerUuid: UUID): List<CustomerOrder> =
        orders.values.filter { it.playerUuid == playerUuid && (it.state == OrderState.PENDING_SCHEDULE || it.state == OrderState.SCHEDULED) }

    fun getScheduledOrdersSorted(playerUuid: UUID): List<CustomerOrder> {
        return orders.values
            .filter { it.playerUuid == playerUuid && it.state == OrderState.SCHEDULED }
            .sortedWith(
                compareBy<CustomerOrder> { ord ->
                    when (ord.walkPhase) {
                        MeetupWalkPhase.ARRIVED -> 0
                        MeetupWalkPhase.WALKING_TO_MEETUP -> 1
                        else -> 2
                    }
                }
                    .thenBy { it.scheduledPeriod?.order ?: 9 }
                    .thenBy { if (it.targetMeetupTick >= 0L) it.targetMeetupTick else Long.MAX_VALUE }
                    .thenBy { it.orderId }
            )
    }

    fun formatOrderTimeRemaining(playerUuid: UUID, ord: CustomerOrder): Pair<String, Boolean> {
        val period = ord.scheduledPeriod ?: return "--" to false
        val curDay = PlayerTimeManager.getDay(playerUuid)
        if (curDay > ord.createdDay) return "0s" to true
        val curTick = PlayerTimeManager.getTickOfDay(playerUuid)
        val expiryTick = (period.endTick + DialogConfig.phone.meetupGraceTicks).coerceAtMost(PlayerTimeManager.SLEEP_STOP_TICK)
        val ticksLeft = (expiryTick - curTick).coerceAtLeast(0L)
        val speed = DialogConfig.economy.personalTimeTicksPerSecond.coerceAtLeast(1.0)
        val totalSecs = kotlin.math.ceil(ticksLeft / speed).toInt().coerceAtLeast(0)
        val mins = totalSecs / 60
        val secs = totalSecs % 60
        val label = if (mins > 0) "${mins}m ${String.format("%02d", secs)}s" else "${secs}s"
        return label to (totalSecs <= 60)
    }

    fun syncTopOrderGps(player: Player) {
        if (!DialogConfig.objectivesHud.autoGpsTopOrder) return
        val top = getScheduledOrdersSorted(player.uniqueId).firstOrNull()
        val curRoute = AerialMapManager.getActiveRoute(player.uniqueId)
        if (top == null) {
            if (curRoute != null && curRoute.isAutoOrderGps) {
                AerialMapManager.clearRoute(player, notify = false)
            }
            return
        }
        val dest = top.meetupLocation() ?: return
        if (curRoute == null || (curRoute.isAutoOrderGps && !curRoute.orderId.equals(top.orderId, ignoreCase = true))) {
            AerialMapManager.startNavigationTo(
                player = player,
                target = dest,
                customLabel = "${top.customerName} (${top.meetupLabel})",
                isAutoOrder = true,
                orderId = top.orderId
            )
        }
    }

    fun forceTestOrderStack(player: Player, count: Int = 5): Int {
        val customers = allCustomers().take(count.coerceIn(1, 6))
        var created = 0
        val prod = ProductCatalogManager.getListedProducts(player.uniqueId).firstOrNull()
            ?: ProductCatalogManager.getProducts(player.uniqueId).first()
        val curNorm = PlayerTimeManager.getTickOfDay(player.uniqueId)
        val curPeriod = DayPeriod.current(curNorm)

        for ((idx, cust) in customers.withIndex()) {
            unlockCustomer(player.uniqueId, cust.id)
            val ord = createOrderForCustomer(player, cust, prod)
            val targetOffset = (idx + 1) * 350L
            val targetTick = (curNorm + targetOffset).coerceAtMost(PlayerTimeManager.SLEEP_STOP_TICK - 100L)
            val targetPeriod = DayPeriod.current(targetTick)
            ord.targetMeetupTick = targetTick
            if (scheduleOrderMeetup(player, ord.orderId, if (targetPeriod.order >= curPeriod.order) targetPeriod else curPeriod)) {
                created++
            }
        }
        syncTopOrderGps(player)
        DialogManager.refreshPlayerNow(player)
        return created
    }

    fun isOrderNpc(entity: LivingEntity): Boolean = false

    fun spawnCustomerNpc(location: Location, customerId: String, customSkin: String? = null): SpawnedCustomerNpc? {
        val cust = getCustomer(customerId) ?: return null
        val skin = customSkin?.takeIf { it.isNotBlank() } ?: cust.skin
        val fKey = "nc_cust_${cust.id}_${location.blockX}_${location.blockZ}".replace("-", "n")
        val uid = FancyNpcsHook.deterministicUuid(fKey)

        val rec = SpawnedCustomerNpc(
            entityUuid = uid,
            fancyKey = fKey,
            customerId = cust.id,
            skin = skin,
            worldName = location.world.name,
            x = location.x,
            y = location.y,
            z = location.z,
            yaw = location.yaw
        )
        materializeCustomerRecord(rec, cust)
        spawnedCustomers[rec.entityUuid] = rec
        spawnCustomerHolo(rec, cust)
        saveSpawnedCustomers()
        return rec
    }

    private fun materializeAllPersistedCustomers() {
        for (rec in spawnedCustomers.values) {
            val cust = getCustomer(rec.customerId) ?: continue
            materializeCustomerRecord(rec, cust)
            spawnCustomerHolo(rec, cust)
        }
    }

    private fun materializeCustomerRecord(rec: SpawnedCustomerNpc, cust: CustomerProfile) {
        val loc = rec.toLocation() ?: return
        val hex = String.format(Locale.US, "#%06X", cust.status.color.value())
        FancyNpcsHook.spawnManagedNpc(
            key = rec.fancyKey,
            role = ManagedNpcRole.CUSTOMER,
            refId = cust.id,
            displayName = cust.name,
            miniMessageName = "<$hex><bold>${cust.name}",
            jobId = "citizen",
            location = loc,
            skin = rec.skin.ifBlank { cust.skin },
            stealable = true,
            turnToPlayer = false,
            fixedUuid = rec.entityUuid
        )
    }

    fun removeNearestCustomerNpc(origin: Location, maxRadius: Double = 5.0): SpawnedCustomerNpc? {
        val maxSq = maxRadius * maxRadius
        var best: SpawnedCustomerNpc? = null
        var bestSq = maxSq
        for (rec in spawnedCustomers.values) {
            val loc = rec.toLocation() ?: continue
            if (loc.world != origin.world) continue
            val dSq = loc.distanceSquared(origin)
            if (dSq <= bestSq) {
                bestSq = dSq
                best = rec
            }
        }
        val target = best ?: return null
        spawnedCustomers.remove(target.entityUuid)
        FancyNpcsHook.removeManagedNpc(target.fancyKey)
        target.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
        saveSpawnedCustomers()
        return target
    }

    private fun ensureCustomerHolograms() {
        for (rec in spawnedCustomers.values) {
            val cust = getCustomer(rec.customerId) ?: continue
            val loc = rec.toLocation() ?: continue
            if (!loc.world.isChunkLoaded(loc.blockX shr 4, loc.blockZ shr 4)) continue
            if (FancyNpcsHook.getManagedByKey(rec.fancyKey) == null) continue
            val holo = rec.holoUuid?.let { Bukkit.getEntity(it) as? TextDisplay }
            if (holo == null || !holo.isValid) {
                spawnCustomerHolo(rec, cust)
            }
        }
    }

    private fun spawnCustomerHolo(rec: SpawnedCustomerNpc, cust: CustomerProfile) {
        rec.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
        val loc = rec.toLocation() ?: return
        if (!loc.world.isChunkLoaded(loc.blockX shr 4, loc.blockZ shr 4)) return
        val td = loc.world.spawn(loc.clone().add(0.0, 2.35, 0.0), TextDisplay::class.java) { d ->
            SafeStorage.tagManagedDisplay(d)
            d.billboard = Display.Billboard.CENTER
            d.isShadowed = true
            d.backgroundColor = Color.fromARGB(180, 16, 18, 24)
            d.text(
                Component.text(cust.name, cust.status.color, TextDecoration.BOLD)
                    .append(Component.newline())
                    .append(Component.text("${cust.status.displayName} • ${cust.district}", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                    .append(Component.newline())
                    .append(Component.text("Likes: ${cust.favoriteStrain.displayName} (${cust.preferredEffects.joinToString(", ")})", ACCENT).decoration(TextDecoration.BOLD, false))
            )
        }
        rec.holoUuid = td.uniqueId
    }

    fun isSampleItem(stack: ItemStack?): Boolean {
        val kind = FarmingItems.getKind(stack)
        return (kind == CustomItemKind.BUD || kind == CustomItemKind.BAGGIE || kind == CustomItemKind.JAR) &&
            FarmingItems.getStrain(stack) != null
    }

    fun calculateSampleUnlockChance(
        cust: CustomerProfile,
        strain: StrainType,
        rarity: ProductRarity,
        mixed: Boolean,
        sampleEffects: List<String>
    ): Int {
        if (cust.allowedStrains.isNotEmpty() && strain !in cust.allowedStrains) {
            return 8 // Region 1 poor residents only want OG Kush — other strains are out of their niche/price range!
        }
        var chance = 35
        if (strain == cust.favoriteStrain) chance += 25
        val effectMatches = sampleEffects.count { eff -> cust.preferredEffects.any { it.equals(eff, ignoreCase = true) } }
        if (effectMatches > 0) chance += (25 + (effectMatches - 1) * 10)
        if (rarity.ordinal >= cust.status.preferredMinRarity.ordinal) {
            chance += 15
            if (rarity.ordinal > cust.status.preferredMinRarity.ordinal) chance += 10
        } else {
            chance -= 12
        }
        if (mixed) chance += 10
        return chance.coerceIn(10, 99)
    }

    fun openFreeSampleGui(player: Player, customer: CustomerProfile, npc: LivingEntity?, sampleStack: ItemStack, originLoc: Location = npc?.location ?: player.location) {
        val cdKey = "${player.uniqueId}:${customer.id}"
        val now = System.currentTimeMillis()
        val cdUntil = sampleCooldowns[cdKey] ?: 0L
        if (now < cdUntil) {
            val rem = ((cdUntil - now) / 1000L).coerceAtLeast(1L)
            player.sendMessage(Component.text("[${customer.name}] Give me ${rem}s before offering another sample.", ACCENT))
            return
        }

        val kind = FarmingItems.getKind(sampleStack) ?: return
        val strain = FarmingItems.getStrain(sampleStack) ?: return
        val rarity = FarmingItems.getRarity(sampleStack)
        val mixed = FarmingItems.isMixed(sampleStack)

        val effects = mutableListOf(strain.baseEffect)
        if (mixed) {
            val discovered = ProductCatalogManager.getProducts(player.uniqueId)
                .filter { it.isCustomMix && it.baseStrain == strain && !it.mixerEffect.isNullOrBlank() }
            for (d in discovered) {
                d.mixerEffect?.let { if (it !in effects) effects.add(it) }
            }
        }

        val chance = calculateSampleUnlockChance(customer, strain, rarity, mixed, effects)
        val holder = FreeSampleHolder(customer, npc?.uniqueId, originLoc.clone(), strain, rarity, mixed, kind, effects, chance)
        val inv = Bukkit.createInventory(holder, 27, Component.text("Free Sample: ${customer.name}", customer.status.color))
        holder.inv = inv

        val chanceCol = when {
            chance >= 75 -> GREEN
            chance >= 45 -> ACCENT
            else -> RED
        }

        val prefCard = ItemStack(Material.PLAYER_HEAD, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "${customer.name} (LOCKED)",
                    subtitleText = "${customer.status.displayName} • ${customer.district}",
                    subtitleColor = customer.status.color,
                    description = "Favorite Strain: ${customer.favoriteStrain.displayName}. Preferred Effects: ${customer.preferredEffects.joinToString(", ")}. Preferred Quality: ${customer.status.preferredMinRarity.displayName}+.",
                    footer = "Unlock to receive orders & assign to Dealers!"
                )
            }
        }
        inv.setItem(4, prefCard)

        val confirm = ItemStack(Material.LIME_CONCRETE, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "Offer Free Sample (FREE)",
                    subtitleText = "Unlock Success Chance: $chance%",
                    subtitleColor = chanceCol,
                    description = "Hand over 1x ${strain.displayName} (${rarity.displayName}) for free to win ${customer.name}'s initial trust!"
                )
            }
        }
        inv.setItem(11, confirm)
        inv.setItem(13, sampleStack.clone().apply { amount = 1 })

        val cancel = ItemStack(Material.BARRIER, 1).apply {
            editMeta { m -> m.displayName(Component.text("Cancel", RED, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false)) }
        }
        inv.setItem(15, cancel)

        val voiceType = if (customer.status == LivingStatus.LUXURY) NpcVoiceType.VIP else NpcVoiceManager.voiceForJob("citizen", customer.name)
        NpcVoiceManager.speak(player, voiceType, customer.name, originLoc)
        player.openInventory(inv)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onFreeSampleClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? FreeSampleHolder ?: return
        val player = event.whoClicked as? Player ?: return
        event.isCancelled = true
        if (event.clickedInventory != event.view.topInventory) return

        when (event.slot) {
            15 -> player.closeInventory()
            11 -> {
                player.closeInventory()
                if (isCustomerUnlocked(player.uniqueId, holder.customer.id)) {
                    player.sendMessage(Component.text("[Customer] ${holder.customer.name} is already unlocked!", GREEN))
                    return
                }
                if (!consumeOrderItems(player, holder.sampleKind, holder.sampleStrain, holder.sampleMixed, 1)) {
                    player.sendMessage(Component.text("[Sample] You no longer have that sample in your inventory.", RED))
                    return
                }

                val npcEnt = holder.npcUuid?.let { Bukkit.getEntity(it) as? LivingEntity }
                val targetLoc = npcEnt?.location ?: holder.npcLocation
                if (targetLoc.world != player.world || targetLoc.distanceSquared(player.location) > 10.0 * 10.0) {
                    player.sendMessage(Component.text("[Sample] You walked too far away from ${holder.customer.name}!", RED))
                    return
                }

                val voiceType = if (holder.customer.status == LivingStatus.LUXURY) NpcVoiceType.VIP else NpcVoiceManager.voiceForJob("citizen", holder.customer.name)
                NpcVoiceManager.speak(player, voiceType, holder.customer.name, targetLoc)

                val roll = rng.nextInt(100)
                if (roll < holder.successChance) {
                    unlockCustomer(player.uniqueId, holder.customer.id)
                    val newTrust = NpcLifeManager.addTrust(player.uniqueId, holder.customer.id, 10)
                    playSound(player, "minecraft:entity.player.levelup", 1.4f)
                    val pLoc = npcEnt?.eyeLocation?.add(0.0, 0.2, 0.0) ?: targetLoc.clone().add(0.0, 1.85, 0.0)
                    pLoc.world?.spawnParticle(Particle.HAPPY_VILLAGER, pLoc, 14, 0.3, 0.25, 0.3)

                    // Downstream Mind-Map NPCs unlock SILENTLY — no alert telling who opened!
                    // Player discovers who is next to sample inside the Contacts app.
                    PhoneNotificationManager.pushNotification(
                        playerUuid = player.uniqueId,
                        kind = NotificationKind.INFO,
                        sender = holder.customer.name,
                        title = "Customer Unlocked!",
                        body = "Loved that ${holder.sampleStrain.displayName} sample! Hit me up anytime — I'll send orders to your phone, or assign me to a dealer.",
                        contactIdOverride = "customer:${holder.customer.id}"
                    )
                    // Referrals for Dealers & Suppliers trigger in-person after handing over orders/deals!
                } else {
                    sampleCooldowns["${player.uniqueId}:${holder.customer.id}"] = System.currentTimeMillis() + 30_000L
                    playSound(player, "minecraft:entity.villager.no", 0.95f)
                    player.sendMessage(
                        Component.text("[${holder.customer.name}] ", ACCENT, TextDecoration.BOLD)
                            .append(
                                Component.text(
                                    "Hmm, not quite my style. Bring me ${holder.customer.favoriteStrain.displayName} or something with ${holder.customer.preferredEffects.joinToString(" / ")} (${holder.customer.status.preferredMinRarity.displayName}+)!",
                                    NamedTextColor.WHITE
                                ).decoration(TextDecoration.BOLD, false)
                            )
                    )
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onFreeSampleDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is FreeSampleHolder) event.isCancelled = true
    }

    fun handleExternalCustomerInteract(
        player: Player,
        customerId: String,
        npcLocation: Location = player.location
    ): Boolean {
        val cust = getCustomer(customerId) ?: return false
        return openCustomerDialog(player, cust, null, npcLocation)
    }

    /**
     * Universal State-Aware Dialog for ALL Customers (Vanilla & FancyNpcs):
     * - Active Meetup -> Option 1: Hand Over Product (for agreed cash), Final Option: Leave
     * - Locked Customer -> Option 1: Offer Free Sample, Option 2: Ask Preferences, Final Option: Leave
     * - Unlocked Customer -> Option 1: Offer a Deal (Sell Product), Option 2: Ask Preferences, Final Option: Leave
     */
    fun openCustomerDialog(
        player: Player,
        cust: CustomerProfile,
        npcEntity: LivingEntity?,
        npcLocation: Location,
        specificOrder: CustomerOrder? = null
    ): Boolean {
        val uuid = player.uniqueId
        if (IntroManager.isInIntro(uuid) ||
            AerialMapManager.isInAerialMap(uuid) ||
            StealManager.isStealing(uuid) ||
            DialogManager.get(uuid) != null
        ) return false

        val now = System.currentTimeMillis()
        val last = externalInteractDebounceMs[uuid] ?: 0L
        if (now - last < 250L) return true
        externalInteractDebounceMs[uuid] = now

        val voiceType = if (cust.status == LivingStatus.LUXURY) NpcVoiceType.VIP else NpcVoiceManager.voiceForJob("citizen", cust.name)
        NpcVoiceManager.speak(player, voiceType, cust.name, npcLocation)
        val theme = DialogConfig.themeForSpeaker(cust.name)

        // 1. Check for an active SCHEDULED meetup order!
        val activeOrder = specificOrder ?: orders.values.firstOrNull {
            it.playerUuid == uuid &&
                it.customerId.equals(cust.id, ignoreCase = true) &&
                it.state == OrderState.SCHEDULED &&
                (it.walkPhase == MeetupWalkPhase.WALKING_TO_MEETUP || it.walkPhase == MeetupWalkPhase.ARRIVED)
        }

        if (activeOrder != null) {
            val sym = DialogConfig.moneyHud.currencySymbol
            val cashStr = MoneyHook.formatCurrency(activeOrder.askingPrice, sym, false)
            val unitLbl = if (activeOrder.isJar) "Jar(s)" else "Baggie(s)"
            val spotLabel = activeOrder.meetupLabel.ifBlank { "the meetup spot" }
            val greeting = if (activeOrder.walkPhase == MeetupWalkPhase.WALKING_TO_MEETUP) {
                "Heading over to $spotLabel right now! Since you caught me on the way, want to hand over my ${activeOrder.quantity}x ${activeOrder.productName} $unitLbl for $cashStr here?"
            } else {
                "Right on time at $spotLabel, ${player.name}! Did you bring my ${activeOrder.quantity}x ${activeOrder.productName} $unitLbl? I've got $cashStr cash ready."
            }
            val session = DialogSession(
                player = player,
                theme = theme,
                rawSpeakerName = cust.name,
                rawText = greeting,
                rawOptions = listOf(
                    "Hand Over Product (${activeOrder.quantity}x ${activeOrder.productName} -> $cashStr)",
                    "Leave (Nevermind)"
                ),
                origin = player.location.clone(),
                onSelectOption = { idx ->
                    if (idx == 0) {
                        completeScheduledOrderHandoff(player, activeOrder, npcLocation)
                    }
                },
                onAdvance = {},
                onCancel = {}
            )
            DialogManager.start(session)
            return true
        }

        // 2. Customer is LOCKED -> Check Mind-Map Connection Prerequisites FIRST!
        if (!isCustomerUnlocked(uuid, cust.id)) {
            if (!NpcNetworkManager.canOfferSample(uuid, cust.id)) {
                val reqs = NpcNetworkManager.getMissingIntroducers(uuid, cust.id)
                val names = reqs.joinToString(" or ") { it.name }.ifBlank { "someone around ${cust.district}" }
                val lockedSession = DialogSession(
                    player = player,
                    theme = theme,
                    rawSpeakerName = cust.name,
                    rawText = "Hold on — I don't take samples from total strangers. Get in good with $names first so they can vouch for you, then come talk to me.",
                    rawOptions = listOf(
                        "Ask Who Knows You",
                        "Leave (Nevermind)"
                    ),
                    origin = player.location.clone(),
                    onSelectOption = { idx ->
                        if (idx == 0) {
                            NpcVoiceManager.speak(player, voiceType, cust.name, npcLocation)
                            val hintDialog = DialogSession(
                                player = player,
                                theme = theme,
                                rawSpeakerName = cust.name,
                                rawText = "Give a Free Sample to $names first. Once they trust your product, they'll introduce us! Check your Phone's Contacts app to see who's next in your network.",
                                rawOptions = listOf("Leave (Got it)"),
                                origin = player.location.clone(),
                                onSelectOption = {},
                                onAdvance = {},
                                onCancel = {}
                            )
                            DialogManager.start(hintDialog)
                        }
                    },
                    onAdvance = {},
                    onCancel = {}
                )
                DialogManager.start(lockedSession)
                return true
            }

            val greeting = "Hey, I don't think I know you yet... Word around ${cust.district} is you've got new product. Got a free sample so I can test the quality?"
            val session = DialogSession(
                player = player,
                theme = theme,
                rawSpeakerName = cust.name,
                rawText = greeting,
                rawOptions = listOf(
                    "Offer Free Sample",
                    "Ask What They Like",
                    "Leave (Nevermind)"
                ),
                origin = player.location.clone(),
                onSelectOption = { idx ->
                    when (idx) {
                        0 -> {
                            val sampleItem = findSampleForPlayer(player)
                            if (sampleItem != null) {
                                openFreeSampleGui(player, cust, npcEntity, sampleItem, npcLocation)
                            } else {
                                NpcVoiceManager.speak(player, voiceType, cust.name, npcLocation)
                                player.sendMessage(
                                    Component.text("[${cust.name}] ", cust.status.color, TextDecoration.BOLD)
                                        .append(Component.text("You don't have a Bud, Baggie, or Jar in your inventory to sample! Come back with one.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                                )
                            }
                        }
                        1 -> {
                            NpcVoiceManager.speak(player, voiceType, cust.name, npcLocation)
                            val prefDialog = DialogSession(
                                player = player,
                                theme = theme,
                                rawSpeakerName = cust.name,
                                rawText = "I mostly like ${cust.favoriteStrain.displayName} with ${cust.preferredEffects.joinToString(" or ")} effects (${cust.status.preferredMinRarity.displayName}+ quality). Bring me a free sample!",
                                rawOptions = listOf("Leave (Got it)"),
                                origin = player.location.clone(),
                                onSelectOption = {},
                                onAdvance = {},
                                onCancel = {}
                            )
                            DialogManager.start(prefDialog)
                        }
                    }
                },
                onAdvance = {},
                onCancel = {}
            )
            DialogManager.start(session)
            return true
        }

        // 3. Customer is UNLOCKED -> Direct Street Deal Dialog!
        val greeting = "Hey ${player.name}! Good seeing you around ${cust.district}. Got any ${cust.favoriteStrain.displayName} on you right now, or should I text your phone later?"
        val session = DialogSession(
            player = player,
            theme = theme,
            rawSpeakerName = cust.name,
            rawText = greeting,
            rawOptions = listOf(
                "Offer a Deal (Sell Product)",
                "Ask Preferences & Budget",
                "Leave (Nevermind)"
            ),
            origin = player.location.clone(),
            onSelectOption = { idx ->
                when (idx) {
                    0 -> {
                        val hand = player.inventory.itemInMainHand
                        if (FarmingItems.isPackagedProduct(hand)) {
                            StreetSaleManager.openStreetDealForCustomer(player, cust, npcLocation)
                        } else {
                            NpcVoiceManager.speak(player, voiceType, cust.name, npcLocation)
                            player.sendMessage(
                                Component.text("[${cust.name}] ", cust.status.color, TextDecoration.BOLD)
                                    .append(Component.text("Hold a packaged Baggie, 5x Jar, or 20x Brick in your main hand first!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                            )
                        }
                    }
                    1 -> {
                        NpcVoiceManager.speak(player, voiceType, cust.name, npcLocation)
                        val infoDialog = DialogSession(
                            player = player,
                            theme = theme,
                            rawSpeakerName = cust.name,
                            rawText = "I'm ${cust.status.displayName} — favorite strain is ${cust.favoriteStrain.displayName} (${cust.preferredEffects.joinToString(", ")}), and I prefer ${cust.status.preferredMinRarity.displayName}+ quality.",
                            rawOptions = listOf("Leave (Got it)"),
                            origin = player.location.clone(),
                            onSelectOption = {},
                            onAdvance = {},
                            onCancel = {}
                        )
                        DialogManager.start(infoDialog)
                    }
                }
            },
            onAdvance = {},
            onCancel = {}
        )
        DialogManager.start(session)
        return true
    }

    private fun findSampleForPlayer(player: Player): ItemStack? {
        val hand = player.inventory.itemInMainHand
        if (isSampleItem(hand)) return hand
        return player.inventory.contents.firstOrNull { isSampleItem(it) }
    }

    private fun completeScheduledOrderHandoff(player: Player, ord: CustomerOrder, handoffLoc: Location) {
        val uuid = player.uniqueId
        val reqKind = if (ord.isJar) CustomItemKind.JAR else CustomItemKind.BAGGIE
        if (!consumeOrderItems(player, reqKind, ord.strain, ord.isCustomMix, ord.quantity)) {
            val unitLbl = if (ord.isJar) "Jar(s)" else "Baggie(s)"
            val mixTxt = if (ord.isCustomMix) "Mixed " else ""
            player.sendMessage(
                Component.text("[${ord.customerName}] ", ACCENT, TextDecoration.BOLD)
                    .append(Component.text("You don't have ${ord.quantity}x $mixTxt${ord.strain.displayName} $unitLbl in your inventory yet!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            return
        }

        val voiceType = if (ord.customerStatus == LivingStatus.LUXURY) NpcVoiceType.VIP else NpcVoiceManager.voiceForJob("citizen", ord.customerName)
        NpcVoiceManager.speak(player, voiceType, ord.customerName, handoffLoc)

        ord.state = OrderState.COMPLETED
        saveOrders()
        PhoneNotificationManager.removeByRef(uuid, ord.orderId)
        AerialMapManager.clearAutoOrderRouteIfMatches(player, ord.orderId)
        syncTopOrderGps(player)

        val finalPay = ord.askingPrice
        if (MoneyHook.isVaultConnected()) {
            MoneyEffectManager.depositCashWithEffect(player, finalPay)
        } else {
            MoneyEffectManager.triggerEffect(player, MoneySlot.CASH, finalPay)
        }
        DialogManager.refreshPlayerNow(player)

        playSound(player, "minecraft:entity.player.levelup", 1.45f)
        handoffLoc.world?.spawnParticle(Particle.HAPPY_VILLAGER, handoffLoc.clone().add(0.0, 1.7, 0.0), 14, 0.35, 0.3, 0.35)
        val cashStr = MoneyHook.formatCurrency(finalPay, DialogConfig.moneyHud.currencySymbol, false)
        com.northcity.dialog.progression.RankManager.addXp(player, 40, "Scheduled Order")
        NpcLifeManager.addTrust(player.uniqueId, ord.customerId, 12)
        NpcNetworkManager.recordCompletedDeal(player.uniqueId)

        val referralStarted = NpcNetworkManager.checkAndTriggerInPersonReferral(
            player = player,
            speakerNpcId = ord.customerId,
            speakerName = ord.customerName,
            npcLocation = handoffLoc
        ) {
            finishOrderAndWalkBack(ord)
        }
        if (!referralStarted) {
            finishOrderAndWalkBack(ord)
        }
        player.sendMessage(
            Component.text("[Order Completed] ", GREEN, TextDecoration.BOLD)
                .append(Component.text("Delivered ${ord.quantity}x ${ord.productName} to ${ord.customerName} for ", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                .append(Component.text(cashStr, GREEN, TextDecoration.BOLD))
        )
    }

    private fun generateCustomerOrdersForOnlinePlayers() {
        if (!DialogConfig.phone.enabled) return
        for (player in Bukkit.getOnlinePlayers()) {
            val uuid = player.uniqueId
            val listed = ProductCatalogManager.getListedProducts(uuid)
            if (listed.isEmpty()) continue
            if (getActiveOrders(uuid).size >= 6) continue

            val unlocked = unlockedCustomersOf(uuid)
            if (unlocked.isEmpty()) continue

            val busyCustomerIds = DealerManager.allAssignedCustomerIds(uuid) +
                getActiveOrders(uuid).map { it.customerId }.toSet()
            val candidates = allCustomers().filter { it.id in unlocked && it.id !in busyCustomerIds }
            if (candidates.isEmpty()) continue

            val cust = candidates[rng.nextInt(candidates.size)]
            val eligibleProducts = if (cust.allowedStrains.isNotEmpty()) {
                listed.filter { it.baseStrain in cust.allowedStrains }
            } else {
                listed
            }
            if (eligibleProducts.isEmpty()) continue
            val chosenProduct = eligibleProducts[rng.nextInt(eligibleProducts.size)]
            createOrderForCustomer(player, cust, chosenProduct)
        }
    }

    fun forceTestOrder(player: Player): CustomerOrder? {
        val listed = ProductCatalogManager.getListedProducts(player.uniqueId)
        val prod = listed.firstOrNull() ?: ProductCatalogManager.getProducts(player.uniqueId).first()
        val unlocked = unlockedCustomersOf(player.uniqueId)
        val cust = allCustomers().firstOrNull { it.id in unlocked } ?: allCustomers().firstOrNull() ?: return null
        return createOrderForCustomer(player, cust, prod)
    }

    private fun createOrderForCustomer(player: Player, cust: CustomerProfile, prod: PlayerProductEntry): CustomerOrder {
        val status = cust.status
        val custMaxBudget = cust.maxBudget.coerceAtLeast(status.minBudget + 20.0)
        val isJar = status.prefersJar && custMaxBudget >= 240.0 && rng.nextDouble() < 0.50
        val unitBase = FarmingItems.calculatePackagedUnitValue(
            isJar = isJar,
            strain = prod.baseStrain,
            rarity = status.preferredMinRarity,
            mixed = prod.isCustomMix
        )
        // Quantity is chosen up front by the NPC so the base offer fits comfortably under their maxBudget (leaving room to negotiate!)
        val maxAffordableQty = ((custMaxBudget * 0.85) / unitBase.coerceAtLeast(15.0)).toInt().coerceIn(1, if (isJar) 2 else 5)
        val minQty = if (!isJar && custMaxBudget >= 150.0 && maxAffordableQty >= 2) 2 else 1
        val qty = if (maxAffordableQty <= minQty) minQty else minQty + rng.nextInt(maxAffordableQty - minQty + 1)
        val rawOffer = kotlin.math.round(unitBase * qty * (0.98 + rng.nextDouble() * 0.12))
        val offerCash = rawOffer.coerceIn((status.minBudget * 0.65).coerceAtLeast(25.0), kotlin.math.round(custMaxBudget * 0.82))

        val orderId = "ord_" + UUID.randomUUID().toString().substring(0, 6)
        val day = PlayerTimeManager.getDay(player.uniqueId)
        val ord = CustomerOrder(
            orderId = orderId,
            playerUuid = player.uniqueId,
            customerId = cust.id,
            customerName = cust.name,
            customerStatus = status,
            productId = prod.productId,
            productName = prod.displayName,
            strain = prod.baseStrain,
            isCustomMix = prod.isCustomMix,
            isJar = isJar,
            quantity = qty,
            offerCash = offerCash,
            askingPrice = offerCash,
            maxBudget = custMaxBudget,
            createdDay = day
        )
        orders[orderId] = ord
        saveOrders()

        val unitLbl = if (isJar) "Jar(s)" else "Baggie(s)"
        val cashStr = MoneyHook.formatCurrency(offerCash, DialogConfig.moneyHud.currencySymbol, false)
        PhoneNotificationManager.pushNotification(
            playerUuid = player.uniqueId,
            kind = NotificationKind.CUSTOMER_ORDER,
            sender = cust.name,
            title = "Wants ${qty}x ${prod.displayName} $unitLbl ($cashStr)",
            body = "${cust.name} (${status.displayName} • ${cust.district}) wants ${qty}x ${prod.displayName} $unitLbl for $cashStr. Click to negotiate price & schedule meetup!",
            refId = orderId
        )
        return ord
    }

    fun adjustOrderAskingPrice(orderId: String, delta: Double): Boolean {
        val ord = orders[orderId] ?: return false
        if (ord.state != OrderState.PENDING_SCHEDULE) return false
        val minP = 10.0
        val maxP = (ord.maxBudget * 3.0 + 300.0).coerceAtLeast(1000.0)
        ord.askingPrice = (ord.askingPrice + delta).coerceIn(minP, maxP)
        return true
    }

    fun getOrInitTargetTick(worldTime: Long, ord: CustomerOrder): Long {
        if (ord.targetMeetupTick >= 0L) return ord.targetMeetupTick
        val cur = DayPeriod.normalizeTick(worldTime)
        val curPeriod = DayPeriod.current(cur)
        val next = curPeriod.entriesOrDefaultTick(cur)
        ord.targetMeetupTick = next
        return next
    }

    private fun DayPeriod.entriesOrDefaultTick(curNorm: Long): Long {
        return when {
            curNorm + 1000L < 23_000L -> ((curNorm / 1000L) + 1L) * 1000L
            else -> curNorm.coerceAtMost(23_500L)
        }
    }

    fun previewWalkInfo(player: Player, ord: CustomerOrder): String {
        val cust = getCustomer(ord.customerId)
        val regId = cust?.effectiveRegionId()?.ifBlank { "city" } ?: "city"
        val startLoc = cust?.let { getCustomerOriginLocation(it, player.world.name) }
        val targetTick = getOrInitTargetTick(PlayerTimeManager.getTickOfDay(player.uniqueId), ord)
        val targetStr = DayPeriod.formatClock12(targetTick)
        if (startLoc == null) {
            return "Time: $targetStr | Region: $regId"
        }
        val sampleSpot = SupplierManager.pickMeetupSpotForRegion(player.world.name, regId, startLoc)?.toLocation()
        if (sampleSpot == null) {
            return "Time: $targetStr | Region: $regId"
        }
        val path = WaypointGraph.findPathBetweenLocations(startLoc, sampleSpot)
        val dist = WaypointGraph.totalDistance(path, startFrom = startLoc)
        val speedBpt = DialogConfig.phone.meetupWalkSpeedBpt.coerceIn(0.08, 0.45)
        val travelTicks = ((dist / speedBpt) * 1.15).toLong().coerceAtLeast(40L) + 100L
        val depTick = (targetTick - travelTicks).coerceAtLeast(PlayerTimeManager.getTickOfDay(player.uniqueId))
        val depStr = DayPeriod.formatClock12(depTick)
        return "Time: $targetStr | ~${dist.toInt()}m walk (Leaves @$depStr)"
    }

    fun forceTestWalkingOrder(player: Player, customerId: String? = null): CustomerOrder? {
        val cust = if (!customerId.isNullOrBlank()) {
            getCustomer(customerId)
        } else {
            getCustomer("dr_nadia") ?: allCustomers().firstOrNull()
        } ?: return null

        unlockCustomer(player.uniqueId, cust.id)
        val prod = ProductCatalogManager.getListedProducts(player.uniqueId).firstOrNull()
            ?: ProductCatalogManager.getProducts(player.uniqueId).first()
        val ord = createOrderForCustomer(player, cust, prod)
        val curNorm = PlayerTimeManager.getTickOfDay(player.uniqueId)
        val curPeriod = DayPeriod.current(curNorm)
        ord.targetMeetupTick = (curNorm + 400L).coerceAtMost(curPeriod.endTick - 40L).coerceAtLeast(curNorm + 20L)
        scheduleOrderMeetup(player, ord.orderId, curPeriod)
        return ord
    }

    fun adjustOrderTargetHour(player: Player, orderId: String, deltaHours: Int): Boolean {
        val ord = orders[orderId] ?: return false
        if (ord.state != OrderState.PENDING_SCHEDULE) return false
        val cur = PlayerTimeManager.getTickOfDay(player.uniqueId)
        val baseTick = getOrInitTargetTick(cur, ord)
        val proposed = (baseTick + deltaHours * 1000L).coerceIn(0L, 23_000L)
        // Cannot pick a past hour today!
        val minAllowed = ((cur / 1000L) * 1000L).coerceIn(0L, 23_000L)
        if (proposed < minAllowed) {
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            return false
        }
        ord.targetMeetupTick = proposed
        return true
    }

    fun computeOrderAcceptanceChance(ord: CustomerOrder): Int {
        if (ord.askingPrice > ord.maxBudget) return 0
        val base = ord.offerCash.coerceAtLeast(1.0)
        val ceiling = ord.maxBudget.coerceAtLeast(base + 1.0)
        if (ord.askingPrice <= base) return 99
        val pctToCeiling = ((ord.askingPrice - base) / (ceiling - base)).coerceIn(0.0, 1.0)
        var chance = 95.0 - (pctToCeiling * 55.0)
        chance += (ord.strain.addictivenessPct * 0.18)
        return chance.roundToInt().coerceIn(15, 99)
    }

    fun declineOrder(player: Player, orderId: String): Boolean {
        val ord = orders[orderId] ?: return false
        if (ord.playerUuid != player.uniqueId) return false
        ord.state = OrderState.EXPIRED
        despawnOrderNpc(ord)
        saveOrders()
        PhoneNotificationManager.removeByRef(player.uniqueId, ord.orderId)
        AerialMapManager.clearAutoOrderRouteIfMatches(player, ord.orderId)
        syncTopOrderGps(player)
        DialogManager.refreshPlayerNow(player)
        playSound(player, "minecraft:ui.button.click", 0.85f)
        player.sendMessage(
            Component.text("[Phone] ", ACCENT, TextDecoration.BOLD)
                .append(Component.text("You declined ${ord.customerName}'s order for ${ord.quantity}x ${ord.productName}.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
        )
        return true
    }

    fun scheduleOrderMeetup(player: Player, orderId: String, period: DayPeriod): Boolean {
        val ord = orders[orderId] ?: return false
        if (ord.playerUuid != player.uniqueId || ord.state != OrderState.PENDING_SCHEDULE) return false

        val worldTime = PlayerTimeManager.getTickOfDay(player.uniqueId)
        if (!DayPeriod.canScheduleToday(worldTime, period)) {
            player.sendMessage(
                Component.text("[Phone] ", RED, TextDecoration.BOLD)
                    .append(Component.text("Cannot schedule ${period.displayName} (${period.timeRange}) — that period has already ended today!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            return false
        }

        val sym = DialogConfig.moneyHud.currencySymbol
        val askStr = MoneyHook.formatCurrency(ord.askingPrice, sym, false)

        // STRICT BUDGET CAP: If player gets greedy above the customer's maxBudget -> HARSH REJECTION!
        if (ord.askingPrice > ord.maxBudget) {
            ord.state = OrderState.EXPIRED
            saveOrders()
            PhoneNotificationManager.removeByRef(player.uniqueId, ord.orderId)
            playSound(player, "minecraft:entity.villager.no", 0.72f)
            val harshLines = listOf(
                "Are you out of your mind?! $askStr?! That's way beyond my budget — lose my number and don't waste my time!",
                "$askStr?! Who do you think you're ripping off?! Deal's completely dead — don't text me again!",
                "You've gotta be joking with $askStr! I can't afford greedy prices like that — get lost!",
                "Seriously, $askStr?! That's robbery! Forget the whole order, I'll buy from someone else!"
            )
            val harshMsg = harshLines[rng.nextInt(harshLines.size)]
            player.sendMessage(
                Component.text("[${ord.customerName}] ", RED, TextDecoration.BOLD)
                    .append(Component.text(harshMsg, NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            PhoneNotificationManager.pushNotification(
                playerUuid = player.uniqueId,
                kind = NotificationKind.INFO,
                sender = ord.customerName,
                title = "Order Refused (Too Greedy!)",
                body = harshMsg
            )
            return true
        }

        val acceptChance = computeOrderAcceptanceChance(ord)
        if (rng.nextInt(100) >= acceptChance) {
            ord.state = OrderState.EXPIRED
            saveOrders()
            PhoneNotificationManager.removeByRef(player.uniqueId, ord.orderId)
            playSound(player, "minecraft:entity.villager.no", 0.85f)
            player.sendMessage(
                Component.text("[${ord.customerName}] ", RED, TextDecoration.BOLD)
                    .append(Component.text("Nah, $askStr is too steep for me today. Deal's off!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            return true
        }

        val cust = getCustomer(ord.customerId)
        val startLoc = cust?.let { getCustomerOriginLocation(it, player.world.name) } ?: player.location
        val resolvedDest = if (cust != null) {
            resolveMeetupDestination(cust, player.world, startLoc)
        } else {
            SupplierManager.pickMeetupSpotForRegion(player.world.name, null, startLoc)?.toLocation()?.let {
                ResolvedMeetupDestination(null, "Meetup Spot", it, "spot_any")
            }
        }
        if (resolvedDest == null) {
            player.sendMessage(Component.text("[Meetup] No valid meetup location found! Ask an admin to add meetup spots in /ncadmin.", RED))
            return false
        }

        val destLoc = resolvedDest.location
        val path = WaypointGraph.findPathBetweenLocations(startLoc, destLoc)
        val distBlocks = WaypointGraph.totalDistance(path, startFrom = startLoc)
        val speedBpt = DialogConfig.phone.meetupWalkSpeedBpt.coerceIn(0.08, 0.45)
        // Travel ticks = distance / speed + 15% routing overhead + 100 ticks (5s) arrival buffer
        val travelTicks = ((distBlocks / speedBpt) * 1.15).toLong().coerceAtLeast(40L) + 100L
        val estWalkSec = (travelTicks / 20L).toInt().coerceAtLeast(3)

        val curNorm = DayPeriod.normalizeTick(worldTime)
        val chosenTargetTick = if (ord.targetMeetupTick >= 0L && DayPeriod.current(ord.targetMeetupTick) == period) {
            ord.targetMeetupTick.coerceAtLeast(curNorm + 20L)
        } else {
            period.defaultMeetupTick.coerceAtLeast(curNorm + 20L).coerceAtMost(period.endTick - 200L)
        }
        val departTick = (chosenTargetTick - travelTicks).coerceAtLeast(curNorm)

        ord.scheduledPeriod = period
        ord.targetMeetupTick = chosenTargetTick
        ord.departAtTick = departTick
        ord.walkSpeedBpt = speedBpt
        ord.walkPhase = MeetupWalkPhase.WAITING_DEPART
        ord.estimatedWalkSeconds = estWalkSec
        ord.estimatedDistanceBlocks = distBlocks
        ord.totalPathLength = distBlocks.coerceAtLeast(1.0)
        ord.meetupSpotId = resolvedDest.spotId
        ord.meetupWorld = destLoc.world.name
        ord.meetupX = destLoc.x
        ord.meetupY = destLoc.y
        ord.meetupZ = destLoc.z
        ord.meetupLabel = resolvedDest.label
        ord.originX = startLoc.x
        ord.originY = startLoc.y
        ord.originZ = startLoc.z
        ord.notifiedDeparted = false
        ord.notifiedArrival = false
        ord.state = OrderState.SCHEDULED
        saveOrders()

        val timeStr = DayPeriod.formatClock12(chosenTargetTick)
        val depStr = DayPeriod.formatClock12(departTick)
        val cashStr = MoneyHook.formatCurrency(ord.askingPrice, DialogConfig.moneyHud.currencySymbol, false)
        val spotDesc = "'${resolvedDest.label}' (X:${destLoc.blockX}, Y:${destLoc.blockY}, Z:${destLoc.blockZ})"

        player.sendMessage(
            Component.text("[Meetup Agreed!] ", GREEN, TextDecoration.BOLD)
                .append(Component.text("${ord.customerName} accepted $cashStr! ", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                .append(Component.text("${period.displayName} @ $timeStr", period.color, TextDecoration.BOLD))
                .append(Component.text(" at $spotDesc. Leaves on foot @ $depStr (${distBlocks.toInt()}m walk, ~${estWalkSec}s).", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
        )
        playSound(player, "minecraft:entity.experience_orb.pickup", 1.35f)

        if (curNorm >= departTick) {
            beginOrderWalk(player, ord)
        }
        syncTopOrderGps(player)
        DialogManager.refreshPlayerNow(player)
        return true
    }

    private fun privateKeyFor(ord: CustomerOrder): String =
        "nc_priv_${ord.playerUuid.toString().take(6)}_${ord.orderId.lowercase()}"

    private fun globalKeysForCustomer(customerId: String): List<String> {
        val out = mutableListOf<String>()
        val cust = getCustomer(customerId)
        cust?.lifeNpcId?.takeIf { it.isNotBlank() }?.let { out.add("nc_life_${it.lowercase()}") }
        out.add("nc_life_${customerId.lowercase()}")
        for (sc in spawnedCustomers.values) {
            if (sc.customerId.equals(customerId, ignoreCase = true)) {
                out.add(sc.fancyKey)
            }
        }
        return out.distinct()
    }

    private fun hideGlobalCustomerForPlayer(player: Player, customerId: String) {
        for (gKey in globalKeysForCustomer(customerId)) {
            FancyNpcsHook.hideNpcForPlayer(gKey, player)
        }
    }

    private fun restoreGlobalCustomerForPlayer(playerUuid: UUID, customerId: String) {
        val p = Bukkit.getPlayer(playerUuid) ?: return
        if (!p.isOnline) return
        for (gKey in globalKeysForCustomer(customerId)) {
            FancyNpcsHook.showNpcForPlayer(gKey, p)
        }
    }

    private fun beginOrderWalk(player: Player?, ord: CustomerOrder) {
        val destLoc = ord.meetupLocation() ?: return
        val cust = getCustomer(ord.customerId)
        ord.walkPhase = MeetupWalkPhase.WALKING_TO_MEETUP
        ord.walkStartedMs = System.currentTimeMillis()
        saveOrders()

        if (!ord.notifiedDeparted && player != null && player.isOnline) {
            ord.notifiedDeparted = true
            PhoneNotificationManager.pushNotification(
                playerUuid = player.uniqueId,
                kind = NotificationKind.INFO,
                sender = ord.customerName,
                title = "On My Way to ${ord.meetupLabel}",
                body = "Leaving now on foot (~${ord.estimatedDistanceBlocks.toInt()}m walk, ETA ~${ord.estimatedWalkSeconds}s). Meet me at X:${destLoc.blockX}, Z:${destLoc.blockZ}!",
                refId = ord.orderId
            )
        }

        if (player != null && player.isOnline) {
            hideGlobalCustomerForPlayer(player, ord.customerId)
        }

        val startLoc = cust?.let { getCustomerOriginLocation(it, destLoc.world.name) } ?: ord.originLocation() ?: destLoc
        val path = WaypointGraph.findPathBetweenLocations(startLoc, destLoc).toMutableList()
        ord.totalPathLength = WaypointGraph.totalDistance(path, startFrom = startLoc).coerceAtLeast(1.0)
        ord.originX = startLoc.x
        ord.originY = startLoc.y
        ord.originZ = startLoc.z

        val privKey = privateKeyFor(ord)
        if (FancyNpcsHook.getManagedByKey(privKey) == null) {
            val hex = String.format(Locale.US, "#%06X", ord.customerStatus.color.value())
            val npc = FancyNpcsHook.spawnManagedNpc(
                key = privKey,
                role = ManagedNpcRole.ORDER_MEETUP,
                refId = ord.orderId,
                displayName = ord.customerName,
                miniMessageName = "<$hex><bold>${ord.customerName}",
                jobId = "citizen",
                location = startLoc,
                skin = cust?.skin ?: "",
                stealable = false,
                turnToPlayer = false,
                privateOwnerUuid = ord.playerUuid
            )
            ord.spawnedEntityUuid = npc.entityUuid
        }
        activeWalks[ord.orderId] = ActiveOrderWalk(
            fancyKey = privKey,
            waypoints = path,
            index = 0,
            returningHome = false,
            lastX = startLoc.x,
            lastZ = startLoc.z
        )
    }

    private fun finishOrderAndWalkBack(ord: CustomerOrder) {
        ord.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
        ord.holoUuid = null

        val privKey = privateKeyFor(ord)
        val managed = FancyNpcsHook.getManagedByKey(privKey)
        val cust = getCustomer(ord.customerId)
        val returnLoc = cust?.let { getCustomerOriginLocation(it, ord.meetupWorld) } ?: ord.originLocation()

        if (managed != null && returnLoc != null && managed.location.world == returnLoc.world) {
            val backPath = WaypointGraph.findPathBetweenLocations(managed.location, returnLoc).toMutableList()
            ord.walkPhase = MeetupWalkPhase.WALKING_BACK
            activeWalks[ord.orderId] = ActiveOrderWalk(
                fancyKey = privKey,
                waypoints = backPath,
                index = 0,
                returningHome = true,
                lastX = managed.location.x,
                lastZ = managed.location.z
            )
            return
        }

        despawnOrderNpc(ord)
    }

    private fun tickScheduledMeetups() {
        val nowMs = System.currentTimeMillis()
        val graceTicks = DialogConfig.phone.meetupGraceTicks

        val backIter = activeWalks.entries.iterator()
        while (backIter.hasNext()) {
            val (oid, walk) = backIter.next()
            if (!walk.returningHome) continue
            val managed = FancyNpcsHook.getManagedByKey(walk.fancyKey)
            val ordRef = orders[oid]
            if (managed == null || walk.index >= walk.waypoints.size) {
                FancyNpcsHook.removeManagedNpc(walk.fancyKey)
                if (ordRef != null) restoreGlobalCustomerForPlayer(ordRef.playerUuid, ordRef.customerId)
                backIter.remove()
                continue
            }
            val targetPt = walk.waypoints[walk.index]
            if (targetPt.world != managed.location.world) {
                FancyNpcsHook.removeManagedNpc(walk.fancyKey)
                if (ordRef != null) restoreGlobalCustomerForPlayer(ordRef.playerUuid, ordRef.customerId)
                backIter.remove()
                continue
            }
            val dx = targetPt.x - managed.location.x
            val dz = targetPt.z - managed.location.z
            if (dx * dx + dz * dz <= 2.2 * 2.2) {
                if (walk.index < walk.waypoints.size - 1) {
                    walk.index++
                    walk.stuckTicks = 0
                } else {
                    FancyNpcsHook.removeManagedNpc(walk.fancyKey)
                    if (ordRef != null) restoreGlobalCustomerForPlayer(ordRef.playerUuid, ordRef.customerId)
                    backIter.remove()
                }
                continue
            }
            FancyNpcsHook.stepMoveTowards(walk.fancyKey, targetPt, DialogConfig.phone.meetupWalkSpeedBpt * 2.0)
            val movedSq = (managed.location.x - walk.lastX) * (managed.location.x - walk.lastX) +
                (managed.location.z - walk.lastZ) * (managed.location.z - walk.lastZ)
            walk.lastX = managed.location.x
            walk.lastZ = managed.location.z
            if (movedSq < 0.0008) {
                walk.stuckTicks += 2
                if (walk.stuckTicks >= 50) {
                    FancyNpcsHook.removeManagedNpc(walk.fancyKey)
                    if (ordRef != null) restoreGlobalCustomerForPlayer(ordRef.playerUuid, ordRef.customerId)
                    backIter.remove()
                }
            } else {
                walk.stuckTicks = 0
            }
        }

        for (ord in orders.values.toList()) {
            if (ord.state != OrderState.SCHEDULED) continue
            val player = Bukkit.getPlayer(ord.playerUuid) ?: continue
            val curDay = PlayerTimeManager.getDay(ord.playerUuid)
            val curNorm = PlayerTimeManager.getTickOfDay(ord.playerUuid)
            val targetPeriod = ord.scheduledPeriod ?: continue
            val expiryTick = (targetPeriod.endTick + graceTicks).coerceAtMost(PlayerTimeManager.SLEEP_STOP_TICK)

            if (curDay > ord.createdDay || (ord.walkPhase != MeetupWalkPhase.WALKING_TO_MEETUP && curNorm > expiryTick)) {
                ord.state = OrderState.EXPIRED
                finishOrderAndWalkBack(ord)
                saveOrders()
                PhoneNotificationManager.removeByRef(ord.playerUuid, ord.orderId)
                AerialMapManager.clearAutoOrderRouteIfMatches(player, ord.orderId)
                syncTopOrderGps(player)
                DialogManager.refreshPlayerNow(player)
                PhoneNotificationManager.pushNotification(
                    playerUuid = ord.playerUuid,
                    kind = NotificationKind.INFO,
                    sender = ord.customerName,
                    title = "Missed Meetup (${targetPeriod.displayName})",
                    body = "You missed our ${targetPeriod.displayName} meetup for ${ord.quantity}x ${ord.productName}. Heading back now."
                )
                continue
            }

            if (ord.walkPhase == MeetupWalkPhase.WAITING_DEPART) {
                val depTick = if (ord.departAtTick >= 0L) ord.departAtTick else targetPeriod.startTick
                if (curNorm >= depTick) {
                    beginOrderWalk(player, ord)
                }
                continue
            }

            val destLoc = ord.meetupLocation() ?: continue
            val cust = getCustomer(ord.customerId)

            if (ord.walkPhase == MeetupWalkPhase.WALKING_TO_MEETUP) {
                var walk = activeWalks[ord.orderId]
                if (walk == null || walk.returningHome) {
                    beginOrderWalk(player, ord)
                    walk = activeWalks[ord.orderId] ?: continue
                }
                val managed = FancyNpcsHook.getManagedByKey(walk.fancyKey)
                if (managed == null) {
                    val elapsedSec = ((nowMs - ord.walkStartedMs) / 1000.0).coerceAtLeast(0.0)
                    val walked = elapsedSec * (ord.walkSpeedBpt * 20.0)
                    if (walked >= ord.totalPathLength) {
                        val hex = String.format(Locale.US, "#%06X", ord.customerStatus.color.value())
                        val npc = FancyNpcsHook.spawnManagedNpc(
                            key = walk.fancyKey,
                            role = ManagedNpcRole.ORDER_MEETUP,
                            refId = ord.orderId,
                            displayName = ord.customerName,
                            miniMessageName = "<$hex><bold>${ord.customerName}",
                            jobId = "citizen",
                            location = destLoc,
                            skin = cust?.skin ?: "",
                            stealable = false,
                            turnToPlayer = true,
                            privateOwnerUuid = ord.playerUuid
                        )
                        ord.spawnedEntityUuid = npc.entityUuid
                        onCustomerArrivedAtMeetup(player, ord, destLoc)
                    }
                    continue
                }

                val targetPt = walk.waypoints.getOrNull(walk.index) ?: destLoc
                val dx = targetPt.x - managed.location.x
                val dz = targetPt.z - managed.location.z
                if (dx * dx + dz * dz <= 1.9 * 1.9) {
                    if (walk.index < walk.waypoints.size - 1) {
                        walk.index++
                        walk.stuckTicks = 0
                    } else {
                        FancyNpcsHook.moveManagedNpc(walk.fancyKey, destLoc)
                        activeWalks.remove(ord.orderId)
                        onCustomerArrivedAtMeetup(player, ord, destLoc)
                    }
                    continue
                }
                val finalDx = destLoc.x - managed.location.x
                val finalDz = destLoc.z - managed.location.z
                if (finalDx * finalDx + finalDz * finalDz <= 2.2 * 2.2) {
                    activeWalks.remove(ord.orderId)
                    onCustomerArrivedAtMeetup(player, ord, destLoc)
                    continue
                }

                FancyNpcsHook.stepMoveTowards(walk.fancyKey, targetPt, ord.walkSpeedBpt * 2.0)
                val movedSq = (managed.location.x - walk.lastX) * (managed.location.x - walk.lastX) +
                    (managed.location.z - walk.lastZ) * (managed.location.z - walk.lastZ)
                walk.lastX = managed.location.x
                walk.lastZ = managed.location.z
                if (movedSq < 0.0008) {
                    walk.stuckTicks += 2
                    if (walk.stuckTicks >= 60) {
                        walk.stuckTicks = 0
                        if (walk.index < walk.waypoints.size - 1) {
                            walk.index++
                            FancyNpcsHook.moveManagedNpc(walk.fancyKey, walk.waypoints[walk.index])
                        } else {
                            FancyNpcsHook.moveManagedNpc(walk.fancyKey, destLoc)
                            activeWalks.remove(ord.orderId)
                            onCustomerArrivedAtMeetup(player, ord, destLoc)
                        }
                    }
                } else {
                    walk.stuckTicks = 0
                }
                continue
            }

            if (ord.walkPhase == MeetupWalkPhase.ARRIVED && tickCounter % 30 == 0) {
                val privKey = privateKeyFor(ord)
                if (FancyNpcsHook.getManagedByKey(privKey) == null) {
                    hideGlobalCustomerForPlayer(player, ord.customerId)
                    val hex = String.format(Locale.US, "#%06X", ord.customerStatus.color.value())
                    val npc = FancyNpcsHook.spawnManagedNpc(
                        key = privKey,
                        role = ManagedNpcRole.ORDER_MEETUP,
                        refId = ord.orderId,
                        displayName = ord.customerName,
                        miniMessageName = "<$hex><bold>${ord.customerName}",
                        jobId = "citizen",
                        location = destLoc,
                        skin = cust?.skin ?: "",
                        stealable = false,
                        turnToPlayer = true,
                        privateOwnerUuid = ord.playerUuid
                    )
                    ord.spawnedEntityUuid = npc.entityUuid
                }
                val holo = ord.holoUuid?.let { Bukkit.getEntity(it) as? TextDisplay }
                if (holo == null || !holo.isValid) {
                    spawnMeetupWaitingHolo(player, ord, destLoc)
                }
            }
        }
    }

    private fun onCustomerArrivedAtMeetup(player: Player, ord: CustomerOrder, destLoc: Location) {
        ord.walkPhase = MeetupWalkPhase.ARRIVED
        saveOrders()
        spawnMeetupWaitingHolo(player, ord, destLoc)
        syncTopOrderGps(player)
        DialogManager.refreshPlayerNow(player)
        if (!ord.notifiedArrival) {
            ord.notifiedArrival = true
            val cashStr = MoneyHook.formatCurrency(ord.askingPrice, DialogConfig.moneyHud.currencySymbol, false)
            PhoneNotificationManager.pushNotification(
                playerUuid = player.uniqueId,
                kind = NotificationKind.INFO,
                sender = ord.customerName,
                title = "Arrived at ${ord.meetupLabel}!",
                body = "I'm here at '${ord.meetupLabel}' (X:${destLoc.blockX}, Y:${destLoc.blockY}, Z:${destLoc.blockZ}) with $cashStr cash ready!",
                refId = ord.orderId
            )
            playSound(player, "minecraft:block.note_block.pling", 1.35f)
        }
    }

    private fun spawnMeetupWaitingHolo(player: Player, ord: CustomerOrder, spawnLoc: Location) {
        ord.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
        if (!spawnLoc.world.isChunkLoaded(spawnLoc.blockX shr 4, spawnLoc.blockZ shr 4)) return
        val unitLbl = if (ord.isJar) "Jar" else "Baggie"
        val cashStr = MoneyHook.formatCurrency(ord.askingPrice, DialogConfig.moneyHud.currencySymbol, false)
        val holo = spawnLoc.world.spawn(spawnLoc.clone().add(0.0, 2.35, 0.0), TextDisplay::class.java) { td ->
            SafeStorage.tagManagedDisplay(td)
            td.isVisibleByDefault = false
            td.billboard = Display.Billboard.CENTER
            td.isShadowed = true
            td.backgroundColor = Color.fromARGB(185, 16, 18, 24)
            td.text(
                Component.text("${ord.customerName} (Meetup)", ord.customerStatus.color, TextDecoration.BOLD)
                    .append(Component.newline())
                    .append(Component.text("Wants: ${ord.quantity}x ${ord.productName} $unitLbl", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                    .append(Component.newline())
                    .append(Component.text("Paying $cashStr • [Right-Click to Hand Over]", GREEN, TextDecoration.BOLD))
            )
        }
        player.showEntity(plugin, holo)
        ord.holoUuid = holo.uniqueId
    }

    private fun despawnOrderNpc(ord: CustomerOrder) {
        activeWalks.remove(ord.orderId)
        FancyNpcsHook.removeManagedNpc(privateKeyFor(ord))
        FancyNpcsHook.removeManagedNpc("nc_ord_${ord.orderId}")
        restoreGlobalCustomerForPlayer(ord.playerUuid, ord.customerId)
        ord.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
        ord.spawnedEntityUuid = null
        ord.holoUuid = null
    }

    fun handleOrderMeetupInteract(player: Player, orderId: String, npcLocation: Location) {
        val ord = orders[orderId] ?: return
        if (player.uniqueId != ord.playerUuid) {
            player.sendMessage(Component.text("[${ord.customerName}] I'm waiting for my supplier, not you.", RED))
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            return
        }
        val cust = getCustomer(ord.customerId) ?: CustomerProfile(
            ord.customerId, ord.customerName, "North City", ord.customerStatus, ord.strain, listOf(ord.strain.baseEffect), ord.maxBudget
        )
        openCustomerDialog(player, cust, null, npcLocation, specificOrder = ord)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val uid = event.player.uniqueId
        for (ord in orders.values) {
            if (ord.playerUuid == uid && ord.spawnedEntityUuid != null) {
                despawnOrderNpc(ord)
            }
        }
    }

    private fun consumeOrderItems(
        player: Player,
        reqKind: CustomItemKind,
        strain: StrainType,
        requireMixed: Boolean,
        needed: Int
    ): Boolean {
        val contents = player.inventory.contents
        var avail = 0
        for (item in contents) {
            if (item == null || item.type == Material.AIR) continue
            if (FarmingItems.getKind(item) != reqKind) continue
            if (FarmingItems.getStrain(item) != strain) continue
            if (requireMixed && !FarmingItems.isMixed(item)) continue
            avail += item.amount
        }
        if (avail < needed) return false

        var rem = needed
        for (slot in contents.indices) {
            val item = contents[slot] ?: continue
            if (FarmingItems.getKind(item) != reqKind) continue
            if (FarmingItems.getStrain(item) != strain) continue
            if (requireMixed && !FarmingItems.isMixed(item)) continue
            if (item.amount <= rem) {
                rem -= item.amount
                player.inventory.setItem(slot, null)
            } else {
                item.amount -= rem
                rem = 0
            }
            if (rem <= 0) break
        }
        return true
    }

    private fun playSound(player: Player, id: String, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key(id), Sound.Source.MASTER, 0.7f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }

    private fun loadCustomers() {
        customers.clear()
        if (!customersFile.exists()) {
            customersFile.parentFile?.mkdirs()
            customersFile.writeText(DEFAULT_CUSTOMERS_YML, Charsets.UTF_8)
        }
        val yaml = YamlConfiguration.loadConfiguration(customersFile)
        val root = yaml.getConfigurationSection("customers") ?: return
        for (id in root.getKeys(false)) {
            val s = root.getConfigurationSection(id) ?: continue
            val fav = StrainType.parse(s.getString("favorite-strain")) ?: StrainType.OG_KUSH
            val prefs = s.getStringList("preferred-effects").ifEmpty { listOf(fav.baseEffect, "Energizing") }
            val status = LivingStatus.parse(s.getString("living-status"))
            val customMax = s.getDouble("max-budget", status.maxBudget).coerceAtLeast(status.minBudget)
            customers[id.lowercase()] = CustomerProfile(
                id = id.lowercase(),
                name = s.getString("name") ?: id,
                district = s.getString("district") ?: "North City",
                status = status,
                favoriteStrain = fav,
                preferredEffects = prefs,
                maxBudget = customMax,
                skin = s.getString("skin") ?: "",
                regionId = (s.getString("region-id") ?: "").trim().lowercase(),
                lifeNpcId = s.getString("life-npc-id")?.takeIf { it.isNotBlank() }?.lowercase(),
                allowedStrains = s.getStringList("allowed-strains").mapNotNull { StrainType.parse(it) }
            )
        }
    }

    private fun loadUnlocks() {
        unlockedByPlayer.clear()
        val yaml = SafeStorage.loadYaml(unlocksFile)
        val root = yaml.getConfigurationSection("players") ?: return
        for (uuidStr in root.getKeys(false)) {
            val uuid = runCatching { UUID.fromString(uuidStr) }.getOrNull() ?: continue
            val set = ConcurrentHashMap.newKeySet<String>()
            set.addAll(root.getStringList(uuidStr).map { it.lowercase() })
            unlockedByPlayer[uuid] = set
        }
    }

    private fun saveUnlocks() {
        if (!::unlocksFile.isInitialized) return
        val yaml = YamlConfiguration()
        for ((uuid, set) in unlockedByPlayer) {
            yaml.set("players.$uuid", set.sorted())
        }
        SafeStorage.saveYamlAsync(unlocksFile, yaml)
    }

    private fun loadOrders() {
        orders.clear()
        if (!::ordersFile.isInitialized) return
        val yaml = SafeStorage.loadYaml(ordersFile)
        val root = yaml.getConfigurationSection("orders") ?: return
        for (oid in root.getKeys(false)) {
            val s = root.getConfigurationSection(oid) ?: continue
            val playerUuid = runCatching { UUID.fromString(s.getString("player-uuid") ?: "") }.getOrNull() ?: continue
            val strain = StrainType.parse(s.getString("strain")) ?: continue
            val state = runCatching { OrderState.valueOf(s.getString("state") ?: "EXPIRED") }.getOrDefault(OrderState.EXPIRED)
            if (state != OrderState.PENDING_SCHEDULE && state != OrderState.SCHEDULED) continue
            val offer = s.getDouble("offer-cash", 50.0)
            orders[oid] = CustomerOrder(
                orderId = oid,
                playerUuid = playerUuid,
                customerId = s.getString("customer-id") ?: continue,
                customerName = s.getString("customer-name") ?: "Customer",
                customerStatus = LivingStatus.parse(s.getString("status")),
                productId = s.getString("product-id") ?: strain.id,
                productName = s.getString("product-name") ?: strain.displayName,
                strain = strain,
                isCustomMix = s.getBoolean("custom-mix", false),
                isJar = s.getBoolean("jar", false),
                quantity = s.getInt("quantity", 1).coerceAtLeast(1),
                offerCash = offer,
                askingPrice = s.getDouble("asking-price", offer),
                maxBudget = s.getDouble("max-budget", LivingStatus.parse(s.getString("status")).maxBudget),
                createdDay = s.getLong("created-day", 0L),
                scheduledPeriod = DayPeriod.parse(s.getString("period")),
                targetMeetupTick = s.getLong("target-tick", -1L),
                departAtTick = s.getLong("depart-tick", -1L),
                walkSpeedBpt = s.getDouble("walk-speed", DialogConfig.phone.meetupWalkSpeedBpt),
                walkPhase = runCatching { MeetupWalkPhase.valueOf(s.getString("walk-phase") ?: "WAITING_DEPART") }.getOrDefault(MeetupWalkPhase.WAITING_DEPART),
                estimatedWalkSeconds = s.getInt("est-walk-sec", 0),
                estimatedDistanceBlocks = s.getDouble("est-dist", 0.0),
                meetupSpotId = s.getString("spot-id"),
                meetupWorld = s.getString("meetup-world") ?: "",
                meetupX = s.getDouble("meetup-x", 0.0),
                meetupY = s.getDouble("meetup-y", 0.0),
                meetupZ = s.getDouble("meetup-z", 0.0),
                meetupLabel = s.getString("meetup-label") ?: "",
                originX = s.getDouble("origin-x", 0.0),
                originY = s.getDouble("origin-y", 0.0),
                originZ = s.getDouble("origin-z", 0.0),
                walkStartedMs = s.getLong("walk-started-ms", 0L),
                totalPathLength = s.getDouble("total-path-len", 0.0),
                state = state,
                notifiedDeparted = s.getBoolean("notified-departed", false),
                notifiedArrival = s.getBoolean("notified-arrival", false)
            )
        }
    }

    private fun saveOrders() {
        if (!::ordersFile.isInitialized) return
        val yaml = YamlConfiguration()
        for ((oid, ord) in orders) {
            if (ord.state != OrderState.PENDING_SCHEDULE && ord.state != OrderState.SCHEDULED) continue
            val p = "orders.$oid"
            yaml.set("$p.player-uuid", ord.playerUuid.toString())
            yaml.set("$p.customer-id", ord.customerId)
            yaml.set("$p.customer-name", ord.customerName)
            yaml.set("$p.status", ord.customerStatus.id)
            yaml.set("$p.product-id", ord.productId)
            yaml.set("$p.product-name", ord.productName)
            yaml.set("$p.strain", ord.strain.id)
            yaml.set("$p.custom-mix", ord.isCustomMix)
            yaml.set("$p.jar", ord.isJar)
            yaml.set("$p.quantity", ord.quantity)
            yaml.set("$p.offer-cash", ord.offerCash)
            yaml.set("$p.asking-price", ord.askingPrice)
            yaml.set("$p.max-budget", ord.maxBudget)
            yaml.set("$p.created-day", ord.createdDay)
            yaml.set("$p.period", ord.scheduledPeriod?.id)
            yaml.set("$p.target-tick", ord.targetMeetupTick)
            yaml.set("$p.depart-tick", ord.departAtTick)
            yaml.set("$p.walk-speed", ord.walkSpeedBpt)
            yaml.set("$p.walk-phase", ord.walkPhase.name)
            yaml.set("$p.est-walk-sec", ord.estimatedWalkSeconds)
            yaml.set("$p.est-dist", ord.estimatedDistanceBlocks)
            yaml.set("$p.spot-id", ord.meetupSpotId)
            yaml.set("$p.meetup-world", ord.meetupWorld)
            yaml.set("$p.meetup-x", ord.meetupX)
            yaml.set("$p.meetup-y", ord.meetupY)
            yaml.set("$p.meetup-z", ord.meetupZ)
            yaml.set("$p.meetup-label", ord.meetupLabel)
            yaml.set("$p.origin-x", ord.originX)
            yaml.set("$p.origin-y", ord.originY)
            yaml.set("$p.origin-z", ord.originZ)
            yaml.set("$p.walk-started-ms", ord.walkStartedMs)
            yaml.set("$p.total-path-len", ord.totalPathLength)
            yaml.set("$p.state", ord.state.name)
            yaml.set("$p.notified-departed", ord.notifiedDeparted)
            yaml.set("$p.notified-arrival", ord.notifiedArrival)
        }
        SafeStorage.saveYamlAsync(ordersFile, yaml)
    }

    private fun loadSpawnedCustomers() {
        spawnedCustomers.clear()
        val yaml = SafeStorage.loadYaml(spawnedFile)
        val root = yaml.getConfigurationSection("npcs") ?: return
        for (uidStr in root.getKeys(false)) {
            val uid = runCatching { UUID.fromString(uidStr) }.getOrNull() ?: continue
            val s = root.getConfigurationSection(uidStr) ?: continue
            val cid = s.getString("customer-id")?.lowercase() ?: continue
            val w = s.getString("world") ?: continue
            val fKey = s.getString("fancy-key") ?: "nc_cust_${cid}_${s.getDouble("x").toInt()}_${s.getDouble("z").toInt()}".replace("-", "n")
            spawnedCustomers[uid] = SpawnedCustomerNpc(
                entityUuid = uid,
                fancyKey = fKey,
                customerId = cid,
                skin = s.getString("skin") ?: "",
                worldName = w,
                x = s.getDouble("x"),
                y = s.getDouble("y"),
                z = s.getDouble("z"),
                yaw = s.getDouble("yaw", 0.0).toFloat()
            )
        }
    }

    private fun saveSpawnedCustomers() {
        if (!::spawnedFile.isInitialized) return
        val yaml = YamlConfiguration()
        for ((uid, rec) in spawnedCustomers) {
            val p = "npcs.$uid"
            yaml.set("$p.fancy-key", rec.fancyKey)
            yaml.set("$p.customer-id", rec.customerId)
            yaml.set("$p.skin", rec.skin)
            yaml.set("$p.world", rec.worldName)
            yaml.set("$p.x", rec.x)
            yaml.set("$p.y", rec.y)
            yaml.set("$p.z", rec.z)
            yaml.set("$p.yaw", rec.yaw.toDouble())
        }
        SafeStorage.saveYamlAsync(spawnedFile, yaml)
    }

    private val DEFAULT_CUSTOMERS_YML = """
        # ====================================================================
        # North City — Region 1: Rustside (Starter Poor District — OG Kush Only)
        # 10 Low-Budget Residents ($65-$95) + 2 Higher-Budget Buyers ($170-$185)
        # ====================================================================
        customers:
          dr_nadia:
            name: "Dr. Nadia Karim"
            district: "Rustside"
            region-id: "rustside"
            life-npc-id: "dr_nadia"
            skin: "nc_dr_nadia.png"
            living-status: "LOW"
            max-budget: 95
            favorite-strain: "og_kush"
            allowed-strains: ["og_kush"]
            preferred-effects: ["Calming", "Refreshing"]
          nurse_omar:
            name: "Nurse Omar Haddad"
            district: "Rustside"
            region-id: "rustside"
            life-npc-id: "nurse_omar"
            skin: "nc_nurse_omar.png"
            living-status: "LOW"
            max-budget: 88
            favorite-strain: "og_kush"
            allowed-strains: ["og_kush"]
            preferred-effects: ["Calming", "Energizing"]
          mech_victor:
            name: "Victor Russo"
            district: "Rustside"
            region-id: "rustside"
            life-npc-id: "mech_victor"
            skin: "nc_mech_victor.png"
            living-status: "LOW"
            max-budget: 90
            favorite-strain: "og_kush"
            allowed-strains: ["og_kush"]
            preferred-effects: ["Calming", "Athletic"]
          chef_mateo:
            name: "Chef Mateo Cruz"
            district: "Rustside"
            region-id: "rustside"
            life-npc-id: "chef_mateo"
            skin: "nc_chef_mateo.png"
            living-status: "LOW"
            max-budget: 92
            favorite-strain: "og_kush"
            allowed-strains: ["og_kush"]
            preferred-effects: ["Calming", "Calorie-Dense"]
          barista_chloe:
            name: "Chloe Bennett"
            district: "Rustside"
            region-id: "rustside"
            life-npc-id: "barista_chloe"
            skin: "nc_barista_chloe.png"
            living-status: "LOW"
            max-budget: 80
            favorite-strain: "og_kush"
            allowed-strains: ["og_kush"]
            preferred-effects: ["Calming", "Refreshing"]
          banker_arthur:
            name: "Arthur Sterling"
            district: "Rustside"
            region-id: "rustside"
            life-npc-id: "banker_arthur"
            skin: "nc_banker_arthur.png"
            living-status: "LOW"
            max-budget: 95
            favorite-strain: "og_kush"
            allowed-strains: ["og_kush"]
            preferred-effects: ["Calming", "Thought-Provoking"]
          lawyer_sofia:
            name: "Sofia Al-Mansoor"
            district: "Rustside"
            region-id: "rustside"
            life-npc-id: "lawyer_sofia"
            skin: "nc_lawyer_sofia.png"
            living-status: "LOW"
            max-budget: 94
            favorite-strain: "og_kush"
            allowed-strains: ["og_kush"]
            preferred-effects: ["Calming", "Bright-Eyed"]
          courier_devon:
            name: "Devon Brooks"
            district: "Rustside"
            region-id: "rustside"
            life-npc-id: "courier_devon"
            skin: "nc_courier_devon.png"
            living-status: "LOW"
            max-budget: 72
            favorite-strain: "og_kush"
            allowed-strains: ["og_kush"]
            preferred-effects: ["Calming", "Sneaky"]
          janitor_hank:
            name: "Hank Kowalski"
            district: "Rustside"
            region-id: "rustside"
            life-npc-id: "janitor_hank"
            skin: "nc_janitor_hank.png"
            living-status: "LOW"
            max-budget: 65
            favorite-strain: "og_kush"
            allowed-strains: ["og_kush"]
            preferred-effects: ["Calming", "Foggy"]
          dj_zara:
            name: "Zara Novak"
            district: "Rustside"
            region-id: "rustside"
            life-npc-id: "dj_zara"
            skin: "nc_dj_zara.png"
            living-status: "LOW"
            max-budget: 85
            favorite-strain: "og_kush"
            allowed-strains: ["og_kush"]
            preferred-effects: ["Calming", "Tropic Thunder"]
          pawn_sal:
            name: "Sal Moretti"
            district: "Rustside"
            region-id: "rustside"
            life-npc-id: "pawn_sal"
            skin: "nc_pawn_sal.png"
            living-status: "MIDDLE"
            max-budget: 185
            favorite-strain: "og_kush"
            allowed-strains: ["og_kush"]
            preferred-effects: ["Calming", "Refreshing"]
          foreman_elena:
            name: "Elena Rostova"
            district: "Rustside"
            region-id: "rustside"
            life-npc-id: "foreman_elena"
            skin: "nc_foreman_elena.png"
            living-status: "MIDDLE"
            max-budget: 170
            favorite-strain: "og_kush"
            allowed-strains: ["og_kush"]
            preferred-effects: ["Calming", "Energizing"]
    """.trimIndent() + "\n"
}
