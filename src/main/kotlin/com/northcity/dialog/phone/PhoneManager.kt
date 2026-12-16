package com.northcity.dialog.phone

import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.sales.DealerManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.steal.StealManager
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.command.Command
import org.bukkit.command.CommandExecutor
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.Event
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import kotlin.math.roundToInt

enum class PhoneScreen {
    HOME,
    MESSAGES,
    SCHEDULE_ORDER,
    PRODUCTS,
    DEALERS_LIST,
    DEALER_CUSTOMERS,
    SUPPLIERS_LIST,
    SUPPLIER_ORDER,
    SUPPLIER_DIRECT_MEETUP
}

class PhoneMenuHolder(
    val screen: PhoneScreen,
    val contextId: String? = null, // orderId, dealerId, or supplierId
    val slotActionMap: MutableMap<Int, String> = mutableMapOf()
) : InventoryHolder {
    lateinit var inv: Inventory
    override fun getInventory(): Inventory = inv
}

object PhoneManager : Listener {
    private val ACCENT = TextColor.color(0xFCC860)
    private val BLUE = TextColor.color(0x58C4F6)
    private val GREEN = TextColor.color(0x5BFF82)
    private val PURPLE = TextColor.color(0xC87DFF)
    private val RED = TextColor.color(0xFF5E5E)

