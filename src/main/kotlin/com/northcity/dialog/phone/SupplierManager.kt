package com.northcity.dialog.phone

import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.progression.RankManager
import com.northcity.dialog.progression.StreetRank
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.MoneyEffectManager
import com.northcity.dialog.session.MoneySlot
import com.northcity.dialog.shop.ShopManager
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
import org.bukkit.block.BlockFace
import org.bukkit.entity.ItemDisplay
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.util.Transformation
import org.joml.AxisAngle4f
import org.joml.Vector3f
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.io.File
import java.util.Random
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class SupplierItemOffer(
    val catalogId: String,
    val price: Double,
    val trustGain: Int
)

data class SupplierDefinition(
    val id: String,
    val name: String,
    val subtitle: String,
    val accentColor: TextColor,
    val items: List<SupplierItemOffer>
)

data class StashDropEntry(
    val catalogId: String,
    var amount: Int
)

data class ActiveSupplierMeetup(
    val supplierId: String,
    val playerUuid: UUID,
    val spotId: String,
    val spotLabel: String,
    val entityUuid: UUID,
    val holoUuid: UUID?,
    val expiresAtMs: Long
)

object SupplierManager : Listener {
    private val ACCENT = TextColor.color(0xFCC860)
    private val GREEN = TextColor.color(0x5BFF82)
    private val RED = TextColor.color(0xFF5E5E)

    private val suppliers = LinkedHashMap<String, SupplierDefinition>()
    private val stashes = ConcurrentHashMap<String, DeadDropStash>()
    private val meetupSpots = ConcurrentHashMap<String, MeetupSpot>()
    // Key: "stashId:playerUuid" -> list of dropped items waiting in that stash
    private val stashDrops = ConcurrentHashMap<String, MutableList<StashDropEntry>>()
    // Key: "playerUuid:supplierId" -> trust (0..100)
    private val supplierTrust = ConcurrentHashMap<String, Int>()
    // Active timed face-to-face supplier meetups keyed by "playerUuid:supplierId"
    private val activeMeetups = ConcurrentHashMap<String, ActiveSupplierMeetup>()
    private val orderDebounceMs = ConcurrentHashMap<UUID, Long>()
    private var tickCount: Int = 0

    private val rng = Random()
    private lateinit var plugin: Plugin
    lateinit var supplierMeetupKey: NamespacedKey
        private set
    lateinit var wallStashItemKey: NamespacedKey
        private set

    private lateinit var stashesFile: File
    private lateinit var spotsFile: File
    private lateinit var dropsFile: File
    private lateinit var trustFile: File
    private var tickTask: BukkitTask? = null

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.supplierMeetupKey = NamespacedKey(plugin, "nc_supplier_meetup")
        this.wallStashItemKey = NamespacedKey(plugin, "nc_wall_stash_placer")
        this.stashesFile = File(plugin.dataFolder, "stashes.yml")
        this.spotsFile = File(plugin.dataFolder, "meetup_spots.yml")
        this.dropsFile = File(plugin.dataFolder, "stash_drops.yml")
        this.trustFile = File(plugin.dataFolder, "supplier_trust.yml")

