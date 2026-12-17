package com.northcity.dialog.phone

import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.economy.BankManager
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.progression.RankManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.MoneyEffectManager
import com.northcity.dialog.session.MoneySlot
import com.northcity.dialog.util.SafeStorage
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
import org.bukkit.block.BlockFace
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Display
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import org.bukkit.util.Transformation
import org.joml.AxisAngle4f
import org.joml.Vector3f
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.round

data class SupplierPayStash(
    val id: String,
    val supplierId: String,
    val label: String,
    val worldName: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val facing: String = "NORTH",
    val wallMounted: Boolean = false,
    var displayUuid: UUID? = null,
    var holoUuid: UUID? = null
) {
    fun blockLocation(): Location? {
        val w = Bukkit.getWorld(worldName) ?: return null
        return Location(w, x.toDouble(), y.toDouble(), z.toDouble())
    }
}

class SupplierPayStashHolder(
    val playerUuid: UUID,
    val supplierId: String,
    val stashId: String,
    val slotActionMap: MutableMap<Int, String> = mutableMapOf()
) : InventoryHolder {
    lateinit var inv: Inventory
    override fun getInventory(): Inventory = inv
}

object SupplierPaymentStashManager : Listener {
    private val ACCENT = TextColor.color(0xFCC860)
    private val GREEN = TextColor.color(0x5BFF82)
    private val BLUE = TextColor.color(0x58C4F6)
    private val RED = TextColor.color(0xFF5E5E)

    private const val PRIVATE_CASH_SLOTS = 5

    private val payStashes = ConcurrentHashMap<String, SupplierPayStash>()
    // Key: "playerUuid:supplierId" -> current unpaid debt ($)
    private val playerDebts = ConcurrentHashMap<String, Double>()
    // Key: "playerUuid:supplierId" -> private per-player cash bundles placed inside this supplier's payment stash!
    private val privateCashSlots = ConcurrentHashMap<String, MutableList<Double>>()
    private val clickDebounceMs = ConcurrentHashMap<UUID, Long>()

    private lateinit var plugin: Plugin
    lateinit var payStashPlacerKey: NamespacedKey
        private set

    private lateinit var stashesFile: File
    private lateinit var debtsFile: File
    private lateinit var slotsFile: File
    private var tickTask: BukkitTask? = null

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.payStashPlacerKey = NamespacedKey(plugin, "nc_pay_stash_supplier")
        this.stashesFile = File(plugin.dataFolder, "supplier_pay_stashes.yml")
        this.debtsFile = File(plugin.dataFolder, "supplier_debts.yml")
        this.slotsFile = File(plugin.dataFolder, "supplier_pay_slots.yml")