    private lateinit var plugin: Plugin
    lateinit var phoneItemKey: NamespacedKey
        private set
    private val phoneClickMs = java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>()

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.phoneItemKey = NamespacedKey(plugin, "nc_smartphone")
        Bukkit.getPluginManager().registerEvents(this, plugin)
    }

    fun shutdown() {
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    @Suppress("DEPRECATION")
    fun createPhoneItem(): ItemStack = ItemStack(Material.CLOCK, 1).apply {
        editMeta { m ->
            m.setCustomModelData(1801)
            FarmingItems.applySchedule1Tooltip(
                meta = m,
                title = "Smartphone",
                subtitleText = "North City Mobile OS",
                subtitleColor = BLUE,
                description = "Right-click to open your Phone Apps (Map, Dealers, Messages, Products, Suppliers). Shift+Right-Click to open GPS Map directly.",
                footer = "Shortcuts: /phone (P) | /map (M)"
            )
            m.persistentDataContainer.set(phoneItemKey, PersistentDataType.BYTE, 1.toByte())
        }
    }

    fun isPhoneItem(stack: ItemStack?): Boolean =
        stack?.itemMeta?.persistentDataContainer?.get(phoneItemKey, PersistentDataType.BYTE) == 1.toByte()

    const val PHONE_SLOT = 8 // Hotbar Slot 9 (0-indexed = 8)

    fun hasPhoneInInventory(player: Player): Boolean =
        player.inventory.contents.any { isPhoneItem(it) }

    /**
     * Pins the Smartphone permanently in Hotbar Slot 9 (index 8).
     * Safely relocates any other item currently sitting in Slot 9 to a free slot (zero item loss),
     * and cleans up any stray duplicate Smartphones from other slots.
     */
    fun givePhone(player: Player) {
        val inv = player.inventory
        // Remove any stray duplicate smartphones outside slot 8
        for (slot in 0 until inv.size) {
            if (slot != PHONE_SLOT && isPhoneItem(inv.getItem(slot))) {
                inv.setItem(slot, null)
            }
        }
        if (isPhoneItem(inv.itemInOffHand)) {
            inv.setItemInOffHand(null)
        }

        val currentInSlot9 = inv.getItem(PHONE_SLOT)
        if (isPhoneItem(currentInSlot9)) return

        // Place Smartphone into Slot 9 first, then safely return any displaced item
        inv.setItem(PHONE_SLOT, createPhoneItem())
        if (currentInSlot9 != null && !currentInSlot9.type.isAir) {
            val leftovers = inv.addItem(currentInSlot9)
            for (extra in leftovers.values) {
                player.world.dropItemNaturally(player.location, extra)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun appIcon(cmd: Int, title: String, sub: String, subCol: TextColor, description: String, footer: String? = null): ItemStack {
        return ItemStack(Material.PAPER, 1).apply {
            editMeta { m ->
                m.setCustomModelData(cmd)
                FarmingItems.applySchedule1Tooltip(m, title, sub, subCol, description, footer)
            }
        }
    }

    // ==========================================================
    // 1. Phone Home Screen (Live Time, Day Period & All 5 Apps)
    // ==========================================================
    fun openHome(player: Player) {
        if (!DialogConfig.phone.enabled) return
        val holder = PhoneMenuHolder(PhoneScreen.HOME)
        val time24 = DayPeriod.formatClock24(player.world.time)
        val period = DayPeriod.current(player.world.time)
        val dayNum = DayPeriod.dayNumber(player.world.fullTime)

        val inv = Bukkit.createInventory(
            holder,
            27,
            Component.text("Phone | Day $dayNum • $time24 (${period.displayName})", ACCENT)
        )
        holder.inv = inv

        val unread = PhoneNotificationManager.unreadCount(player.uniqueId)
        val listedCount = ProductCatalogManager.getListedProducts(player.uniqueId).size
        val hiredCount = DealerManager.hiredCount(player.uniqueId)

        // Slot 4: Live Time & Day Period Widget
        val clock12 = DayPeriod.formatClock12(player.world.time)
        inv.setItem(
            4,
            appIcon(
                cmd = 3206,
                title = "Day $dayNum — $clock12",
                sub = "${period.displayName} (${period.timeRange})",
                subCol = period.color,
                description = "Live North City clock. Each day has 4 periods: Morning, Afternoon, Evening, and Late Night.",
                footer = "24h Clock: $time24"
            )
        )

        // Row 2: The 5 Core Apps
        inv.setItem(
            10,
            appIcon(
                cmd = 3201,
                title = "Map",
                sub = "North City GPS",
                subCol = BLUE,
                description = "View your live position, WorldGuard district, and distance pins to all Shops, Dealers, Stashes & Meetups."
            )
        )
        inv.setItem(
            11,
            appIcon(
                cmd = 3202,
                title = "Dealers",
                sub = "$hiredCount Hired Dealer(s)",
                subCol = PURPLE,
                description = "Manage hired dealers remotely, check 5-slot stock & cash, and assign specific city customers to each dealer."
            )
        )
        val bankBal = com.northcity.dialog.economy.BankManager.getBankBalance(player.uniqueId)
        val bankStr = MoneyHook.formatCurrency(bankBal, DialogConfig.moneyHud.currencySymbol, false)
        inv.setItem(
            12,
            appIcon(
                cmd = 3207,
                title = "Bank & Laundering",
                sub = "Bank: $bankStr",
                subCol = BLUE,
                description = "Check your clean Bank balance, remaining weekly ATM deposit cap, and manage your laundering front businesses."
            )
        )
        inv.setItem(
            13,
            appIcon(
                cmd = 3203,
                title = if (unread > 0) "Messages ($unread New)" else "Messages",
                sub = if (unread > 0) "$unread Unread Notifications" else "All Caught Up",
                subCol = if (unread > 0) GREEN else NamedTextColor.GRAY,
                description = "Receive customer orders, schedule meetups across 4 day periods, and read dealer & dead-drop stash alerts."
            )
        )
        val curRank = com.northcity.dialog.progression.RankManager.getRank(player.uniqueId)
        val curXp = com.northcity.dialog.progression.RankManager.getXp(player.uniqueId)
        val pct = com.northcity.dialog.progression.RankManager.getProgressPercent(player.uniqueId)
        val nextRank = curRank.next()
        val nextLine = if (nextRank != null) "Next: ${nextRank.displayName} (${com.northcity.dialog.progression.RankManager.getXpToNext(player.uniqueId)} XP left)" else "MAX RANK REACHED!"
        inv.setItem(
            14,
            appIcon(
                cmd = 3208,
                title = "Rank: ${curRank.displayName}",
                sub = "$curXp XP ($pct%) • $nextLine",
                subCol = curRank.color,
                description = "Current Unlocks: ${curRank.unlocksSummary}. Complete deals, harvests, machines & laundering to earn XP!"
            )
        )
        inv.setItem(
            15,
            appIcon(
                cmd = 3204,
                title = "Products",
                sub = "$listedCount Listed for Sale",
                subCol = TextColor.color(0x7CD676),
                description = "Publish products for sale so customers send orders, and browse every custom mix recipe you discovered."
            )
        )
        inv.setItem(
            16,
            appIcon(
                cmd = 3205,
                title = "Suppliers",
                sub = "Dead Drops & Meetups",
                subCol = ACCENT,
                description = "Order seeds & supplies to random city stashes, build trust, and unlock face-to-face meetups above 90% trust."
            )
        )

        val close = ItemStack(Material.BARRIER, 1).apply {
            editMeta { m -> m.displayName(Component.text("Put Away Phone", RED, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false)) }
        }
        inv.setItem(22, close)

        player.openInventory(inv)
        playClick(player, 1.25f)
    }

    // ==========================================================
    // 2. Messages & Notifications App (Inbox + Schedule Customer Meetup)
    // ==========================================================
    fun openMessages(player: Player) {
        val holder = PhoneMenuHolder(PhoneScreen.MESSAGES)
        val period = DayPeriod.current(player.world.time)
        val clock = DayPeriod.formatClock24(player.world.time)
        val inv = Bukkit.createInventory(
            holder,
            36,
            Component.text("Messages | $clock (${period.displayName})", GREEN)
        )
        holder.inv = inv

        val notifs = PhoneNotificationManager.getAll(player.uniqueId)
        for ((idx, n) in notifs.take(27).withIndex()) {
            val mat = when (n.kind) {
                NotificationKind.CUSTOMER_ORDER -> Material.EMERALD
                NotificationKind.DEALER_OUT_OF_STOCK -> Material.REDSTONE
                NotificationKind.STASH_DROP -> Material.BARREL
                NotificationKind.SUPPLIER_MEETUP -> Material.ENDER_PEARL
                NotificationKind.INFO -> Material.PAPER
            }
            val badge = if (!n.read) "[NEW] ${n.kind.label}" else n.kind.label
            val footer = when (n.kind) {
                NotificationKind.CUSTOMER_ORDER -> "L-Click: Schedule Meetup | R-Click: Delete"
                else -> "L-Click: Mark Read | R-Click: Delete"
            }
            val item = ItemStack(mat, 1).apply {
                editMeta { m ->
                    FarmingItems.applySchedule1Tooltip(
                        meta = m,
                        title = "${n.sender}: ${n.title}",
                        subtitleText = badge,
                        subtitleColor = n.kind.color,
                        description = n.body,
                        footer = footer
                    )
                }
            }
            inv.setItem(idx, item)
            holder.slotActionMap[idx] = n.id
        }

        inv.setItem(27, backHomeButton())
        val markAll = ItemStack(Material.LIME_DYE, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(m, "Mark All Read", "Inbox Action", GREEN, "Clears the unread badge on all notifications.")
            }
        }
        inv.setItem(31, markAll)

        val close = ItemStack(Material.BARRIER, 1).apply {
            editMeta { m -> m.displayName(Component.text("Close", RED, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false)) }
        }
        inv.setItem(35, close)

        player.openInventory(inv)
    }

    fun openScheduleOrder(player: Player, orderId: String) {
        val ord = CustomerOrderManager.getOrder(orderId)
        if (ord == null || ord.state != OrderState.PENDING_SCHEDULE) {
            player.sendMessage(Component.text("[Phone] This customer order is already scheduled or expired.", ACCENT))
            openMessages(player)
            return
        }

        val holder = PhoneMenuHolder(PhoneScreen.SCHEDULE_ORDER, contextId = orderId)
        val clock = DayPeriod.formatClock24(player.world.time)
        val inv = Bukkit.createInventory(
            holder,
            36,
            Component.text("Schedule & Price: ${ord.customerName} ($clock)", GREEN)
        )
        holder.inv = inv

        val sym = DialogConfig.moneyHud.currencySymbol
        val baseStr = MoneyHook.formatCurrency(ord.offerCash, sym, false)
        val askStr = MoneyHook.formatCurrency(ord.askingPrice, sym, false)
        val chance = CustomerOrderManager.computeOrderAcceptanceChance(ord)
        val chanceCol = when {
            chance >= 75 -> GREEN
            chance >= 45 -> ACCENT
            else -> RED
        }
        val unitLbl = if (ord.isJar) "Jar(s)" else "Baggie(s)"

        val summary = ItemStack(Material.EMERALD, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "${ord.customerName} (${ord.customerStatus.displayName})",
                    subtitleText = "Asking: $askStr • Chance: $chance%",
                    subtitleColor = chanceCol,
                    description = "Wants ${ord.quantity}x ${ord.productName} $unitLbl (Initial Offer: $baseStr). Adjust your price below, then pick an available period!",
                    footer = "Budget Tier: ${ord.customerStatus.displayName}"
                )
            }
        }
        inv.setItem(4, summary)

        fun priceAdjBtn(label: String, col: TextColor, isPlus: Boolean, desc: String): ItemStack =
            ItemStack(if (isPlus) Material.GREEN_STAINED_GLASS_PANE else Material.RED_STAINED_GLASS_PANE, 1).apply {
                editMeta { m -> FarmingItems.applySchedule1Tooltip(m, label, "Set Deal Price", col, desc) }
            }

        inv.setItem(10, priceAdjBtn("-${sym}100", RED, false, "Decrease asking price by ${sym}100."))
        inv.setItem(11, priceAdjBtn("-${sym}50", TextColor.color(0xF87171), false, "Decrease asking price by ${sym}50."))
        inv.setItem(12, priceAdjBtn("-${sym}10", ACCENT, false, "Decrease asking price by ${sym}10."))

        val priceDisplay = Schedule1Catalog.createItem("cash_bundle", 1) ?: ItemStack(Material.GOLD_INGOT, 1)
        priceDisplay.editMeta { m ->
            FarmingItems.applySchedule1Tooltip(
                meta = m,
                title = "Your Price: $askStr",
                subtitleText = "Accept Chance: $chance%",
                subtitleColor = chanceCol,
                description = "Customer offered $baseStr. Raising the price increases profit, but lowers acceptance odds."
            )
        }
        inv.setItem(13, priceDisplay)

        inv.setItem(14, priceAdjBtn("+${sym}10", ACCENT, true, "Increase asking price by ${sym}10."))
        inv.setItem(15, priceAdjBtn("+${sym}50", TextColor.color(0x4ADE80), true, "Increase asking price by ${sym}50."))
        inv.setItem(16, priceAdjBtn("+${sym}100", GREEN, true, "Increase asking price by ${sym}100."))

        holder.slotActionMap[10] = "adj:-100"
        holder.slotActionMap[11] = "adj:-50"
        holder.slotActionMap[12] = "adj:-10"
        holder.slotActionMap[14] = "adj:10"
        holder.slotActionMap[15] = "adj:50"
        holder.slotActionMap[16] = "adj:100"

        val periodSlots = listOf(19, 21, 23, 25)
        val worldTime = player.world.time
        for ((i, p) in DayPeriod.entries.withIndex()) {
            val slot = periodSlots[i]
            val available = DayPeriod.canScheduleToday(worldTime, p)
            val mat = if (available) p.iconMaterial else Material.BARRIER
            val btn = ItemStack(mat, 1).apply {
                editMeta { m ->
                    FarmingItems.applySchedule1Tooltip(
                        meta = m,
                        title = "${p.displayName} ($askStr)",
                        subtitleText = if (available) "Available (${p.timeRange})" else "Period Ended (${p.timeRange})",
                        subtitleColor = if (available) p.color else RED,
                        description = if (available) {
                            "Click to pitch $askStr ($chance% chance) and schedule meetup during ${p.displayName}."
                        } else {
                            "This period has already ended today and cannot be scheduled."
                        }
                    )
                }
            }
            inv.setItem(slot, btn)
            holder.slotActionMap[slot] = "period:${p.id}"
        }

        inv.setItem(31, backButton("<- Back to Messages"))
        player.openInventory(inv)
    }

    // ==========================================================
    // 3. Products App (Base Strains + Discovered Mix Recipes + List/Unlist Toggle!)
    // ==========================================================
    fun openProducts(player: Player) {
        val holder = PhoneMenuHolder(PhoneScreen.PRODUCTS)
        val inv = Bukkit.createInventory(
            holder,
            45,
            Component.text("Products App (Click to List / Unlist)", TextColor.color(0x7CD676))
        )
        holder.inv = inv

        val products = ProductCatalogManager.getProducts(player.uniqueId)
        for ((idx, prod) in products.take(36).withIndex()) {
            val icon = FarmingItems.createBud(prod.baseStrain, com.northcity.dialog.farming.ProductRarity.STANDARD, 1, prod.isCustomMix)
            val estVal = kotlin.math.round(prod.baseStrain.baseStreetValue * 1.35 * prod.valueMultiplier).toInt()
            val statusTxt = if (prod.listed) "● LISTED FOR SALE (Receiving Orders)" else "○ UNLISTED (Hidden from Customers)"
            val statusCol = if (prod.listed) GREEN else NamedTextColor.GRAY
            icon.editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = prod.displayName,
                    subtitleText = statusTxt,
                    subtitleColor = statusCol,
                    description = prod.recipeText(),
                    footer = "Est. Baggie Value: ~$${estVal} | Click to Toggle"
                )
            }
            inv.setItem(idx, icon)
            holder.slotActionMap[idx] = prod.productId
        }

        inv.setItem(36, backHomeButton())
        val tip = ItemStack(Material.BREWING_STAND, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "Discover Custom Mixes",
                    subtitleText = "Mixing Station Recipes",
                    subtitleColor = PURPLE,
                    description = "Mix any bud with a Gas-Mart ingredient in a Mixing Station to permanently unlock its new custom strain & recipe here!"
                )
            }
        }
        inv.setItem(40, tip)
        inv.setItem(44, closeButton())
        player.openInventory(inv)
    }

    // ==========================================================
    // 4. Dealers App (Manage Hired Dealers + Assign Specific Customers Remotely!)
    // ==========================================================
    fun openDealersApp(player: Player) {
        val holder = PhoneMenuHolder(PhoneScreen.DEALERS_LIST)
        val inv = Bukkit.createInventory(
            holder,
            27,
            Component.text("Dealers App (5-Slot Cap)", PURPLE)
        )
        holder.inv = inv

        val sym = DialogConfig.moneyHud.currencySymbol
        val slots = listOf(10, 12, 14, 16)
        val ids = DealerManager.dealerIds()
        for ((i, did) in ids.take(4).withIndex()) {
            val def = DealerManager.getDealer(did) ?: continue
            val st = DealerManager.getOrCreateState(did, player.uniqueId)
            val slot = slots.getOrNull(i) ?: continue

            val mat = if (st.hired) Material.PLAYER_HEAD else Material.GRAY_DYE
            val cashStr = MoneyHook.formatCurrency(st.pendingCash, sym, false)
            val item = ItemStack(mat, 1).apply {
                editMeta { m ->
                    if (st.hired) {
                        val totalUnits = st.stock.sumOf { it.amount }
                        FarmingItems.applySchedule1Tooltip(
                            meta = m,
                            title = def.name,
                            subtitleText = "HIRED • ${st.assignedCustomers.size}/10 Customers",
                            subtitleColor = GREEN,
                            description = "Stock Slots: ${st.stock.size}/5 ($totalUnits units) | Pending Cash: $cashStr. Meet ${def.name} face-to-face to collect cash or restock!",
                            footer = "Click: Assign Unlocked Customers (Max 10)"
                        )
                    } else {
                        val feeStr = MoneyHook.formatCurrency(def.signingFee, sym, false)
                        FarmingItems.applySchedule1Tooltip(
                            meta = m,
                            title = def.name,
                            subtitleText = "NOT HIRED (Fee: $feeStr)",
                            subtitleColor = RED,
                            description = "Meet ${def.name} in ${def.subtitle} and right-click them to hire (5 stock slots, ${(def.cutPercent * 100).roundToInt()}% cut)."
                        )
                    }
                }
            }
            inv.setItem(slot, item)
            holder.slotActionMap[slot] = def.id
        }

        inv.setItem(18, backHomeButton())
        inv.setItem(26, closeButton())
        player.openInventory(inv)
    }

    fun openDealerCustomerAssignment(player: Player, dealerId: String) {
        val def = DealerManager.getDealer(dealerId) ?: return
        val st = DealerManager.getOrCreateState(dealerId, player.uniqueId)
        if (!st.hired) {
            openDealersApp(player)
            return
        }

        val holder = PhoneMenuHolder(PhoneScreen.DEALER_CUSTOMERS, contextId = dealerId)
        val inv = Bukkit.createInventory(
            holder,
            45,
            Component.text("Assign Customers -> ${def.name} (${st.assignedCustomers.size}/10)", def.accentColor)
        )
        holder.inv = inv

        val allCust = CustomerOrderManager.allCustomers()
        for ((idx, cust) in allCust.take(36).withIndex()) {
            val unlocked = CustomerOrderManager.isCustomerUnlocked(player.uniqueId, cust.id)
            val ownerDealer = DealerManager.findAssignedDealerId(player.uniqueId, cust.id)
            val assignedHere = unlocked && (ownerDealer == def.id)
            val assignedOther = unlocked && (ownerDealer != null && ownerDealer != def.id)

            val mat = when {
                !unlocked -> Material.RED_STAINED_GLASS_PANE
                assignedHere -> Material.LIME_CONCRETE
                assignedOther -> Material.ORANGE_CONCRETE
                else -> Material.LIGHT_GRAY_CONCRETE
            }
            val sub = when {
                !unlocked -> "🔒 LOCKED — Give Free Sample First"
                assignedHere -> "✔ ASSIGNED TO ${def.name.uppercase()}"
                assignedOther -> "Assigned to another dealer ($ownerDealer)"
                else -> "Unlocked (${cust.status.displayName})"
            }
            val subCol = when {
                !unlocked -> RED
                assignedHere -> GREEN
                assignedOther -> ACCENT
                else -> cust.status.color
            }

            val icon = ItemStack(mat, 1).apply {
                editMeta { m ->
                    FarmingItems.applySchedule1Tooltip(
                        meta = m,
                        title = cust.name,
                        subtitleText = sub,
                        subtitleColor = subCol,
                        description = "District: ${cust.district} | Tier: ${cust.status.displayName}. Likes: ${cust.favoriteStrain.displayName} (${cust.preferredEffects.joinToString(", ")}).",
                        footer = when {
                            !unlocked -> "Find & offer a Free Sample to unlock!"
                            assignedHere -> "Click to Unassign"
                            else -> "Click to Assign to ${def.name}"
                        }
                    )
                }
            }
            inv.setItem(idx, icon)
            holder.slotActionMap[idx] = cust.id
        }

        inv.setItem(36, backButton("<- Back to Dealers"))
        inv.setItem(44, closeButton())
        player.openInventory(inv)
    }

    // ==========================================================
    // 5. Suppliers App (Order Seeds to Random Stash + >90% Trust Face-to-Face Meetup!)
    // ==========================================================
    fun openSuppliersList(player: Player) {
        val holder = PhoneMenuHolder(PhoneScreen.SUPPLIERS_LIST)
        val inv = Bukkit.createInventory(
            holder,
            27,
            Component.text("Suppliers (Dead Drops & Meetups)", ACCENT)
        )
        holder.inv = inv

        val slots = listOf(11, 13, 15)
        val stashesAvail = SupplierManager.stashCount()
        for ((i, sup) in SupplierManager.allSuppliers().take(3).withIndex()) {
            val slot = slots[i]
            val trust = SupplierManager.getTrust(player.uniqueId, sup.id)
            val unlocked = trust > 90
            val mat = when (sup.id) {
                "albert" -> Material.WHEAT_SEEDS
                "shirley" -> Material.AMETHYST_SHARD
                else -> Material.KELP
            }
            val item = ItemStack(mat, 1).apply {
                editMeta { m ->
                    FarmingItems.applySchedule1Tooltip(
                        meta = m,
                        title = sup.name,
                        subtitleText = "Trust: $trust% | Debt: ${MoneyHook.formatCurrency(SupplierPaymentStashManager.getDebt(player.uniqueId, sup.id), DialogConfig.moneyHud.currencySymbol, false)} / ${MoneyHook.formatCurrency(SupplierPaymentStashManager.getCreditLimit(player.uniqueId, sup.id), DialogConfig.moneyHud.currencySymbol, false)}",
                        subtitleColor = if (SupplierPaymentStashManager.getRemainingCredit(player.uniqueId, sup.id) < 30.0) RED else if (unlocked) GREEN else sup.accentColor,
                        description = "${sup.subtitle}. Dead drops charge your Credit Line — pay off debt at ${sup.name}'s private Payment Stash!",
                        footer = "City Stashes: $stashesAvail | Pending Drops: ${SupplierManager.pendingDropCountFor(player.uniqueId)}"
                    )
                }
            }
            inv.setItem(slot, item)
            holder.slotActionMap[slot] = sup.id
        }

        inv.setItem(18, backHomeButton())
        inv.setItem(26, closeButton())
        player.openInventory(inv)
    }

    fun openSupplierOrderMenu(player: Player, supplierId: String) {
        val sup = SupplierManager.getSupplier(supplierId) ?: return
        val holder = PhoneMenuHolder(PhoneScreen.SUPPLIER_ORDER, contextId = sup.id)
        val trust = SupplierManager.getTrust(player.uniqueId, sup.id)
        val inv = Bukkit.createInventory(
            holder,
            27,
            Component.text("${sup.name} | Trust: $trust%", sup.accentColor)
        )
        holder.inv = inv

        val sym = DialogConfig.moneyHud.currencySymbol
        val itemSlots = listOf(10, 11, 12, 13, 14)
        for ((i, offer) in sup.items.take(5).withIndex()) {
            val slot = itemSlots[i]
            val icon = Schedule1Catalog.createItem(offer.catalogId, 1) ?: continue
            val priceStr = MoneyHook.formatCurrency(offer.price, sym, false)
            val reqRank = com.northcity.dialog.progression.RankManager.requiredRankForItem(offer.catalogId)
            val unlockedItem = com.northcity.dialog.progression.RankManager.canPlayerUseItem(player, offer.catalogId)
            icon.editMeta { m ->
                val lore = m.lore()?.toMutableList() ?: mutableListOf()
                lore.add(Component.empty())
                if (!unlockedItem) {
                    lore.add(Component.text("🔒 LOCKED — Requires ${reqRank.displayName}", RED, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
                    lore.add(Component.text("Dead-Drop Price: $priceStr / unit", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false))
                } else {
                    lore.add(Component.text("Dead-Drop Price: $priceStr / unit", GREEN, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
                    lore.add(Component.text("L-Click: Order 1x | R-Click: Order 5x | Shift: 10x", ACCENT).decoration(TextDecoration.ITALIC, false))
                }
                m.lore(lore)
            }
            inv.setItem(slot, icon)
            holder.slotActionMap[slot] = offer.catalogId
        }

        // Slot 16: Request Face-to-Face Meetup Button (Unlocked at Trust > 90%!)
        val unlocked = trust > 90
        val meetBtn = ItemStack(if (unlocked) Material.ENDER_PEARL else Material.GRAY_DYE, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "Meet Face-to-Face",
                    subtitleText = if (unlocked) "UNLOCKED (Trust: $trust%)" else "LOCKED (Need >90% Trust — Current: $trust%)",
                    subtitleColor = if (unlocked) GREEN else RED,
                    description = if (unlocked) {
                        "Request a timed face-to-face meeting with ${sup.name} at a random city meetup spot."
                    } else {
                        "Keep ordering via dead drops until your trust with ${sup.name} exceeds 90%."
                    }
                )
            }
        }
        inv.setItem(16, meetBtn)

        // Slot 22: Live Debt & Credit Status Card with Payment Stash Location!
        val debt = SupplierPaymentStashManager.getDebt(player.uniqueId, sup.id)
        val lim = SupplierPaymentStashManager.getCreditLimit(player.uniqueId, sup.id)
        val rem = SupplierPaymentStashManager.getRemainingCredit(player.uniqueId, sup.id)
        val paySpot = SupplierPaymentStashManager.getPayStashesFor(sup.id).firstOrNull()
        val payLocStr = if (paySpot != null) "Pay at '${paySpot.label}' (X:${paySpot.x}, Y:${paySpot.y}, Z:${paySpot.z})" else "No Payment Stash placed yet!"
        val debtCard = Schedule1Catalog.createItem("cash_bundle", 1) ?: ItemStack(Material.EMERALD, 1)
        debtCard.editMeta { m ->
            FarmingItems.applySchedule1Tooltip(
                meta = m,
                title = "Credit Line (${sup.name})",
                subtitleText = "Debt: ${MoneyHook.formatCurrency(debt, sym, false)} / ${MoneyHook.formatCurrency(lim, sym, false)}",
                subtitleColor = if (debt > 0.01) ACCENT else GREEN,
                description = "Remaining Credit: ${MoneyHook.formatCurrency(rem, sym, false)}. $payLocStr.",
                footer = "Pay in ${sup.name}'s private stash to keep ordering!"
            )
        }
        inv.setItem(22, debtCard)

        inv.setItem(18, backButton("<- Back to Suppliers"))
        inv.setItem(26, closeButton())
        player.openInventory(inv)
    }

    fun openSupplierDirectMeetupMenu(player: Player, supplierId: String) {
        val sup = SupplierManager.getSupplier(supplierId) ?: return
        val holder = PhoneMenuHolder(PhoneScreen.SUPPLIER_DIRECT_MEETUP, contextId = sup.id)
        val inv = Bukkit.createInventory(
            holder,
            27,
            Component.text("${sup.name} — Direct Handover (-10%)", sup.accentColor)
        )
        holder.inv = inv

        val sym = DialogConfig.moneyHud.currencySymbol
        val itemSlots = listOf(10, 11, 12, 13, 14)
        for ((i, offer) in sup.items.take(5).withIndex()) {
            val slot = itemSlots[i]
            val icon = Schedule1Catalog.createItem(offer.catalogId, 1) ?: continue
            val directPrice = kotlin.math.round(offer.price * 0.90).coerceAtLeast(1.0)
            val priceStr = MoneyHook.formatCurrency(directPrice, sym, false)
            val reqRank = com.northcity.dialog.progression.RankManager.requiredRankForItem(offer.catalogId)
            val unlockedItem = com.northcity.dialog.progression.RankManager.canPlayerUseItem(player, offer.catalogId)
            icon.editMeta { m ->
                val lore = m.lore()?.toMutableList() ?: mutableListOf()
                lore.add(Component.empty())
                if (!unlockedItem) {
                    lore.add(Component.text("🔒 LOCKED — Requires ${reqRank.displayName}", RED, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
                } else {
                    lore.add(Component.text("Direct Meetup Price: $priceStr (-10% Loyal Cut)", GREEN, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
                    lore.add(Component.text("Instant Handover! L: 1x | R: 5x | Shift: 10x", ACCENT).decoration(TextDecoration.ITALIC, false))
                }
                m.lore(lore)
            }
            inv.setItem(slot, icon)
            holder.slotActionMap[slot] = offer.catalogId
        }

        inv.setItem(22, closeButton())
        player.openInventory(inv)
    }

    private fun backHomeButton(): ItemStack = backButton("<- Phone Home")

    private fun backButton(label: String): ItemStack = ItemStack(Material.ARROW, 1).apply {
        editMeta { m -> m.displayName(Component.text(label, ACCENT, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false)) }
    }

    private fun closeButton(): ItemStack = ItemStack(Material.BARRIER, 1).apply {
        editMeta { m -> m.displayName(Component.text("Close", RED, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false)) }
    }

    // ==========================================================
    // 6. Click Handlers & Physical Phone / Shortcut Listeners
    // ==========================================================
    @EventHandler(priority = EventPriority.HIGHEST)
    fun onPhoneClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? PhoneMenuHolder ?: return
        val player = event.whoClicked as? Player ?: return
        event.isCancelled = true
        if (event.clickedInventory != event.view.topInventory) return

        val now = System.currentTimeMillis()
        val lastClick = phoneClickMs[player.uniqueId] ?: 0L
        if (now - lastClick < 180L) return
        phoneClickMs[player.uniqueId] = now

        val slot = event.slot
        when (holder.screen) {
            PhoneScreen.HOME -> when (slot) {
                10 -> AerialMapManager.enterAerialMap(player)
                11 -> openDealersApp(player)
                12 -> com.northcity.dialog.economy.BankManager.openBankAppGui(player)
                13 -> openMessages(player)
                14 -> com.northcity.dialog.progression.RankUnlockMenuManager.openUnlocksGui(player, listOf(com.northcity.dialog.progression.RankManager.getRank(player.uniqueId)), isLiveRankUp = false)
                15 -> openProducts(player)
                16 -> openSuppliersList(player)
                22 -> player.closeInventory()
            }
            PhoneScreen.MESSAGES -> when (slot) {
                27 -> openHome(player)
                31 -> {
                    PhoneNotificationManager.markAllRead(player.uniqueId)
                    playClick(player, 1.35f)
                    openMessages(player)
                }
                35 -> player.closeInventory()
                else -> {
                    val notifId = holder.slotActionMap[slot] ?: return
                    val notif = PhoneNotificationManager.getAll(player.uniqueId).firstOrNull { it.id == notifId } ?: return
                    if (event.click == ClickType.RIGHT) {
                        PhoneNotificationManager.removeNotification(player.uniqueId, notifId)
                        playClick(player, 0.85f)
                        openMessages(player)
                        return
                    }
                    PhoneNotificationManager.markRead(player.uniqueId, notifId)
                    if (notif.kind == NotificationKind.CUSTOMER_ORDER && notif.refId != null) {
                        openScheduleOrder(player, notif.refId)
                    } else {
                        playClick(player, 1.15f)
                        openMessages(player)
                    }
                }
            }
            PhoneScreen.SCHEDULE_ORDER -> {
                if (slot == 31) {
                    openMessages(player)
                    return
                }
                val action = holder.slotActionMap[slot] ?: return
                val orderId = holder.contextId ?: return
                if (action.startsWith("adj:")) {
                    val delta = action.removePrefix("adj:").toDoubleOrNull() ?: return
                    if (CustomerOrderManager.adjustOrderAskingPrice(orderId, delta)) {
                        playClick(player, if (delta > 0) 1.25f else 0.95f)
                        openScheduleOrder(player, orderId)
                    }
                    return
                }
                if (action.startsWith("period:")) {
                    val period = DayPeriod.parse(action.removePrefix("period:")) ?: return
                    if (CustomerOrderManager.scheduleOrderMeetup(player, orderId, period)) {
                        player.closeInventory()
                    }
                }
            }
            PhoneScreen.PRODUCTS -> when (slot) {
                36 -> openHome(player)
                44 -> player.closeInventory()
                else -> {
                    val pid = holder.slotActionMap[slot] ?: return
                    val nowListed = ProductCatalogManager.toggleListed(player.uniqueId, pid) ?: return
                    playClick(player, if (nowListed) 1.45f else 0.95f)
                    openProducts(player)
                }
            }
            PhoneScreen.DEALERS_LIST -> when (slot) {
                18 -> openHome(player)
                26 -> player.closeInventory()
                else -> {
                    val did = holder.slotActionMap[slot] ?: return
                    val st = DealerManager.getOrCreateState(did, player.uniqueId)
                    if (!st.hired) {
                        playClick(player, 0.85f)
                        return
                    }
                    openDealerCustomerAssignment(player, did)
                }
            }
            PhoneScreen.DEALER_CUSTOMERS -> when (slot) {
                36 -> openDealersApp(player)
                44 -> player.closeInventory()
                else -> {
                    val custId = holder.slotActionMap[slot] ?: return
                    val did = holder.contextId ?: return
                    DealerManager.toggleCustomerAssignment(player, did, custId)
                    playClick(player, 1.25f)
                    openDealerCustomerAssignment(player, did)
                }
            }
            PhoneScreen.SUPPLIERS_LIST -> when (slot) {
                18 -> openHome(player)
                26 -> player.closeInventory()
                else -> {
                    val sid = holder.slotActionMap[slot] ?: return
                    openSupplierOrderMenu(player, sid)
                }
            }
            PhoneScreen.SUPPLIER_ORDER -> when (slot) {
                18 -> openSuppliersList(player)
                26 -> player.closeInventory()
                16 -> {
                    val sid = holder.contextId ?: return
                    if (SupplierManager.requestFaceToFaceMeetup(player, sid)) {
                        player.closeInventory()
                    }
                }
                else -> {
                    val cid = holder.slotActionMap[slot] ?: return
                    val sid = holder.contextId ?: return
                    val qty = when {
                        event.isShiftClick -> 10
                        event.click == ClickType.RIGHT -> 5
                        else -> 1
                    }
                    if (SupplierManager.orderDeadDrop(player, sid, cid, qty)) {
                        openSupplierOrderMenu(player, sid)
                    }
                }
            }
            PhoneScreen.SUPPLIER_DIRECT_MEETUP -> {
                if (slot == 22) {
                    player.closeInventory()
                    return
                }
                val cid = holder.slotActionMap[slot] ?: return
                val sid = holder.contextId ?: return
                val sup = SupplierManager.getSupplier(sid) ?: return
                val offer = sup.items.firstOrNull { it.catalogId == cid } ?: return
                val reqRank = com.northcity.dialog.progression.RankManager.requiredRankForItem(cid)
                if (!com.northcity.dialog.progression.RankManager.canPlayerUseItem(player, cid)) {
                    player.sendMessage(Component.text("[${sup.name}] Requires Rank ${reqRank.displayName}!", RED))
                    playClick(player, 0.8f)
                    return
                }
                val qty = when {
                    event.isShiftClick -> 10
                    event.click == ClickType.RIGHT -> 5
                    else -> 1
                }
                val unitPrice = kotlin.math.round(offer.price * 0.90).coerceAtLeast(1.0)
                val totalCost = unitPrice * qty
                if (MoneyHook.isVaultConnected()) {
                    if (!MoneyHook.hasEnough(player, totalCost)) {
                        val need = MoneyHook.formatCurrency(totalCost, DialogConfig.moneyHud.currencySymbol, false)
                        player.sendMessage(Component.text("[${sup.name}] Not enough Cash! You need $need.", RED))
                        playClick(player, 0.8f)
                        return
                    }
                    if (!com.northcity.dialog.session.MoneyEffectManager.withdrawCashWithEffect(player, totalCost)) return
                    DialogManager.refreshPlayerNow(player)
                }
                Schedule1Catalog.createItem(cid, qty)?.let { stack ->
                    player.inventory.addItem(stack).values.forEach { player.world.dropItemNaturally(player.location, it) }
                }
                playClick(player, 1.45f)
                val itemName = Schedule1Catalog.get(cid)?.displayName ?: cid
                val costStr = MoneyHook.formatCurrency(totalCost, DialogConfig.moneyHud.currencySymbol, false)
                player.sendMessage(Component.text("[${sup.name}] Handed over ${qty}x $itemName for $costStr!", GREEN))
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onPhoneDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is PhoneMenuHolder) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onRightClickPhoneItem(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        if (event.action != Action.RIGHT_CLICK_AIR && event.action != Action.RIGHT_CLICK_BLOCK) return
        // If an interactive block (Grow Pot, Machine, Stash, Door) already handled the click, don't double-open Phone!
        if (event.action == Action.RIGHT_CLICK_BLOCK && event.useInteractedBlock() == Event.Result.DENY) return
        val player = event.player
        if (!isPhoneItem(player.inventory.itemInMainHand)) return
        if (AerialMapManager.isInAerialMap(player.uniqueId) || DialogManager.get(player.uniqueId) != null || StealManager.isStealing(player.uniqueId)) return

        event.isCancelled = true
        if (player.isSneaking) {
            AerialMapManager.enterAerialMap(player)
        } else {
            openHome(player)
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onSneakSwapShortcut(event: PlayerSwapHandItemsEvent) {
        val player = event.player
        // Never allow swapping the locked Slot-9 Smartphone into Offhand!
        if (isPhoneItem(event.mainHandItem) || isPhoneItem(event.offHandItem)) {
            event.isCancelled = true
            if (DialogConfig.phone.enabled && DialogConfig.phone.openOnSneakSwapHand && player.isSneaking &&
                !AerialMapManager.isInAerialMap(player.uniqueId) && DialogManager.get(player.uniqueId) == null &&
                !StealManager.isStealing(player.uniqueId)
            ) {
                openHome(player)
            }
            return
        }
        if (!DialogConfig.phone.enabled || !DialogConfig.phone.openOnSneakSwapHand) return
        if (!player.isSneaking) return
        if (AerialMapManager.isInAerialMap(player.uniqueId) || DialogManager.get(player.uniqueId) != null || StealManager.isStealing(player.uniqueId)) return

        event.isCancelled = true
        openHome(player)
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onPhoneDropBlock(event: PlayerDropItemEvent) {
        if (isPhoneItem(event.itemDrop.itemStack)) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onPhoneSlotMoveBlock(event: InventoryClickEvent) {
        if (event.view.topInventory.holder is PhoneMenuHolder) return
        val isPhoneClicked = isPhoneItem(event.currentItem) || isPhoneItem(event.cursor)
        val isHotbarKey9 = (event.hotbarButton == PHONE_SLOT)
        val isSlot9Bottom = (event.clickedInventory == event.whoClicked.inventory && event.slot == PHONE_SLOT)
        val isCollect = (event.action == org.bukkit.event.inventory.InventoryAction.COLLECT_TO_CURSOR && isPhoneItem(event.cursor))
        if (isPhoneClicked || isHotbarKey9 || isSlot9Bottom || isCollect) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onPhoneSlotDragBlock(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is PhoneMenuHolder) return
        if (isPhoneItem(event.oldCursor)) {
            event.isCancelled = true
            return
        }
        val topSize = event.view.topInventory.size
        // In standard player inventory view, raw slot for hotbar slot 8 is topSize + 27 + 8
        for (rawSlot in event.rawSlots) {
            if (rawSlot >= topSize && event.view.convertSlot(rawSlot) == PHONE_SLOT) {
                event.isCancelled = true
                return
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onDeathKeepPhone(event: PlayerDeathEvent) {
        event.drops.removeIf { isPhoneItem(it) }
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        if (DialogConfig.phone.enabled && DialogConfig.phone.giveOnJoin) {
            givePhone(event.player)
        }
    }

    @EventHandler
    fun onRespawn(event: PlayerRespawnEvent) {
        if (DialogConfig.phone.enabled && DialogConfig.phone.giveOnJoin) {
            Bukkit.getScheduler().runTaskLater(plugin, Runnable {
                if (event.player.isOnline) givePhone(event.player)
            }, 5L)
        }
    }

    private fun playClick(player: Player, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key("minecraft:ui.button.click"), Sound.Source.MASTER, 0.55f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }
}

class PhoneShortcutCommand : CommandExecutor {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        val player = sender as? Player ?: run {
            sender.sendMessage("This command can only be used in-game.")
            return true
        }
        if (com.northcity.dialog.gameplay.IntroManager.isInIntro(player.uniqueId) ||
            DialogManager.get(player.uniqueId) != null ||
            StealManager.isStealing(player.uniqueId) ||
            AerialMapManager.isInAerialMap(player.uniqueId)
        ) {
            player.sendMessage(Component.text("[Phone] You cannot open your phone right now.", NamedTextColor.RED))
            return true
        }
        if (args.firstOrNull().equals("give", ignoreCase = true)) {
            PhoneManager.givePhone(player)
            player.sendMessage(Component.text("[Phone] Smartphone pinned to Hotbar Slot 9.", NamedTextColor.GREEN))
            return true
        }
        PhoneManager.openHome(player)
        return true
    }
}

class MapShortcutCommand : CommandExecutor {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        val player = sender as? Player ?: run {
            sender.sendMessage("This command can only be used in-game.")
            return true
        }
        if (com.northcity.dialog.gameplay.IntroManager.isInIntro(player.uniqueId) ||
            DialogManager.get(player.uniqueId) != null ||
            StealManager.isStealing(player.uniqueId)
        ) {
            player.sendMessage(Component.text("[Map] You cannot open the map right now.", NamedTextColor.RED))
            return true
        }
        when (args.firstOrNull()?.lowercase()) {
            "item" -> MapAppManager.giveLiveGpsMapItem(player)
            "list", "gui" -> MapAppManager.openMapGui(player, 0)
            "clear", "stop" -> AerialMapManager.clearRoute(player)
            else -> AerialMapManager.enterAerialMap(player)
        }
        return true
    }
}
