package com.northcity.dialog.phone

import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.farming.CustomItemKind
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.farming.ProductRarity
import com.northcity.dialog.farming.StrainType
import com.northcity.dialog.npc.NpcLifeManager
import com.northcity.dialog.npc.NpcRole
import com.northcity.dialog.npc.NpcVoiceManager
import com.northcity.dialog.npc.NpcVoiceType
import com.northcity.dialog.sales.DealerManager
import com.northcity.dialog.session.DialogManager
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
import org.bukkit.entity.EntityType
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.entity.Villager
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.inventory.EquipmentSlot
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
    val npcUuid: UUID,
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
    val customerId: String,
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
    private val orders = ConcurrentHashMap<String, CustomerOrder>()
    private val sampleCooldowns = ConcurrentHashMap<String, Long>()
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
        Bukkit.getPluginManager().registerEvents(this, plugin)

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickCounter++
            tickScheduledMeetups()
            if (tickCounter % 3 == 0) {
                ensureCustomerHolograms()
            }
            if (tickCounter % 120 == 0) {
                val now = System.currentTimeMillis()
                sampleCooldowns.entries.removeIf { it.value < now }
                orders.entries.removeIf { (_, o) -> o.state == OrderState.COMPLETED || o.state == OrderState.EXPIRED }
            }
            val orderInterval = DialogConfig.phone.customerOrderIntervalSeconds.coerceAtLeast(15)
            if (tickCounter % orderInterval == 0) {
                generateCustomerOrdersForOnlinePlayers()
            }
        }, 20L, 20L)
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
            sc.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
            sc.holoUuid = null
        }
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
                merged[prof.id.lowercase()] = CustomerProfile(
                    id = prof.id.lowercase(),
                    name = prof.name,
                    district = "North City",
                    status = LivingStatus.MIDDLE,
                    favoriteStrain = StrainType.OG_KUSH,
                    preferredEffects = listOf("Calming", "Energizing")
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

    fun getOrder(orderId: String?): CustomerOrder? =
        if (orderId.isNullOrBlank()) null else orders[orderId]

    fun getActiveOrders(playerUuid: UUID): List<CustomerOrder> =
        orders.values.filter { it.playerUuid == playerUuid && (it.state == OrderState.PENDING_SCHEDULE || it.state == OrderState.SCHEDULED) }

    fun isOrderNpc(entity: LivingEntity): Boolean =
        entity.persistentDataContainer.has(orderNpcKey, PersistentDataType.STRING)

    fun spawnCustomerNpc(location: Location, customerId: String): SpawnedCustomerNpc? {
        val cust = getCustomer(customerId) ?: return null
        val villager = location.world.spawnEntity(location, EntityType.VILLAGER) as Villager
        villager.profession = Villager.Profession.NONE
        villager.setAI(false)
        villager.isSilent = true
        villager.isInvulnerable = true
        villager.isCollidable = false
        villager.isPersistent = true
        villager.removeWhenFarAway = false
        villager.customName(Component.text(cust.name, cust.status.color, TextDecoration.BOLD))
        villager.isCustomNameVisible = false
        villager.setRotation(location.yaw, 0f)
        villager.persistentDataContainer.set(customerNpcKey, PersistentDataType.STRING, cust.id)
        villager.persistentDataContainer.set(StealManager.stealableKey, PersistentDataType.BYTE, 1.toByte())

        val rec = SpawnedCustomerNpc(
            entityUuid = villager.uniqueId,
            customerId = cust.id,
            worldName = location.world.name,
            x = location.x,
            y = location.y,
            z = location.z,
            yaw = location.yaw
        )
        spawnedCustomers[rec.entityUuid] = rec
        spawnCustomerHolo(rec, cust)
        saveSpawnedCustomers()
        return rec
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
        Bukkit.getEntity(target.entityUuid)?.remove()
        target.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
        saveSpawnedCustomers()
        return target
    }

    private fun ensureCustomerHolograms() {
        for (rec in spawnedCustomers.values) {
            val cust = getCustomer(rec.customerId) ?: continue
            val loc = rec.toLocation() ?: continue
            if (!loc.world.isChunkLoaded(loc.blockX shr 4, loc.blockZ shr 4)) continue
            val ent = Bukkit.getEntity(rec.entityUuid) as? LivingEntity
            if (ent == null || !ent.isValid) continue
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

    fun openFreeSampleGui(player: Player, customer: CustomerProfile, npc: LivingEntity, sampleStack: ItemStack) {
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
        val holder = FreeSampleHolder(customer, npc.uniqueId, strain, rarity, mixed, kind, effects, chance)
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
        NpcVoiceManager.speak(player, voiceType, customer.name, npc.location)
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

                val voiceType = if (holder.customer.status == LivingStatus.LUXURY) NpcVoiceType.VIP else NpcVoiceManager.voiceForJob("citizen", holder.customer.name)
                val npcEnt = Bukkit.getEntity(holder.npcUuid) as? LivingEntity
                NpcVoiceManager.speak(player, voiceType, holder.customer.name, npcEnt?.location)

                val roll = rng.nextInt(100)
                if (roll < holder.successChance) {
                    unlockCustomer(player.uniqueId, holder.customer.id)
                    playSound(player, "minecraft:entity.player.levelup", 1.4f)
                    npcEnt?.world?.spawnParticle(Particle.HAPPY_VILLAGER, npcEnt.eyeLocation.add(0.0, 0.2, 0.0), 14, 0.3, 0.25, 0.3)
                    PhoneNotificationManager.pushNotification(
                        playerUuid = player.uniqueId,
                        kind = NotificationKind.INFO,
                        sender = holder.customer.name,
                        title = "Customer Unlocked!",
                        body = "Loved that ${holder.sampleStrain.displayName} sample! Hit me up anytime — I'll send orders to your phone, or assign me to one of your dealers."
                    )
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

    private fun generateCustomerOrdersForOnlinePlayers() {
        if (!DialogConfig.phone.enabled) return
        for (player in Bukkit.getOnlinePlayers()) {
            val uuid = player.uniqueId
            val listed = ProductCatalogManager.getListedProducts(uuid)
            if (listed.isEmpty()) continue
            if (getActiveOrders(uuid).size >= 4) continue

            val unlocked = unlockedCustomersOf(uuid)
            if (unlocked.isEmpty()) continue

            val busyCustomerIds = DealerManager.allAssignedCustomerIds(uuid) +
                getActiveOrders(uuid).map { it.customerId }.toSet()
            val candidates = allCustomers().filter { it.id in unlocked && it.id !in busyCustomerIds }
            if (candidates.isEmpty()) continue

            val cust = candidates[rng.nextInt(candidates.size)]
            val chosenProduct = listed[rng.nextInt(listed.size)]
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
        val isJar = status.prefersJar && rng.nextDouble() < 0.55
        val unitBase = FarmingItems.calculatePackagedUnitValue(
            isJar = isJar,
            strain = prod.baseStrain,
            rarity = status.preferredMinRarity,
            mixed = prod.isCustomMix
        )
        val maxAffordableQty = (status.maxBudget / unitBase.coerceAtLeast(15.0)).toInt().coerceIn(1, if (isJar) 2 else 5)
        val qty = if (maxAffordableQty <= 1) 1 else 1 + rng.nextInt(maxAffordableQty)
        val tierBonus = 1.05 + (status.ordinal * 0.06) + (rng.nextDouble() * 0.08)
        val offerCash = kotlin.math.round(unitBase * qty * tierBonus).coerceIn(status.minBudget * 0.7, status.maxBudget * 1.4)

        val orderId = "ord_" + UUID.randomUUID().toString().substring(0, 6)
        val day = player.world.fullTime / 24_000L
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
        val maxP = (ord.offerCash * 2.5 + 300.0).coerceAtLeast(500.0)
        ord.askingPrice = (ord.askingPrice + delta).coerceIn(minP, maxP)
        return true
    }

    fun computeOrderAcceptanceChance(ord: CustomerOrder): Int {
        val base = ord.offerCash.coerceAtLeast(1.0)
        val ratio = ord.askingPrice / base
        var chance = when {
            ratio <= 0.95 -> 99.0
            ratio <= 1.05 -> 94.0
            ratio <= 1.25 -> 94.0 - (ratio - 1.05) * 160.0
            ratio <= 1.55 -> 62.0 - (ratio - 1.25) * 155.0
            else -> 15.0 - (ratio - 1.55) * 35.0
        }
        chance += (ord.strain.addictivenessPct * 0.22)
        chance += (ord.customerStatus.ordinal * 3.0)
        return chance.roundToInt().coerceIn(5, 99)
    }

    fun scheduleOrderMeetup(player: Player, orderId: String, period: DayPeriod): Boolean {
        val ord = orders[orderId] ?: return false
        if (ord.playerUuid != player.uniqueId || ord.state != OrderState.PENDING_SCHEDULE) return false

        val worldTime = player.world.time
        if (!DayPeriod.canScheduleToday(worldTime, period)) {
            player.sendMessage(
                Component.text("[Phone] ", RED, TextDecoration.BOLD)
                    .append(Component.text("Cannot schedule ${period.displayName} (${period.timeRange}) — that period has already ended today!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            return false
        }

        val acceptChance = computeOrderAcceptanceChance(ord)
        if (rng.nextInt(100) >= acceptChance) {
            ord.state = OrderState.EXPIRED
            PhoneNotificationManager.removeByRef(player.uniqueId, ord.orderId)
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            val askStr = MoneyHook.formatCurrency(ord.askingPrice, DialogConfig.moneyHud.currencySymbol, false)
            player.sendMessage(
                Component.text("[${ord.customerName}] ", RED, TextDecoration.BOLD)
                    .append(Component.text("$askStr is way too steep for me! Deal's off.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            return true
        }

        val spot = SupplierManager.pickRandomMeetupSpot(player.world.name)
        ord.scheduledPeriod = period
        ord.meetupSpotId = spot?.id
        ord.state = OrderState.SCHEDULED
        saveOrders()

        val spotDesc = if (spot != null) {
            "'${spot.label}' (X:${spot.x.toInt()}, Y:${spot.y.toInt()}, Z:${spot.z.toInt()})"
        } else {
            "your nearby meetup area (Admin: add spots with /ncdialog meetup add <id>)"
        }

        val cashStr = MoneyHook.formatCurrency(ord.askingPrice, DialogConfig.moneyHud.currencySymbol, false)
        player.sendMessage(
            Component.text("[Meetup Agreed!] ", GREEN, TextDecoration.BOLD)
                .append(Component.text("${ord.customerName} accepted $cashStr for ", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                .append(Component.text("${period.displayName} (${period.timeRange})", period.color, TextDecoration.BOLD))
                .append(Component.text(" at $spotDesc!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
        )
        playSound(player, "minecraft:entity.experience_orb.pickup", 1.35f)

        if (DayPeriod.current(worldTime) == period) {
            spawnOrderCustomer(player, ord)
        }
        return true
    }

    private fun tickScheduledMeetups() {
        for (ord in orders.values.toList()) {
            if (ord.state != OrderState.SCHEDULED) continue
            val player = Bukkit.getPlayer(ord.playerUuid) ?: continue
            val curDay = player.world.fullTime / 24_000L
            val curPeriod = DayPeriod.current(player.world.time)
            val targetPeriod = ord.scheduledPeriod ?: continue

            if (curDay > ord.createdDay || curPeriod.order > targetPeriod.order) {
                ord.state = OrderState.EXPIRED
                despawnOrderNpc(ord)
                PhoneNotificationManager.removeByRef(ord.playerUuid, ord.orderId)
                PhoneNotificationManager.pushNotification(
                    playerUuid = ord.playerUuid,
                    kind = NotificationKind.INFO,
                    sender = ord.customerName,
                    title = "Missed Meetup (${targetPeriod.displayName})",
                    body = "You missed our ${targetPeriod.displayName} meetup for ${ord.quantity}x ${ord.productName}. Catch me next time."
                )
                continue
            }

            if (curPeriod == targetPeriod) {
                val alive = ord.spawnedEntityUuid?.let { Bukkit.getEntity(it)?.isValid } == true
                if (!alive) {
                    spawnOrderCustomer(player, ord)
                }
            }
        }
    }

    private fun spawnOrderCustomer(player: Player, ord: CustomerOrder) {
        despawnOrderNpc(ord)
        val spot = SupplierManager.getMeetupSpot(ord.meetupSpotId)
        val spawnLoc: Location = spot?.toLocation() ?: player.location.clone().add(3.0, 0.0, 3.0)
        if (!spawnLoc.world.isChunkLoaded(spawnLoc.blockX shr 4, spawnLoc.blockZ shr 4)) return

        val npc = spawnLoc.world.spawnEntity(spawnLoc, EntityType.VILLAGER) as Villager
        npc.profession = Villager.Profession.NONE
        npc.setAI(false)
        npc.isSilent = true
        npc.isInvulnerable = true
        npc.isCollidable = false
        npc.isPersistent = false
        npc.customName(Component.text(ord.customerName, ord.customerStatus.color, TextDecoration.BOLD))
        npc.isCustomNameVisible = false
        npc.persistentDataContainer.set(orderNpcKey, PersistentDataType.STRING, ord.orderId)

        val unitLbl = if (ord.isJar) "Jar" else "Baggie"
        val cashStr = MoneyHook.formatCurrency(ord.askingPrice, DialogConfig.moneyHud.currencySymbol, false)
        val holo = spawnLoc.world.spawn(spawnLoc.clone().add(0.0, 2.35, 0.0), TextDisplay::class.java) { td ->
            SafeStorage.tagManagedDisplay(td)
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

        ord.spawnedEntityUuid = npc.uniqueId
        ord.holoUuid = holo.uniqueId

        if (!ord.notifiedArrival) {
            ord.notifiedArrival = true
            player.sendMessage(
                Component.text("[${ord.customerName}] ", GREEN, TextDecoration.BOLD)
                    .append(Component.text("I'm waiting at the meetup spot (X:${spawnLoc.blockX}, Y:${spawnLoc.blockY}, Z:${spawnLoc.blockZ}) with $cashStr!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
        }
    }

    private fun despawnOrderNpc(ord: CustomerOrder) {
        ord.spawnedEntityUuid?.let { Bukkit.getEntity(it)?.remove() }
        ord.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
        ord.spawnedEntityUuid = null
        ord.holoUuid = null
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onInteractOrderOrCustomerNpc(event: PlayerInteractEntityEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        val living = event.rightClicked as? LivingEntity ?: return
        val player = event.player
        if (player.isSneaking || StealManager.isStealing(player.uniqueId) || DialogManager.get(player.uniqueId) != null) return

        val orderId = living.persistentDataContainer.get(orderNpcKey, PersistentDataType.STRING)
        if (orderId != null) {
            event.isCancelled = true
            val ord = orders[orderId] ?: return
            if (player.uniqueId != ord.playerUuid) {
                player.sendMessage(Component.text("[${ord.customerName}] I'm waiting for my supplier, not you.", RED))
                playSound(player, "minecraft:entity.villager.no", 0.9f)
                return
            }

            val reqKind = if (ord.isJar) CustomItemKind.JAR else CustomItemKind.BAGGIE
            if (!consumeOrderItems(player, reqKind, ord.strain, ord.isCustomMix, ord.quantity)) {
                val unitLbl = if (ord.isJar) "Jar(s)" else "Baggie(s)"
                val mixTxt = if (ord.isCustomMix) "Mixed " else ""
                player.sendMessage(
                    Component.text("[${ord.customerName}] ", ACCENT, TextDecoration.BOLD)
                        .append(Component.text("You don't have ${ord.quantity}x $mixTxt${ord.strain.displayName} $unitLbl in your inventory!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
                playSound(player, "minecraft:entity.villager.no", 0.9f)
                return
            }

            val voiceType = if (ord.customerStatus == LivingStatus.LUXURY) NpcVoiceType.VIP else NpcVoiceManager.voiceForJob("citizen", ord.customerName)
            NpcVoiceManager.speak(player, voiceType, ord.customerName, living.location)

            ord.state = OrderState.COMPLETED
            despawnOrderNpc(ord)
            saveOrders()
            PhoneNotificationManager.removeByRef(player.uniqueId, ord.orderId)

            val finalPay = ord.askingPrice
            if (MoneyHook.isVaultConnected()) {
                MoneyEffectManager.depositCashWithEffect(player, finalPay)
            } else {
                MoneyEffectManager.triggerEffect(player, MoneySlot.CASH, finalPay)
            }
            DialogManager.refreshPlayerNow(player)

            playSound(player, "minecraft:entity.player.levelup", 1.45f)
            player.world.spawnParticle(Particle.HAPPY_VILLAGER, player.location.add(0.0, 1.5, 0.0), 14, 0.35, 0.3, 0.35)
            val cashStr = MoneyHook.formatCurrency(finalPay, DialogConfig.moneyHud.currencySymbol, false)
            com.northcity.dialog.progression.RankManager.addXp(player, 40, "Scheduled Order")
            player.sendMessage(
                Component.text("[Order Completed] ", GREEN, TextDecoration.BOLD)
                    .append(Component.text("Delivered ${ord.quantity}x ${ord.productName} to ${ord.customerName} for ", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                    .append(Component.text(cashStr, GREEN, TextDecoration.BOLD))
            )
            return
        }

        val custId = living.persistentDataContainer.get(customerNpcKey, PersistentDataType.STRING) ?: return
        val cust = getCustomer(custId) ?: return
        val hand = player.inventory.itemInMainHand
        val unlocked = isCustomerUnlocked(player.uniqueId, cust.id)

        if (!unlocked) {
            event.isCancelled = true
            if (isSampleItem(hand)) {
                openFreeSampleGui(player, cust, living, hand)
            } else {
                val voiceType = if (cust.status == LivingStatus.LUXURY) NpcVoiceType.VIP else NpcVoiceManager.voiceForJob("citizen", cust.name)
                NpcVoiceManager.speak(player, voiceType, cust.name, living.location)
                player.sendMessage(
                    Component.text("[${cust.name}] ", cust.status.color, TextDecoration.BOLD)
                        .append(
                            Component.text(
                                "I don't know you yet. Hold a Bud or Baggie (${cust.favoriteStrain.displayName} / ${cust.preferredEffects.joinToString(", ")}) and right-click me to offer a Free Sample!",
                                NamedTextColor.WHITE
                            ).decoration(TextDecoration.BOLD, false)
                        )
                )
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onOrderOrCustomerDamage(event: EntityDamageEvent) {
        val living = event.entity as? LivingEntity ?: return
        if (isOrderNpc(living) || living.persistentDataContainer.has(customerNpcKey, PersistentDataType.STRING)) {
            event.isCancelled = true
        }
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
            customers[id.lowercase()] = CustomerProfile(
                id = id.lowercase(),
                name = s.getString("name") ?: id,
                district = s.getString("district") ?: "North City",
                status = LivingStatus.parse(s.getString("living-status")),
                favoriteStrain = fav,
                preferredEffects = prefs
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
                createdDay = s.getLong("created-day", 0L),
                scheduledPeriod = DayPeriod.parse(s.getString("period")),
                meetupSpotId = s.getString("spot-id"),
                state = state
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
            yaml.set("$p.created-day", ord.createdDay)
            yaml.set("$p.period", ord.scheduledPeriod?.id)
            yaml.set("$p.spot-id", ord.meetupSpotId)
            yaml.set("$p.state", ord.state.name)
        }
        SafeStorage.saveYamlAsync(ordersFile, yaml)
    }

    private fun loadSpawnedCustomers() {
        spawnedCustomers.clear()
        if (!spawnedFile.exists()) return
        val yaml = YamlConfiguration.loadConfiguration(spawnedFile)
        val root = yaml.getConfigurationSection("npcs") ?: return
        for (uidStr in root.getKeys(false)) {
            val uid = runCatching { UUID.fromString(uidStr) }.getOrNull() ?: continue
            val s = root.getConfigurationSection(uidStr) ?: continue
            val cid = s.getString("customer-id")?.lowercase() ?: continue
            val w = s.getString("world") ?: continue
            spawnedCustomers[uid] = SpawnedCustomerNpc(
                entityUuid = uid,
                customerId = cid,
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
            yaml.set("$p.customer-id", rec.customerId)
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
        # North City Customers Roster (customers.yml)
        # Players unlock customers by giving them a Free Sample matching their preferences!
        # Living Status Tiers: LOW | MIDDLE | UPPER | LUXURY
        # ====================================================================
        customers:
          kyle_cooley:
            name: "Kyle Cooley"
            district: "Motel Strip"
            living-status: "LOW"
            favorite-strain: "og_kush"
            preferred-effects: ["Calming", "Calorie-Dense"]
          austin_steiner:
            name: "Austin Steiner"
            district: "Motel Strip"
            living-status: "LOW"
            favorite-strain: "og_kush"
            preferred-effects: ["Calming", "Sneaky"]
          kathy_henderson:
            name: "Kathy Henderson"
            district: "Northtown"
            living-status: "LOW"
            favorite-strain: "sour_diesel"
            preferred-effects: ["Refreshing", "Energizing"]
          jessi_waters:
            name: "Jessi Waters"
            district: "Westville"
            living-status: "MIDDLE"
            favorite-strain: "green_crack"
            preferred-effects: ["Energizing", "Athletic"]
          beth_penn:
            name: "Beth Penn"
            district: "Northtown"
            living-status: "MIDDLE"
            favorite-strain: "og_kush"
            preferred-effects: ["Calming", "Gingeritis"]
          peter_file:
            name: "Peter File"
            district: "Westville"
            living-status: "MIDDLE"
            favorite-strain: "sour_diesel"
            preferred-effects: ["Refreshing", "Spicy"]
          greg_figgle:
            name: "Greg Figgle"
            district: "Downtown"
            living-status: "UPPER"
            favorite-strain: "green_crack"
            preferred-effects: ["Energizing", "Tropic Thunder"]
          donna_martin:
            name: "Donna Martin"
            district: "Downtown"
            living-status: "UPPER"
            favorite-strain: "granddaddy_purple"
            preferred-effects: ["Sedating", "Foggy"]
          ludwig_meyer:
            name: "Ludwig Meyer"
            district: "Downtown"
            living-status: "UPPER"
            favorite-strain: "sour_diesel"
            preferred-effects: ["Refreshing", "Bright-Eyed"]
          dean_webster:
            name: "Dean Webster"
            district: "Docks"
            living-status: "LUXURY"
            favorite-strain: "granddaddy_purple"
            preferred-effects: ["Sedating", "Thought-Provoking"]
          genghis_barn:
            name: "Genghis Barn"
            district: "Suburbia"
            living-status: "LUXURY"
            favorite-strain: "green_crack"
            preferred-effects: ["Energizing", "Athletic"]
          mrs_ming:
            name: "Mrs. Ming"
            district: "Uptown"
            living-status: "LUXURY"
            favorite-strain: "granddaddy_purple"
            preferred-effects: ["Sedating", "Calming"]
    """.trimIndent() + "\n"
}