        initSuppliers()
        loadStashes()
        loadMeetupSpots()
        loadDrops()
        loadTrust()
        Bukkit.getPluginManager().registerEvents(this, plugin)

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickCount++
            tickActiveMeetups()
            if (tickCount % 3 == 0) {
                ensureWallStashDisplays()
            }
            if (tickCount % 120 == 0) {
                val now = System.currentTimeMillis()
                orderDebounceMs.entries.removeIf { now - it.value > 60_000L }
            }
        }, 20L, 20L)
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        for (m in activeMeetups.values) {
            FancyNpcsHook.removeManagedNpcByUuid(m.entityUuid)
            m.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
        }
        for (st in stashes.values) {
            st.displayUuid?.let { Bukkit.getEntity(it)?.remove() }
            st.displayUuid = null
        }
        activeMeetups.clear()
        saveStashes()
        saveMeetupSpots()
        saveDrops()
        saveTrust()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    private fun initSuppliers() {
        suppliers.clear()
        suppliers["albert"] = SupplierDefinition(
            id = "albert",
            name = "Albert Hoover",
            subtitle = "Botanical Seed Supplier",
            accentColor = TextColor.color(0x7CD676),
            items = listOf(
                SupplierItemOffer("og_kush_seed", 30.0, 6),
                SupplierItemOffer("sour_diesel_seed", 35.0, 7),
                SupplierItemOffer("green_crack_seed", 40.0, 8),
                SupplierItemOffer("granddaddy_purple_seed", 45.0, 9)
            )
        )
        suppliers["shirley"] = SupplierDefinition(
            id = "shirley",
            name = "Shirley Watts",
            subtitle = "Chemical Precursor Supplier",
            accentColor = TextColor.color(0x58C4F6),
            items = listOf(
                SupplierItemOffer("low_quality_pseudo", 60.0, 7),
                SupplierItemOffer("pseudo", 80.0, 9),
                SupplierItemOffer("high_quality_pseudo", 110.0, 11)
            )
        )
        suppliers["salvador"] = SupplierDefinition(
            id = "salvador",
            name = "Salvador Moreno",
            subtitle = "Exotic Botanical Supplier",
            accentColor = TextColor.color(0xC87DFF),
            items = listOf(
                SupplierItemOffer("coca_seed", 75.0, 10)
            )
        )
    }

    fun allSuppliers(): List<SupplierDefinition> = suppliers.values.toList()
    fun getSupplier(id: String?): SupplierDefinition? = if (id.isNullOrBlank()) null else suppliers[id.trim().lowercase()]
    fun supplierIds(): List<String> = suppliers.keys.sorted()

    // ==========================================================
    // 1. Admin Stash & Meetup Spot Management
    // ==========================================================
    fun allStashes(): List<DeadDropStash> = stashes.values.sortedBy { it.id }
    fun stashCount(): Int = stashes.size
    fun isStashAt(worldName: String, x: Int, y: Int, z: Int): Boolean =
        stashes.values.any { it.worldName.equals(worldName, ignoreCase = true) && it.x == x && it.y == y && it.z == z }
    fun allMeetupSpots(): List<MeetupSpot> = meetupSpots.values.sortedBy { it.id }
    fun meetupSpotCount(): Int = meetupSpots.size

    @Suppress("DEPRECATION")
    fun createWallStashPlacerItem(amount: Int = 1): ItemStack = ItemStack(Material.IRON_TRAPDOOR, amount).apply {
        editMeta { m ->
            m.setCustomModelData(1850)
            FarmingItems.applySchedule1Tooltip(
                meta = m,
                title = "Wall Dead-Drop Stash",
                subtitleText = "Admin Placement Tool",
                subtitleColor = ACCENT,
                description = "Place directly onto ANY wall side to mount an unbreakable 3D Schedule 1 Dead-Drop Stash box! Only Admins can remove it (Shift+Left-Click).",
                footer = "Unbreakable by players & explosions"
            )
            m.persistentDataContainer.set(wallStashItemKey, PersistentDataType.BYTE, 1.toByte())
        }
    }

    fun isWallStashPlacer(stack: ItemStack?): Boolean =
        stack?.itemMeta?.persistentDataContainer?.get(wallStashItemKey, PersistentDataType.BYTE) == 1.toByte()

    fun addStash(id: String, label: String, loc: Location, facing: String = "NORTH", wallMounted: Boolean = false): DeadDropStash {
        val clean = id.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "_")
        val rec = DeadDropStash(clean, label.ifBlank { clean }, loc.world.name, loc.blockX, loc.blockY, loc.blockZ, facing.uppercase(), wallMounted)
        stashes[clean] = rec
        if (wallMounted) {
            Bukkit.getScheduler().runTask(plugin, Runnable {
                loc.block.setType(Material.BARRIER, false)
                spawnWallStashDisplay(rec)
            })
        }
        saveStashes()
        return rec
    }

    fun pendingDropCountFor(playerUuid: UUID): Int {
        var count = 0
        for ((k, list) in stashDrops) {
            if (k.endsWith(":$playerUuid")) count += list.sumOf { it.amount }
        }
        return count
    }

    fun removeStash(id: String): Boolean {
        val cleanId = id.trim().lowercase()
        val rec = stashes.remove(cleanId) ?: return false
        rec.displayUuid?.let { Bukkit.getEntity(it)?.remove() }
        if (rec.wallMounted) {
            rec.blockLocation()?.block?.let { b ->
                if (b.type == Material.BARRIER) b.setType(Material.AIR, false)
            }
        }

        // Safety: Relocate any pending drops from the deleted stash to another stash (or deliver to online player)!
        val fallbackStash = stashes.values.firstOrNull { it.worldName.equals(rec.worldName, ignoreCase = true) } ?: stashes.values.firstOrNull()
        val affectedKeys = stashDrops.keys.filter { it.startsWith("$cleanId:") }
        for (oldKey in affectedKeys) {
            val drops = stashDrops.remove(oldKey) ?: continue
            val uuidStr = oldKey.substringAfter(":")
            val ownerUuid = runCatching { UUID.fromString(uuidStr) }.getOrNull() ?: continue
            if (fallbackStash != null) {
                val newKey = "${fallbackStash.id}:$ownerUuid"
                val dest = stashDrops.computeIfAbsent(newKey) { mutableListOf() }
                for (d in drops) {
                    val ex = dest.firstOrNull { it.catalogId == d.catalogId }
                    if (ex != null) ex.amount += d.amount else dest.add(d)
                }
                spawnWallStashDisplay(fallbackStash)
                PhoneNotificationManager.pushNotification(
                    playerUuid = ownerUuid,
                    kind = NotificationKind.STASH_DROP,
                    sender = "Dead-Drop Relay",
                    title = "Drop Relocated to ${fallbackStash.label}",
                    body = "Your old stash was closed — your package was safely moved to '${fallbackStash.label}' (X:${fallbackStash.x}, Y:${fallbackStash.y}, Z:${fallbackStash.z}).",
                    refId = fallbackStash.id
                )
            } else {
                Bukkit.getPlayer(ownerUuid)?.let { p ->
                    for (d in drops) {
                        Schedule1Catalog.createItem(d.catalogId, d.amount)?.let { stack ->
                            p.inventory.addItem(stack).values.forEach { p.world.dropItemNaturally(p.location, it) }
                        }
                    }
                    p.sendMessage(Component.text("[Stash] A stash containing your dead-drop was removed; your items were refunded directly to your inventory.", ACCENT))
                }
            }
        }
        saveDrops()
        saveStashes()
        return true
    }

    fun resetPlayer(playerUuid: UUID) {
        supplierTrust.keys.removeIf { it.startsWith("$playerUuid:") }
        stashDrops.keys.removeIf { it.endsWith(":$playerUuid") }
        val iter = activeMeetups.entries.iterator()
        while (iter.hasNext()) {
            val (_, m) = iter.next()
            if (m.playerUuid == playerUuid) {
                FancyNpcsHook.removeManagedNpcByUuid(m.entityUuid)
                m.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
                iter.remove()
            }
        }
        SupplierPaymentStashManager.resetPlayer(playerUuid)
        saveTrust()
        saveDrops()
    }

    private fun yawForWallFace(facing: String): Float = when (facing.uppercase()) {
        "NORTH" -> 0f
        "EAST" -> 90f
        "SOUTH" -> 180f
        "WEST" -> 270f
        else -> 0f
    }

    @Suppress("DEPRECATION")
    private fun spawnWallStashDisplay(st: DeadDropStash) {
        if (!st.wallMounted) return
        val loc = st.blockLocation() ?: return
        if (!loc.world.isChunkLoaded(st.x shr 4, st.z shr 4)) return

        val hasAnyDrop = stashDrops.entries.any { it.key.startsWith("${st.id}:") && it.value.isNotEmpty() }
        val stack = ItemStack(Material.IRON_TRAPDOOR, 1).apply {
            editMeta { it.setCustomModelData(if (hasAnyDrop) 1851 else 1850) }
        }

        val existing = st.displayUuid?.let { Bukkit.getEntity(it) as? ItemDisplay }
        if (existing != null && existing.isValid) {
            existing.setItemStack(stack)
            return
        }

        val disp = loc.world.spawn(loc.clone().add(0.5, 0.5, 0.5), ItemDisplay::class.java) { idisp ->
            SafeStorage.tagManagedDisplay(idisp)
            idisp.setItemStack(stack)
            idisp.itemDisplayTransform = ItemDisplay.ItemDisplayTransform.NONE
            idisp.transformation = Transformation(
                Vector3f(0f, 0f, 0f),
                AxisAngle4f(Math.toRadians(yawForWallFace(st.facing).toDouble()).toFloat(), 0f, 1f, 0f),
                Vector3f(1.0f, 1.0f, 1.0f),
                AxisAngle4f(0f, 0f, 1f, 0f)
            )
        }
        st.displayUuid = disp.uniqueId
    }

    private fun ensureWallStashDisplays() {
        for (st in stashes.values) {
            if (!st.wallMounted) continue
            val loc = st.blockLocation() ?: continue
            if (!loc.world.isChunkLoaded(st.x shr 4, st.z shr 4)) continue
            if (loc.block.type != Material.BARRIER) loc.block.setType(Material.BARRIER, false)
            spawnWallStashDisplay(st)
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onPlaceWallStash(event: BlockPlaceEvent) {
        if (!isWallStashPlacer(event.itemInHand)) return
        val player = event.player
        if (!com.northcity.dialog.util.AdminPermissions.isAdmin(player, com.northcity.dialog.util.AdminPermissions.WORLD)) {
            event.isCancelled = true
            player.sendMessage(Component.text("[Stash] Only Admins can mount Dead-Drop Stashes!", RED))
            return
        }
        val placed = event.blockPlaced
        val against = event.blockAgainst
        val face = against.getFace(placed)
        val facingStr = when (face) {
            BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST -> face.name
            else -> {
                val yaw = ((player.location.yaw % 360f) + 360f) % 360f
                when {
                    yaw < 45f || yaw >= 315f -> "NORTH"
                    yaw < 135f -> "EAST"
                    yaw < 225f -> "SOUTH"
                    else -> "WEST"
                }
            }
        }
        val autoId = "wall_${stashes.size + 1}_${placed.x}_${placed.z}".replace("-", "n")
        val rec = addStash(autoId, "Wall Stash #${stashes.size + 1}", placed.location, facing = facingStr, wallMounted = true)
        playSound(player, "minecraft:block.iron_trapdoor.close", 1.15f)
        player.sendMessage(
            Component.text("[Wall Stash] ", GREEN, TextDecoration.BOLD)
                .append(Component.text("Mounted unbreakable 3D Wall Stash '${rec.id}' facing $facingStr!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
        )
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onBreakStashBlock(event: BlockBreakEvent) {
        val b = event.block
        val st = stashes.values.firstOrNull {
            it.worldName.equals(b.world.name, ignoreCase = true) && it.x == b.x && it.y == b.y && it.z == b.z
        } ?: return
        if (!com.northcity.dialog.util.AdminPermissions.isAdmin(event.player, com.northcity.dialog.util.AdminPermissions.WORLD)) {
            event.isCancelled = true
            event.player.sendMessage(Component.text("[Stash] This Dead-Drop Stash cannot be broken!", RED))
            return
        }
        event.isCancelled = true
        removeStash(st.id)
        event.player.sendMessage(Component.text("[Wall Stash] Removed stash '${st.id}'.", NamedTextColor.YELLOW))
    }

    fun addMeetupSpot(id: String, label: String, loc: Location, regionOverride: String? = null): MeetupSpot {
        val clean = id.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "_")
        val detectedRegion = regionOverride?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            ?: com.northcity.dialog.compat.WorldGuardHook.primaryRegionName(loc).lowercase().takeIf { it != "wilderness" }
            ?: ""
        val rec = MeetupSpot(clean, label.ifBlank { clean }, loc.world.name, loc.x, loc.y, loc.z, loc.yaw, detectedRegion)
        meetupSpots[clean] = rec
        saveMeetupSpots()
        return rec
    }

    fun setMeetupSpotRegion(id: String, regionId: String): Boolean {
        val key = id.trim().lowercase()
        val old = meetupSpots[key] ?: return false
        meetupSpots[key] = old.copy(regionId = regionId.trim().lowercase())
        saveMeetupSpots()
        return true
    }

    fun allMeetupSpotsInRegion(worldName: String, regionId: String): List<MeetupSpot> {
        val target = regionId.trim().lowercase()
        if (target.isBlank()) return emptyList()
        return meetupSpots.values.filter { spot ->
            if (!spot.worldName.equals(worldName, ignoreCase = true)) return@filter false
            if (spot.regionId.equals(target, ignoreCase = true)) return@filter true
            val loc = spot.toLocation() ?: return@filter false
            target in com.northcity.dialog.compat.WorldGuardHook.getRegionIdsAt(loc)
        }
    }

    fun pickMeetupSpotForRegion(worldName: String, regionId: String?, nearLoc: Location? = null): MeetupSpot? {
        if (!regionId.isNullOrBlank()) {
            val exact = allMeetupSpotsInRegion(worldName, regionId)
            if (exact.isNotEmpty()) return exact[rng.nextInt(exact.size)]
        }
        val worldSpots = meetupSpots.values.filter { it.worldName.equals(worldName, ignoreCase = true) }
        if (worldSpots.isEmpty()) return null
        if (nearLoc != null && nearLoc.world.name.equals(worldName, ignoreCase = true)) {
            val nearby = worldSpots.filter { sp ->
                val l = sp.toLocation() ?: return@filter false
                l.distanceSquared(nearLoc) <= 120.0 * 120.0
            }
            if (nearby.isNotEmpty()) return nearby[rng.nextInt(nearby.size)]
        }
        return worldSpots[rng.nextInt(worldSpots.size)]
    }

    fun removeMeetupSpot(id: String): Boolean {
        val ok = meetupSpots.remove(id.trim().lowercase()) != null
        if (ok) saveMeetupSpots()
        return ok
    }

    fun pickRandomMeetupSpot(worldName: String? = null): MeetupSpot? {
        val list = if (worldName != null) {
            meetupSpots.values.filter { it.worldName.equals(worldName, ignoreCase = true) }.ifEmpty { meetupSpots.values.toList() }
        } else {
            meetupSpots.values.toList()
        }
        if (list.isEmpty()) return null
        return list[rng.nextInt(list.size)]
    }

    fun getMeetupSpot(id: String?): MeetupSpot? =
        if (id.isNullOrBlank()) null else meetupSpots[id.trim().lowercase()]

    fun getTrust(playerUuid: UUID, supplierId: String): Int =
        supplierTrust["$playerUuid:${supplierId.lowercase()}"] ?: 0

    fun setTrust(playerUuid: UUID, supplierId: String, value: Int) {
        supplierTrust["$playerUuid:${supplierId.lowercase()}"] = value.coerceIn(0, 100)
        saveTrust()
    }

    fun addTrust(playerUuid: UUID, supplierId: String, delta: Int): Int {
        val next = (getTrust(playerUuid, supplierId) + delta).coerceIn(0, 100)
        supplierTrust["$playerUuid:${supplierId.lowercase()}"] = next
        saveTrust()
        return next
    }

    fun isFaceToFaceUnlocked(playerUuid: UUID, supplierId: String): Boolean =
        getTrust(playerUuid, supplierId) > 90

    fun isMeetupSupplierNpc(entity: LivingEntity): Boolean = false

    // ==========================================================
    // 2. Ordering Seeds / Supplies via Phone (Requires >=1 Stash in World!)
    // ==========================================================
    fun orderDeadDrop(player: Player, supplierId: String, catalogId: String, quantity: Int): Boolean {
        val sup = getSupplier(supplierId) ?: return false
        if (!NpcNetworkManager.isSupplierUnlocked(player.uniqueId, sup.id)) {
            player.sendMessage(
                Component.text("[${sup.name}] ", RED, TextDecoration.BOLD)
                    .append(Component.text("Locked! Earn a referral from a trusted NPC first (check Contacts app).", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            return false
        }
        val offer = sup.items.firstOrNull { it.catalogId.equals(catalogId, ignoreCase = true) } ?: return false
        val qty = quantity.coerceIn(1, 20)

        val now = System.currentTimeMillis()
        val lastOrd = orderDebounceMs[player.uniqueId] ?: 0L
        if (now - lastOrd < 1100L) return false
        orderDebounceMs[player.uniqueId] = now

        // Enforce Official Street Rank requirement before allowing purchase!
        val reqRank = RankManager.requiredRankForItem(offer.catalogId)
        if (!RankManager.canPlayerUseItem(player, offer.catalogId)) {
            player.sendMessage(
                Component.text("[${sup.name}] ", RED, TextDecoration.BOLD)
                    .append(Component.text("Locked! You need Rank ${reqRank.displayName} before I sell you that.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            return false
        }

        // STRICT RULE: If NO stashes exist in the world, the supplier REFUSES the purchase!
        if (stashes.isEmpty()) {
            player.sendMessage(
                Component.text("[${sup.name}] ", RED, TextDecoration.BOLD)
                    .append(Component.text("Purchase refused! There are no dead-drop stashes set up in the city yet.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 0.85f)
            return false
        }

        // STRICT RULE: Must have a Payment Stash for this supplier so players can settle their debt!
        if (!SupplierPaymentStashManager.hasPayStashFor(sup.id)) {
            player.sendMessage(
                Component.text("[${sup.name}] ", RED, TextDecoration.BOLD)
                    .append(Component.text("Cannot open a credit line yet! No Payment Stash is placed for ${sup.name} (/ncdialog stash paygive ${sup.id}).", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 0.85f)
            return false
        }

        val totalCost = offer.price * qty
        val sym = DialogConfig.moneyHud.currencySymbol
        val curDebt = SupplierPaymentStashManager.getDebt(player.uniqueId, sup.id)
        val creditLim = SupplierPaymentStashManager.getCreditLimit(player.uniqueId, sup.id)

        // STRICT DEBT / CREDIT GATE: If unpaid debt blocks credit, REFUSE dead drop until paid in Payment Stash!
        if (!SupplierPaymentStashManager.canOrderOnCredit(player.uniqueId, sup.id, totalCost)) {
            val paySpot = SupplierPaymentStashManager.getPayStashesFor(sup.id).firstOrNull()
            val whereTxt = if (paySpot != null) " at '${paySpot.label}' (X:${paySpot.x}, Y:${paySpot.y}, Z:${paySpot.z})" else ""
            val debtStr = MoneyHook.formatCurrency(curDebt, sym, false)
            val limStr = MoneyHook.formatCurrency(creditLim, sym, false)
            player.sendMessage(
                Component.text("[${sup.name}] ", RED, TextDecoration.BOLD)
                    .append(Component.text("Order REFUSED! Pay your debt ($debtStr / $limStr credit) in my Payment Stash$whereTxt before ordering more dead drops!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 0.85f)
            return false
        }

        val newDebt = SupplierPaymentStashManager.addDebt(player.uniqueId, sup.id, totalCost)

        // Pick random stash in player's world (or any stash)
        val pool = stashes.values.filter { it.worldName.equals(player.world.name, ignoreCase = true) }.ifEmpty { stashes.values.toList() }
        val chosenStash = pool[rng.nextInt(pool.size)]

        val dKey = "${chosenStash.id}:${player.uniqueId}"
        val dropList = stashDrops.computeIfAbsent(dKey) { mutableListOf() }
        val existing = dropList.firstOrNull { it.catalogId == offer.catalogId }
        if (existing != null) existing.amount += qty else dropList.add(StashDropEntry(offer.catalogId, qty))
        saveDrops()
        if (chosenStash.wallMounted) spawnWallStashDisplay(chosenStash)

        // Balanced spend-proportional trust gain (prevents 1x spam farming while rewarding real bulk orders!)
        val spendTrust = (totalCost / 22.0).toInt().coerceIn(2, 16)
        val trustGain = minOf(offer.trustGain + (qty / 2), spendTrust).coerceIn(2, 16)
        val newTrust = addTrust(player.uniqueId, sup.id, trustGain)

        val itemName = Schedule1Catalog.get(offer.catalogId)?.displayName ?: offer.catalogId
        val paySpot = SupplierPaymentStashManager.getPayStashesFor(sup.id).firstOrNull()
        val payHint = if (paySpot != null) " Pay debt (${MoneyHook.formatCurrency(newDebt, sym, false)}/${MoneyHook.formatCurrency(creditLim, sym, false)}) at '${paySpot.label}' (X:${paySpot.x}, Z:${paySpot.z})." else ""
        PhoneNotificationManager.pushNotification(
            playerUuid = player.uniqueId,
            kind = NotificationKind.STASH_DROP,
            sender = sup.name,
            title = "Dead Drop: ${qty}x $itemName",
            body = "Dropped at '${chosenStash.label}' (X:${chosenStash.x}, Y:${chosenStash.y}, Z:${chosenStash.z}).$payHint Trust: $newTrust%",
            refId = chosenStash.id
        )

        if (newTrust > 90 && (newTrust - trustGain) <= 90) {
            PhoneNotificationManager.pushNotification(
                playerUuid = player.uniqueId,
                kind = NotificationKind.SUPPLIER_MEETUP,
                sender = sup.name,
                title = "Face-to-Face Meetups Unlocked!",
                body = "Your trust with ${sup.name} exceeded 90%! Open Suppliers App to request a face-to-face meetup anytime.",
                refId = sup.id
            )
        }

        playSound(player, "minecraft:entity.experience_orb.pickup", 1.35f)
        return true
    }

    // ==========================================================
    // 3. Request Timed Face-to-Face Meetup (Unlocked at Trust > 90%)
    // ==========================================================
    fun requestFaceToFaceMeetup(player: Player, supplierId: String): Boolean {
        val sup = getSupplier(supplierId) ?: return false
        if (!NpcNetworkManager.isSupplierUnlocked(player.uniqueId, sup.id)) {
            player.sendMessage(Component.text("[${sup.name}] You need an NPC referral before contacting me!", RED))
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            return false
        }
        val trust = getTrust(player.uniqueId, sup.id)
        if (trust <= 90) {
            player.sendMessage(
                Component.text("[${sup.name}] ", RED, TextDecoration.BOLD)
                    .append(Component.text("I don't meet strangers face-to-face! Reach >90% trust via dead drops first (Current: $trust%).", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            return false
        }

        val mKey = "${player.uniqueId}:${sup.id}"
        val existing = activeMeetups[mKey]
        if (existing != null && existing.expiresAtMs > System.currentTimeMillis()) {
            val rem = ((existing.expiresAtMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(1L)
            player.sendMessage(Component.text("[${sup.name}] I'm already waiting at '${existing.spotLabel}' for ${rem}s!", ACCENT))
            return false
        }

        val spot = pickRandomMeetupSpot(player.world.name)
        if (spot == null) {
            player.sendMessage(Component.text("[${sup.name}] No meetup spots are configured yet! Ask an admin to run /ncdialog meetup add <id>.", RED))
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            return false
        }

        val loc = spot.toLocation() ?: return false
        val durationSec = DialogConfig.phone.supplierMeetupDurationSeconds

        val hex = String.format(Locale.US, "#%06X", sup.accentColor.value())
        val npc = FancyNpcsHook.spawnManagedNpc(
            key = "nc_sup_${player.uniqueId.toString().take(8)}_${sup.id}",
            role = ManagedNpcRole.SUPPLIER_MEETUP,
            refId = "${player.uniqueId}:${sup.id}",
            displayName = sup.name,
            miniMessageName = "<$hex><bold>${sup.name}",
            jobId = "supplier",
            location = loc,
            skin = "",
            stealable = false,
            turnToPlayer = true
        )

        val holo = loc.world.spawn(loc.clone().add(0.0, 2.35, 0.0), TextDisplay::class.java) { td ->
            SafeStorage.tagManagedDisplay(td)
            td.billboard = Display.Billboard.CENTER
            td.isShadowed = true
            td.backgroundColor = Color.fromARGB(185, 16, 18, 24)
            td.text(
                Component.text("${sup.name} (Face-to-Face)", sup.accentColor, TextDecoration.BOLD)
                    .append(Component.newline())
                    .append(Component.text("Meeting ${player.name} • ${durationSec}s left", GREEN).decoration(TextDecoration.BOLD, false))
                    .append(Component.newline())
                    .append(Component.text("[Right-Click to Buy Directly]", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
        }

        activeMeetups[mKey] = ActiveSupplierMeetup(
            supplierId = sup.id,
            playerUuid = player.uniqueId,
            spotId = spot.id,
            spotLabel = spot.label,
            entityUuid = npc.entityUuid,
            holoUuid = holo.uniqueId,
            expiresAtMs = System.currentTimeMillis() + (durationSec * 1000L)
        )

        PhoneNotificationManager.pushNotification(
            playerUuid = player.uniqueId,
            kind = NotificationKind.SUPPLIER_MEETUP,
            sender = sup.name,
            title = "Meetup at ${spot.label} (${durationSec}s)",
            body = "Meet me face-to-face at '${spot.label}' (X:${spot.x.toInt()}, Y:${spot.y.toInt()}, Z:${spot.z.toInt()}). Leaving in ${durationSec}s!",
            refId = spot.id
        )
        playSound(player, "minecraft:entity.player.levelup", 1.3f)
        return true
    }

    private fun tickActiveMeetups() {
        val now = System.currentTimeMillis()
        val iter = activeMeetups.entries.iterator()
        while (iter.hasNext()) {
            val (_, m) = iter.next()
            val remSec = (m.expiresAtMs - now) / 1000L
            if (remSec <= 0L) {
                FancyNpcsHook.removeManagedNpcByUuid(m.entityUuid)
                m.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
                iter.remove()
                val supName = getSupplier(m.supplierId)?.name ?: m.supplierId
                Bukkit.getPlayer(m.playerUuid)?.sendMessage(
                    Component.text("[$supName] ", ACCENT, TextDecoration.BOLD)
                        .append(Component.text("Meetup window at '${m.spotLabel}' ended. I'm heading out.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                )
            } else {
                val holo = m.holoUuid?.let { Bukkit.getEntity(it) as? TextDisplay }
                val sup = getSupplier(m.supplierId)
                val pName = Bukkit.getOfflinePlayer(m.playerUuid).name ?: "Player"
                if (holo != null && holo.isValid && sup != null) {
                    holo.text(
                        Component.text("${sup.name} (Face-to-Face)", sup.accentColor, TextDecoration.BOLD)
                            .append(Component.newline())
                            .append(Component.text("Meeting $pName • ${remSec}s left", GREEN).decoration(TextDecoration.BOLD, false))
                            .append(Component.newline())
                            .append(Component.text("[Right-Click to Buy Directly]", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                    )
                }
            }
        }
    }

    // ==========================================================
    // 4. Events: Collect Dead Drop from Stash Block + Face-to-Face Supplier Interact
    // ==========================================================
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onInteractStash(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        val block = event.clickedBlock ?: return
        val matchedStash = stashes.values.firstOrNull {
            it.worldName.equals(block.world.name, ignoreCase = true) &&
                it.x == block.x && it.y == block.y && it.z == block.z
        } ?: return

        if (event.action == Action.LEFT_CLICK_BLOCK) {
            if (com.northcity.dialog.util.AdminPermissions.isAdmin(event.player, com.northcity.dialog.util.AdminPermissions.WORLD) && event.player.isSneaking) {
                event.isCancelled = true
                removeStash(matchedStash.id)
                event.player.sendMessage(Component.text("[Wall Stash] Removed stash '${matchedStash.id}'.", NamedTextColor.YELLOW))
                playSound(event.player, "minecraft:block.iron_trapdoor.open", 0.9f)
            }
            return
        }
        if (event.action != Action.RIGHT_CLICK_BLOCK) return

        val stash = matchedStash

        event.isCancelled = true
        val player = event.player
        val dKey = "${stash.id}:${player.uniqueId}"
        val drops = stashDrops.remove(dKey)
        if (drops.isNullOrEmpty()) {
            player.sendMessage(Component.text("[Stash: ${stash.label}] Empty — no dead drops waiting for you here.", NamedTextColor.GRAY))
            playSound(player, "minecraft:block.barrel.close", 0.9f)
            return
        }

        saveDrops()
        if (stash.wallMounted) spawnWallStashDisplay(stash)
        val summary = mutableListOf<String>()
        for (entry in drops) {
            val stack = Schedule1Catalog.createItem(entry.catalogId, entry.amount) ?: continue
            val leftovers = player.inventory.addItem(stack)
            for (extra in leftovers.values) {
                player.world.dropItemNaturally(player.location, extra)
            }
            val label = Schedule1Catalog.get(entry.catalogId)?.displayName ?: entry.catalogId
            summary.add("${entry.amount}x $label")
        }

        PhoneNotificationManager.removeByRef(player.uniqueId, stash.id)
        playSound(player, "minecraft:block.barrel.open", 1.25f)
        block.world.spawnParticle(Particle.HAPPY_VILLAGER, block.location.add(0.5, 1.0, 0.5), 12, 0.25, 0.2, 0.25)
        player.sendMessage(
            Component.text("[Dead Drop Collected] ", GREEN, TextDecoration.BOLD)
                .append(Component.text("Picked up ${summary.joinToString(", ")} from '${stash.label}'!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
        )
    }

    fun handleMeetupSupplierInteract(player: Player, tag: String, npcLocation: Location) {
        val parts = tag.split(":")
        if (parts.size != 2) return
        val ownerUuid = runCatching { UUID.fromString(parts[0]) }.getOrNull() ?: return
        val supId = parts[1]

        if (player.uniqueId != ownerUuid) {
            player.sendMessage(Component.text("[Supplier] I'm waiting for someone else. Keep walking.", RED))
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            return
        }

        val sup = getSupplier(supId) ?: return
        com.northcity.dialog.npc.NpcVoiceManager.speak(player, com.northcity.dialog.npc.NpcVoiceType.SUPPLIER, supId, npcLocation)
        val theme = DialogConfig.themeForSpeaker(sup.name)
        val session = com.northcity.dialog.session.DialogSession(
            player = player,
            theme = theme,
            rawSpeakerName = sup.name,
            rawText = "Good to finally meet face-to-face, ${player.name}. Since you've earned my trust, I'll cut you 10% off direct handovers right here.",
            rawOptions = listOf(
                "Buy Supplies Directly (-10% Loyal Cut)",
                "Leave (Nevermind)"
            ),
            origin = player.location.clone(),
            onSelectOption = { idx ->
                if (idx == 0) PhoneManager.openSupplierDirectMeetupMenu(player, supId)
            },
            onAdvance = {},
            onCancel = {}
        )
        DialogManager.start(session)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val uid = event.player.uniqueId
        val iter = activeMeetups.entries.iterator()
        while (iter.hasNext()) {
            val (_, m) = iter.next()
            if (m.playerUuid == uid) {
                FancyNpcsHook.removeManagedNpcByUuid(m.entityUuid)
                m.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
                iter.remove()
            }
        }
    }

    private fun playSound(player: Player, id: String, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key(id), Sound.Source.MASTER, 0.7f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }

    // ==========================================================
    // 5. YAML Persistence
    // ==========================================================
    private fun loadStashes() {
        stashes.clear()
        val yaml = SafeStorage.loadYaml(stashesFile)
        val root = yaml.getConfigurationSection("stashes") ?: return
        for (id in root.getKeys(false)) {
            val s = root.getConfigurationSection(id) ?: continue
            val w = s.getString("world") ?: continue
            stashes[id.lowercase()] = DeadDropStash(
                id = id.lowercase(),
                label = s.getString("label") ?: id,
                worldName = w,
                x = s.getInt("x"),
                y = s.getInt("y"),
                z = s.getInt("z"),
                facing = s.getString("facing") ?: "NORTH",
                wallMounted = s.getBoolean("wall-mounted", false)
            )
        }
    }

    private fun saveStashes() {
        val yaml = YamlConfiguration()
        for ((id, st) in stashes) {
            val p = "stashes.$id"
            yaml.set("$p.label", st.label)
            yaml.set("$p.world", st.worldName)
            yaml.set("$p.x", st.x)
            yaml.set("$p.y", st.y)
            yaml.set("$p.z", st.z)
            yaml.set("$p.facing", st.facing)
            yaml.set("$p.wall-mounted", st.wallMounted)
        }
        SafeStorage.saveYamlAsync(stashesFile, yaml)
    }

    private fun loadMeetupSpots() {
        meetupSpots.clear()
        val yaml = SafeStorage.loadYaml(spotsFile)
        val root = yaml.getConfigurationSection("spots") ?: return
        for (id in root.getKeys(false)) {
            val s = root.getConfigurationSection(id) ?: continue
            val w = s.getString("world") ?: continue
            meetupSpots[id.lowercase()] = MeetupSpot(
                id = id.lowercase(),
                label = s.getString("label") ?: id,
                worldName = w,
                x = s.getDouble("x"),
                y = s.getDouble("y"),
                z = s.getDouble("z"),
                yaw = s.getDouble("yaw", 0.0).toFloat(),
                regionId = s.getString("region-id") ?: ""
            )
        }
    }

    private fun saveMeetupSpots() {
        val yaml = YamlConfiguration()
        for ((id, sp) in meetupSpots) {
            val p = "spots.$id"
            yaml.set("$p.label", sp.label)
            yaml.set("$p.world", sp.worldName)
            yaml.set("$p.x", sp.x)
            yaml.set("$p.y", sp.y)
            yaml.set("$p.z", sp.z)
            yaml.set("$p.yaw", sp.yaw.toDouble())
            yaml.set("$p.region-id", sp.regionId)
        }
        SafeStorage.saveYamlAsync(spotsFile, yaml)
    }

    private fun loadDrops() {
        stashDrops.clear()
        val yaml = SafeStorage.loadYaml(dropsFile)
        val root = yaml.getConfigurationSection("drops") ?: return
        for (safeKey in root.getKeys(false)) {
            val origKey = safeKey.replace("__", ":")
            val list = mutableListOf<StashDropEntry>()
            for (raw in root.getMapList(safeKey)) {
                val cid = raw["id"]?.toString() ?: continue
                val amt = (raw["amount"] as? Number)?.toInt() ?: 0
                if (amt > 0) list.add(StashDropEntry(cid, amt))
            }
            if (list.isNotEmpty()) stashDrops[origKey] = list
        }
    }

    private fun saveDrops() {
        val yaml = YamlConfiguration()
        for ((k, list) in stashDrops) {
            if (list.isEmpty()) continue
            val safe = k.replace(":", "__")
            yaml.set("drops.$safe", list.map { mapOf("id" to it.catalogId, "amount" to it.amount) })
        }
        SafeStorage.saveYamlAsync(dropsFile, yaml)
    }

    private fun loadTrust() {
        supplierTrust.clear()
        val yaml = SafeStorage.loadYaml(trustFile)
        val root = yaml.getConfigurationSection("trust") ?: return
        for (safeKey in root.getKeys(false)) {
            supplierTrust[safeKey.replace("__", ":")] = root.getInt(safeKey, 0).coerceIn(0, 100)
        }
    }

    private fun saveTrust() {
        val yaml = YamlConfiguration()
        for ((k, v) in supplierTrust) {
            yaml.set("trust.${k.replace(":", "__")}", v)
        }
        SafeStorage.saveYamlAsync(trustFile, yaml)
    }
}