        loadPayStashes()
        loadDebts()
        loadPrivateSlots()
        Bukkit.getPluginManager().registerEvents(this, plugin)

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            ensureDisplays()
        }, 40L, 60L)
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        for (ps in payStashes.values) {
            ps.displayUuid?.let { Bukkit.getEntity(it)?.remove() }
            ps.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
            ps.displayUuid = null
            ps.holoUuid = null
        }
        savePayStashes()
        saveDebts()
        savePrivateSlots()
        payStashes.clear()
        playerDebts.clear()
        privateCashSlots.clear()
        clickDebounceMs.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    // ==========================================================
    // 1. Debt & Credit Limit Math (Per-Player, Per-Supplier)
    // ==========================================================
    private fun keyOf(playerUuid: UUID, supplierId: String): String = "$playerUuid:${supplierId.lowercase()}"

    fun getDebt(playerUuid: UUID, supplierId: String): Double =
        (playerDebts[keyOf(playerUuid, supplierId)] ?: 0.0).coerceAtLeast(0.0)

    fun setDebt(playerUuid: UUID, supplierId: String, amount: Double) {
        val clean = amount.coerceAtLeast(0.0)
        val k = keyOf(playerUuid, supplierId)
        if (clean < 0.01) playerDebts.remove(k) else playerDebts[k] = round(clean)
        saveDebts()
    }

    fun addDebt(playerUuid: UUID, supplierId: String, delta: Double): Double {
        val next = (getDebt(playerUuid, supplierId) + delta).coerceAtLeast(0.0)
        setDebt(playerUuid, supplierId, next)
        return next
    }

    /**
     * Credit Limit ("Debt Credits") granted by each supplier, scaling up with Supplier Trust (0..100%).
     */
    fun getCreditLimit(playerUuid: UUID, supplierId: String): Double {
        val trust = SupplierManager.getTrust(playerUuid, supplierId).coerceIn(0, 100)
        return when (supplierId.lowercase()) {
            "albert" -> 300.0 + (trust * 9.0)     // $300 -> $1,200
            "shirley" -> 600.0 + (trust * 14.0)   // $600 -> $2,000
            "salvador" -> 900.0 + (trust * 21.0)  // $900 -> $3,000
            else -> 400.0 + (trust * 10.0)
        }
    }

    fun getRemainingCredit(playerUuid: UUID, supplierId: String): Double =
        (getCreditLimit(playerUuid, supplierId) - getDebt(playerUuid, supplierId)).coerceAtLeast(0.0)

    fun canOrderOnCredit(playerUuid: UUID, supplierId: String, orderCost: Double): Boolean {
        val debt = getDebt(playerUuid, supplierId)
        val limit = getCreditLimit(playerUuid, supplierId)
        if (DialogConfig.economy.supplierRequireZeroDebt && debt > 0.01) {
            return false
        }
        return (debt + orderCost) <= (limit + 0.01)
    }

    fun hasPayStashFor(supplierId: String): Boolean =
        payStashes.values.any { it.supplierId.equals(supplierId, ignoreCase = true) }

    fun getPayStashesFor(supplierId: String): List<SupplierPayStash> =
        payStashes.values.filter { it.supplierId.equals(supplierId, ignoreCase = true) }.sortedBy { it.id }

    fun allPayStashes(): List<SupplierPayStash> = payStashes.values.sortedBy { it.id }

    fun isPayStashAt(worldName: String, x: Int, y: Int, z: Int): Boolean =
        payStashes.values.any { it.worldName.equals(worldName, ignoreCase = true) && it.x == x && it.y == y && it.z == z }

    fun resetPlayer(playerUuid: UUID) {
        playerDebts.keys.removeIf { it.startsWith("$playerUuid:") }
        privateCashSlots.keys.removeIf { it.startsWith("$playerUuid:") }
        saveDebts()
        savePrivateSlots()
    }

    // ==========================================================
    // 2. Admin Placement & Removal of Supplier Payment Stashes
    // ==========================================================
    @Suppress("DEPRECATION")
    fun createPayStashPlacerItem(supplierId: String): ItemStack? {
        val sup = SupplierManager.getSupplier(supplierId) ?: return null
        return ItemStack(Material.IRON_TRAPDOOR, 1).apply {
            editMeta { m ->
                m.setCustomModelData(1852)
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "${sup.name} Payment Stash",
                    subtitleText = "Admin Wall Stash Placer",
                    subtitleColor = sup.accentColor,
                    description = "Place on any wall to mount an unbreakable 3D Payment Stash exclusively for ${sup.name}. Each player gets their own private, isolated stash contents!",
                    footer = "Admin Shift+Left-Click to remove"
                )
                m.persistentDataContainer.set(payStashPlacerKey, PersistentDataType.STRING, sup.id)
            }
        }
    }

    fun getPlacerSupplierId(stack: ItemStack?): String? =
        stack?.itemMeta?.persistentDataContainer?.get(payStashPlacerKey, PersistentDataType.STRING)

    fun addPayStash(
        id: String,
        supplierId: String,
        label: String,
        loc: Location,
        facing: String = "NORTH",
        wallMounted: Boolean = false
    ): SupplierPayStash? {
        val sup = SupplierManager.getSupplier(supplierId) ?: return null
        val clean = id.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "_")
        val rec = SupplierPayStash(
            id = clean,
            supplierId = sup.id,
            label = label.ifBlank { "${sup.name} Payment Stash" },
            worldName = loc.world.name,
            x = loc.blockX,
            y = loc.blockY,
            z = loc.blockZ,
            facing = facing.uppercase(),
            wallMounted = wallMounted
        )
        payStashes[clean] = rec
        Bukkit.getScheduler().runTask(plugin, Runnable {
            if (wallMounted) {
                loc.block.setType(Material.BARRIER, false)
            }
            spawnDisplays(rec)
        })
        savePayStashes()
        return rec
    }

    fun removePayStash(id: String): Boolean {
        val rec = payStashes.remove(id.trim().lowercase()) ?: return false
        rec.displayUuid?.let { Bukkit.getEntity(it)?.remove() }
        rec.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
        if (rec.wallMounted) {
            rec.blockLocation()?.block?.let { b ->
                if (b.type == Material.BARRIER) b.setType(Material.AIR, false)
            }
        }
        savePayStashes()
        return true
    }

    private fun yawForWallFace(facing: String): Float = when (facing.uppercase()) {
        "NORTH" -> 0f
        "EAST" -> 90f
        "SOUTH" -> 180f
        "WEST" -> 270f
        else -> 0f
    }

    @Suppress("DEPRECATION")
    private fun spawnDisplays(ps: SupplierPayStash) {
        val loc = ps.blockLocation() ?: return
        if (!loc.world.isChunkLoaded(ps.x shr 4, ps.z shr 4)) return
        val sup = SupplierManager.getSupplier(ps.supplierId)

        if (ps.wallMounted) {
            val existingDisp = ps.displayUuid?.let { Bukkit.getEntity(it) as? ItemDisplay }
            if (existingDisp == null || !existingDisp.isValid) {
                val stack = ItemStack(Material.IRON_TRAPDOOR, 1).apply {
                    editMeta { it.setCustomModelData(1852) }
                }
                val disp = loc.world.spawn(loc.clone().add(0.5, 0.5, 0.5), ItemDisplay::class.java) { idisp ->
                    SafeStorage.tagManagedDisplay(idisp)
                    idisp.setItemStack(stack)
                    idisp.itemDisplayTransform = ItemDisplay.ItemDisplayTransform.NONE
                    idisp.transformation = Transformation(
                        Vector3f(0f, 0f, 0f),
                        AxisAngle4f(Math.toRadians(yawForWallFace(ps.facing).toDouble()).toFloat(), 0f, 1f, 0f),
                        Vector3f(1.0f, 1.0f, 1.0f),
                        AxisAngle4f(0f, 0f, 1f, 0f)
                    )
                }
                ps.displayUuid = disp.uniqueId
            }
        }

        val existingHolo = ps.holoUuid?.let { Bukkit.getEntity(it) as? TextDisplay }
        if (existingHolo == null || !existingHolo.isValid) {
            val supName = sup?.name ?: ps.supplierId
            val supCol = sup?.accentColor ?: ACCENT
            val holo = loc.world.spawn(loc.clone().add(0.5, 1.28, 0.5), TextDisplay::class.java) { td ->
                SafeStorage.tagManagedDisplay(td)
                td.billboard = Display.Billboard.CENTER
                td.isShadowed = true
                td.backgroundColor = Color.fromARGB(185, 14, 18, 26)
                td.text(
                    Component.text("$supName • Pay Stash", supCol, TextDecoration.BOLD)
                        .append(Component.newline())
                        .append(Component.text("[Right-Click to Pay Debt]", GREEN).decoration(TextDecoration.BOLD, false))
                )
            }
            ps.holoUuid = holo.uniqueId
        }
    }

    private fun ensureDisplays() {
        for (ps in payStashes.values) {
            val loc = ps.blockLocation() ?: continue
            if (!loc.world.isChunkLoaded(ps.x shr 4, ps.z shr 4)) continue
            if (ps.wallMounted && loc.block.type != Material.BARRIER) {
                loc.block.setType(Material.BARRIER, false)
            }
            spawnDisplays(ps)
        }
    }

    // ==========================================================
    // 3. Per-Player Isolated Payment Stash GUI (ZERO Shared Contents!)
    // ==========================================================
    fun openPayStashGui(player: Player, ps: SupplierPayStash) {
        val sup = SupplierManager.getSupplier(ps.supplierId) ?: return
        val uuid = player.uniqueId
        val debt = getDebt(uuid, sup.id)
        val limit = getCreditLimit(uuid, sup.id)
        val remCredit = getRemainingCredit(uuid, sup.id)
        val sym = DialogConfig.moneyHud.currencySymbol

        val holder = SupplierPayStashHolder(uuid, sup.id, ps.id)
        val inv = Bukkit.createInventory(
            holder,
            27,
            Component.text("${sup.name} Pay Stash (Private)", sup.accentColor)
        )
        holder.inv = inv

        // Row 1 (Slots 0..4): Per-Player Isolated Cash Bundle Drop Slots (100% unique to THIS player!)
        val placedBundles = privateCashSlots[keyOf(uuid, sup.id)] ?: mutableListOf()
        for (i in 0 until PRIVATE_CASH_SLOTS) {
            val bundleAmt = placedBundles.getOrNull(i)
            if (bundleAmt != null && bundleAmt > 0.0) {
                val bIcon = BankManager.createCashBundleItem(bundleAmt)
                bIcon.editMeta { m ->
                    val lore = m.lore()?.toMutableList() ?: mutableListOf()
                    lore.add(Component.empty())
                    lore.add(Component.text("Stored safely in YOUR private stash", GREEN).decoration(TextDecoration.ITALIC, false))
                    lore.add(Component.text("Click to withdraw back to inventory", ACCENT).decoration(TextDecoration.ITALIC, false))
                    m.lore(lore)
                }
                inv.setItem(i, bIcon)
                holder.slotActionMap[i] = "take_bundle:$i"
            } else {
                val emptySlot = ItemStack(Material.LIGHT_GRAY_STAINED_GLASS_PANE, 1).apply {
                    editMeta { m ->
                        FarmingItems.applySchedule1Tooltip(
                            meta = m,
                            title = "Private Cash Slot #${i + 1}",
                            subtitleText = "Only Visible To You",
                            subtitleColor = BLUE,
                            description = "Click any physical Cash Bundle in your inventory below to place it here, then click Confirm Payment."
                        )
                    }
                }
                inv.setItem(i, emptySlot)
            }
        }

        // Slot 6: Confirm Payment from Placed Cash Bundles
        val placedTotal = placedBundles.sum()
        val confirmBundles = ItemStack(if (placedTotal > 0.0) Material.LIME_CONCRETE else Material.GRAY_CONCRETE, 1).apply {
            editMeta { m ->
                val pStr = MoneyHook.formatCurrency(placedTotal, sym, false)
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "Submit Placed Cash ($pStr)",
                    subtitleText = if (placedTotal > 0.0) "Click to Pay ${sup.name}" else "Place Cash Bundles in Slots 1-5",
                    subtitleColor = if (placedTotal > 0.0) GREEN else NamedTextColor.GRAY,
                    description = "Pays ${sup.name} using the physical Cash Bundles you placed in your private slots. Any leftover change returns safely to your Cash!"
                )
            }
        }
        inv.setItem(6, confirmBundles)
        holder.slotActionMap[6] = "pay_bundles"

        // Slot 8: Debt & Credit Status Card
        val debtStr = MoneyHook.formatCurrency(debt, sym, false)
        val limStr = MoneyHook.formatCurrency(limit, sym, false)
        val remStr = MoneyHook.formatCurrency(remCredit, sym, false)
        val statusCard = Schedule1Catalog.createItem("cash_bundle", 1) ?: ItemStack(Material.EMERALD, 1)
        statusCard.editMeta { m ->
            FarmingItems.applySchedule1Tooltip(
                meta = m,
                title = "${sup.name} Credit Account",
                subtitleText = if (debt > 0.01) "Unpaid Debt: $debtStr" else "Debt Cleared ($0)",
                subtitleColor = if (debt > 0.01) RED else GREEN,
                description = "Credit Limit: $limStr | Remaining Credit: $remStr. Pay off your debt here to keep ordering dead drops from ${sup.name}.",
                footer = "100% Private Per-Player Stash"
            )
        }
        inv.setItem(8, statusCard)

        // Row 2 (Slots 10, 11, 12, 13): Direct Quick-Pay from Vault Cash right into this Payment Stash!
        val walletCash = if (MoneyHook.isVaultConnected()) {
            MoneyHook.resolveNumericBalance(player, DialogConfig.moneyHud.cashPlaceholder, true)
        } else 999_999.0

        val quickAmounts = listOf(50.0, 200.0, 500.0)
        for ((idx, amt) in quickAmounts.withIndex()) {
            val slot = 10 + idx
            val aStr = MoneyHook.formatCurrency(amt, sym, false)
            val canPay = debt >= 1.0 && walletCash >= minOf(amt, debt)
            val btn = ItemStack(if (canPay) Material.EMERALD else Material.GRAY_DYE, 1).apply {
                editMeta { m ->
                    FarmingItems.applySchedule1Tooltip(
                        meta = m,
                        title = "Drop $aStr Cash",
                        subtitleText = if (canPay) "Quick Pay from Wallet" else "No Debt / Low Cash",
                        subtitleColor = if (canPay) GREEN else NamedTextColor.GRAY,
                        description = "Deposits up to $aStr straight from your Vault Cash into ${sup.name}'s payment stash."
                    )
                }
            }
            inv.setItem(slot, btn)
            holder.slotActionMap[slot] = "quick:${amt.toInt()}"
        }

        // Slot 14: Pay Full Debt Button!
        val canPayFull = debt >= 1.0 && walletCash >= debt
        val fullBtn = ItemStack(if (canPayFull) Material.EMERALD_BLOCK else Material.RED_CONCRETE, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = if (debt >= 1.0) "Pay Full Debt ($debtStr)" else "All Paid Off!",
                    subtitleText = if (canPayFull) "Clears Debt & Restores Full Credit" else if (debt < 1.0) "You owe $0" else "Need $debtStr in Cash",
                    subtitleColor = if (canPayFull || debt < 1.0) GREEN else RED,
                    description = "Pays off your entire balance with ${sup.name} in one click (+Bonus Trust & XP!)."
                )
            }
        }
        inv.setItem(14, fullBtn)
        holder.slotActionMap[14] = "pay_full"

        // Slot 22: Close
        val close = ItemStack(Material.BARRIER, 1).apply {
            editMeta { m -> m.displayName(Component.text("Close Stash", RED, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false)) }
        }
        inv.setItem(22, close)
        holder.slotActionMap[22] = "close"

        player.openInventory(inv)
        playSound(player, "minecraft:block.barrel.open", 1.15f)
    }

    private fun applyDebtPayment(player: Player, sup: SupplierDefinition, paidAmount: Double) {
        val uuid = player.uniqueId
        val before = getDebt(uuid, sup.id)
        val applied = minOf(before, paidAmount)
        val after = (before - applied).coerceAtLeast(0.0)
        setDebt(uuid, sup.id, after)

        val sym = DialogConfig.moneyHud.currencySymbol
        val paidStr = MoneyHook.formatCurrency(applied, sym, false)
        val remStr = MoneyHook.formatCurrency(after, sym, false)

        playSound(player, "luxtw:atm.cash", 1.3f)
        player.world.spawnParticle(Particle.HAPPY_VILLAGER, player.location.add(0.0, 1.3, 0.0), 10, 0.25, 0.2, 0.25)

        if (after < 0.01 && before >= 1.0) {
            val newTrust = SupplierManager.addTrust(uuid, sup.id, 4)
            RankManager.addXp(player, 20, "Paid ${sup.name} Debt")
            player.sendMessage(
                Component.text("[${sup.name}] ", sup.accentColor, TextDecoration.BOLD)
                    .append(Component.text("Debt paid in full ($paidStr)! Your credit is restored (Trust: $newTrust%).", GREEN).decoration(TextDecoration.BOLD, false))
            )
        } else {
            player.sendMessage(
                Component.text("[${sup.name}] ", sup.accentColor, TextDecoration.BOLD)
                    .append(Component.text("Received $paidStr in payment stash. Remaining debt: $remStr.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
        }
    }

    // ==========================================================
    // 4. Event Handlers (Place, Break, Interact, Private GUI Clicks)
    // ==========================================================
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onPlacePayStash(event: BlockPlaceEvent) {
        val supId = getPlacerSupplierId(event.itemInHand) ?: return
        val player = event.player
        if (!com.northcity.dialog.util.AdminPermissions.isAdmin(player, com.northcity.dialog.util.AdminPermissions.WORLD)) {
            event.isCancelled = true
            player.sendMessage(Component.text("[Pay Stash] Only Admins can mount Supplier Payment Stashes!", RED))
            return
        }
        val placed = event.blockPlaced
        val face = event.blockAgainst.getFace(placed)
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
        val sup = SupplierManager.getSupplier(supId) ?: return
        val autoId = "pay_${sup.id}_${payStashes.size + 1}_${placed.x}_${placed.z}".replace("-", "n")
        val rec = addPayStash(autoId, sup.id, "${sup.name} Pay Stash", placed.location, facing = facingStr, wallMounted = true)
        if (rec != null) {
            playSound(player, "minecraft:block.iron_trapdoor.close", 1.05f)
            player.sendMessage(
                Component.text("[Pay Stash] ", GREEN, TextDecoration.BOLD)
                    .append(Component.text("Mounted unbreakable 3D Payment Stash '${rec.id}' for ${sup.name}!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onBreakPayStash(event: BlockBreakEvent) {
        val b = event.block
        val ps = payStashes.values.firstOrNull {
            it.worldName.equals(b.world.name, ignoreCase = true) && it.x == b.x && it.y == b.y && it.z == b.z
        } ?: return
        if (!event.com.northcity.dialog.util.AdminPermissions.isAdmin(player, com.northcity.dialog.util.AdminPermissions.WORLD)) {
            event.isCancelled = true
            event.player.sendMessage(Component.text("[Pay Stash] Supplier Payment Stashes cannot be broken!", RED))
            return
        }
        event.isCancelled = true
        removePayStash(ps.id)
        event.player.sendMessage(Component.text("[Pay Stash] Removed '${ps.id}'.", NamedTextColor.YELLOW))
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onInteractPayStash(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        val b = event.clickedBlock ?: return
        val ps = payStashes.values.firstOrNull {
            it.worldName.equals(b.world.name, ignoreCase = true) && it.x == b.x && it.y == b.y && it.z == b.z
        } ?: return

        if (event.action == Action.LEFT_CLICK_BLOCK) {
            if (event.com.northcity.dialog.util.AdminPermissions.isAdmin(player, com.northcity.dialog.util.AdminPermissions.WORLD) && event.player.isSneaking) {
                event.isCancelled = true
                removePayStash(ps.id)
                event.player.sendMessage(Component.text("[Pay Stash] Removed '${ps.id}'.", NamedTextColor.YELLOW))
                playSound(event.player, "minecraft:block.iron_trapdoor.open", 0.9f)
            }
            return
        }
        if (event.action != Action.RIGHT_CLICK_BLOCK) return
        event.isCancelled = true
        openPayStashGui(event.player, ps)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onPayStashMenuClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? SupplierPayStashHolder ?: return
        val player = event.whoClicked as? Player ?: return
        event.isCancelled = true

        val now = System.currentTimeMillis()
        val last = clickDebounceMs[player.uniqueId] ?: 0L
        if (now - last < 200L) return
        clickDebounceMs[player.uniqueId] = now

        val ps = payStashes[holder.stashId] ?: run {
            player.closeInventory()
            return
        }
        val sup = SupplierManager.getSupplier(holder.supplierId) ?: run {
            player.closeInventory()
            return
        }

        // A. Player clicked a physical Cash Bundle in their OWN bottom inventory -> deposit into their private stash slot!
        if (event.clickedInventory == event.view.bottomInventory) {
            if (event.click != ClickType.LEFT && event.click != ClickType.RIGHT && event.click != ClickType.SHIFT_LEFT) return
            val clicked = event.view.bottomInventory.getItem(event.slot) ?: return
            val bundleVal = clicked.itemMeta?.persistentDataContainer?.get(BankManager.cashValueKey, PersistentDataType.DOUBLE)
            if (bundleVal == null || bundleVal <= 0.0) {
                player.sendMessage(Component.text("[Pay Stash] Only physical Cash Bundles can be placed in slots, or use the green Quick-Pay buttons!", ACCENT))
                playSound(player, "minecraft:entity.villager.no", 1.0f)
                return
            }
            val list = privateCashSlots.computeIfAbsent(keyOf(player.uniqueId, sup.id)) { mutableListOf() }
            if (list.size >= PRIVATE_CASH_SLOTS) {
                player.sendMessage(Component.text("[Pay Stash] Your 5 private slots are full — click Submit Placed Cash first!", RED))
                return
            }
            if (clicked.amount <= 1) event.view.bottomInventory.setItem(event.slot, null) else clicked.amount -= 1
            list.add(bundleVal)
            savePrivateSlots()
            playSound(player, "minecraft:entity.item.pickup", 1.25f)
            openPayStashGui(player, ps)
            return
        }

        // B. Top Inventory Buttons
        if (event.clickedInventory != event.view.topInventory) return
        val action = holder.slotActionMap[event.slot] ?: return
        when {
            action == "close" -> player.closeInventory()
            action.startsWith("take_bundle:") -> {
                val idx = action.removePrefix("take_bundle:").toIntOrNull() ?: return
                val list = privateCashSlots[keyOf(player.uniqueId, sup.id)] ?: return
                if (idx !in list.indices) return
                val amt = list.removeAt(idx)
                savePrivateSlots()
                val bundle = BankManager.createCashBundleItem(amt)
                player.inventory.addItem(bundle).values.forEach { player.world.dropItemNaturally(player.location, it) }
                playSound(player, "minecraft:entity.item.pickup", 0.95f)
                openPayStashGui(player, ps)
            }
            action == "pay_bundles" -> {
                val list = privateCashSlots[keyOf(player.uniqueId, sup.id)]
                if (list.isNullOrEmpty()) {
                    playSound(player, "minecraft:entity.villager.no", 0.95f)
                    return
                }
                val debt = getDebt(player.uniqueId, sup.id)
                if (debt < 1.0) {
                    player.sendMessage(Component.text("[${sup.name}] You don't owe me anything right now!", GREEN))
                    return
                }
                val totalPlaced = list.sum()
                list.clear()
                savePrivateSlots()
                val surplus = (totalPlaced - debt).coerceAtLeast(0.0)
                applyDebtPayment(player, sup, totalPlaced)
                if (surplus >= 1.0) {
                    if (MoneyHook.isVaultConnected()) {
                        MoneyEffectManager.depositCashWithEffect(player, surplus)
                    } else {
                        MoneyEffectManager.triggerEffect(player, MoneySlot.CASH, surplus)
                    }
                    DialogManager.refreshPlayerNow(player)
                }
                openPayStashGui(player, ps)
            }
            action.startsWith("quick:") -> {
                val cap = action.removePrefix("quick:").toDoubleOrNull() ?: return
                val debt = getDebt(player.uniqueId, sup.id)
                if (debt < 1.0) return
                val toPay = minOf(cap, debt)
                if (MoneyHook.isVaultConnected()) {
                    if (!MoneyHook.hasEnough(player, toPay)) {
                        val sym = DialogConfig.moneyHud.currencySymbol
                        player.sendMessage(Component.text("[Pay Stash] You need ${MoneyHook.formatCurrency(toPay, sym, false)} in Cash.", RED))
                        playSound(player, "minecraft:entity.villager.no", 0.9f)
                        return
                    }
                    if (!MoneyEffectManager.withdrawCashWithEffect(player, toPay)) return
                    DialogManager.refreshPlayerNow(player)
                }
                applyDebtPayment(player, sup, toPay)
                openPayStashGui(player, ps)
            }
            action == "pay_full" -> {
                val debt = getDebt(player.uniqueId, sup.id)
                if (debt < 1.0) return
                if (MoneyHook.isVaultConnected()) {
                    if (!MoneyHook.hasEnough(player, debt)) {
                        val sym = DialogConfig.moneyHud.currencySymbol
                        player.sendMessage(Component.text("[Pay Stash] You need ${MoneyHook.formatCurrency(debt, sym, false)} Cash to pay off your full debt.", RED))
                        playSound(player, "minecraft:entity.villager.no", 0.9f)
                        return
                    }
                    if (!MoneyEffectManager.withdrawCashWithEffect(player, debt)) return
                    DialogManager.refreshPlayerNow(player)
                }
                applyDebtPayment(player, sup, debt)
                openPayStashGui(player, ps)
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onPayStashDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is SupplierPayStashHolder) event.isCancelled = true
    }

    private fun playSound(player: Player, id: String, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key(id), Sound.Source.MASTER, 0.7f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }

    // ==========================================================
    // 5. Persistence (SQLite / MySQL / YAML via SafeStorage)
    // ==========================================================
    private fun loadPayStashes() {
        payStashes.clear()
        val yaml = SafeStorage.loadYaml(stashesFile)
        val root = yaml.getConfigurationSection("pay-stashes") ?: return
        for (id in root.getKeys(false)) {
            val s = root.getConfigurationSection(id) ?: continue
            val supId = s.getString("supplier")?.lowercase() ?: continue
            val w = s.getString("world") ?: continue
            payStashes[id.lowercase()] = SupplierPayStash(
                id = id.lowercase(),
                supplierId = supId,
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

    private fun savePayStashes() {
        if (!::stashesFile.isInitialized) return
        val yaml = YamlConfiguration()
        for ((id, ps) in payStashes) {
            val p = "pay-stashes.$id"
            yaml.set("$p.supplier", ps.supplierId)
            yaml.set("$p.label", ps.label)
            yaml.set("$p.world", ps.worldName)
            yaml.set("$p.x", ps.x)
            yaml.set("$p.y", ps.y)
            yaml.set("$p.z", ps.z)
            yaml.set("$p.facing", ps.facing)
            yaml.set("$p.wall-mounted", ps.wallMounted)
        }
        SafeStorage.saveYamlAsync(stashesFile, yaml)
    }

    private fun loadDebts() {
        playerDebts.clear()
        val yaml = SafeStorage.loadYaml(debtsFile)
        val root = yaml.getConfigurationSection("debts") ?: return
        for (safeKey in root.getKeys(false)) {
            val v = root.getDouble(safeKey, 0.0)
            if (v >= 0.01) playerDebts[safeKey.replace("__", ":")] = v
        }
    }

    private fun saveDebts() {
        if (!::debtsFile.isInitialized) return
        val yaml = YamlConfiguration()
        for ((k, v) in playerDebts) {
            if (v >= 0.01) yaml.set("debts.${k.replace(":", "__")}", v)
        }
        SafeStorage.saveYamlAsync(debtsFile, yaml)
    }

    private fun loadPrivateSlots() {
        privateCashSlots.clear()
        val yaml = SafeStorage.loadYaml(slotsFile)
        val root = yaml.getConfigurationSection("slots") ?: return
        for (safeKey in root.getKeys(false)) {
            val list = root.getDoubleList(safeKey).filter { it > 0.0 }.take(PRIVATE_CASH_SLOTS).toMutableList()
            if (list.isNotEmpty()) privateCashSlots[safeKey.replace("__", ":")] = list
        }
    }

    private fun savePrivateSlots() {
        if (!::slotsFile.isInitialized) return
        val yaml = YamlConfiguration()
        for ((k, list) in privateCashSlots) {
            if (list.isNotEmpty()) yaml.set("slots.${k.replace(":", "__")}", list.toList())
        }
        SafeStorage.saveYamlAsync(slotsFile, yaml)
    }
}
