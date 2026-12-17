package com.northcity.dialog.phone

import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.economy.BankManager
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.farming.ProductRarity
import com.northcity.dialog.gameplay.IntroManager
import com.northcity.dialog.progression.RankManager
import com.northcity.dialog.progression.RankUnlockMenuManager
import com.northcity.dialog.sales.DealerManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.MoneyEffectManager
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
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryAction
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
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
    val contextId: String? = null,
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

    const val PHONE_SLOT = 8 // Locked permanently in Hotbar Slot 9

    private lateinit var plugin: Plugin
    lateinit var phoneItemKey: NamespacedKey
        private set
    private val phoneClickMs = ConcurrentHashMap<UUID, Long>()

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
        phoneClickMs.clear()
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
                description = "Right-click to open your Vertical Smartphone Apps (Map, Dealers, Bank, Messages, Rank, Products, Suppliers). Shift+Right-Click opens Aerial GPS Map.",
                footer = "Shortcuts: /phone (P) | /map (M)"
            )
            m.persistentDataContainer.set(phoneItemKey, PersistentDataType.BYTE, 1.toByte())
        }
    }

    fun isPhoneItem(stack: ItemStack?): Boolean =
        stack?.itemMeta?.persistentDataContainer?.get(phoneItemKey, PersistentDataType.BYTE) == 1.toByte()

    fun hasPhoneInInventory(player: Player): Boolean =
        player.inventory.contents.any { isPhoneItem(it) }

    fun givePhone(player: Player) {
        if (PhoneInventoryHider.isHidden(player.uniqueId)) return
        val inv = player.inventory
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
                FarmingItems.applyPaperModel(m, cmd)
                FarmingItems.applySchedule1Tooltip(m, title, sub, subCol, description, footer)
            }
        }
    }

    // ==========================================================
    // 1. Vertical Portrait Phone Home Screen (54-slot Custom UI)
    // ==========================================================
    fun openHome(player: Player) {
        if (!DialogConfig.phone.enabled) return
        val holder = PhoneMenuHolder(PhoneScreen.HOME)
        val time24 = DayPeriod.formatClock24(player.world.time)
        val period = DayPeriod.current(player.world.time)
        val dayNum = DayPeriod.dayNumber(player.world.fullTime)

        val inv = Bukkit.createInventory(
            holder,
            54,
            PhoneUiHelper.buildTitle(PhoneUiHelper.UI_HOME, "D$dayNum $time24", ACCENT)
        )
        holder.inv = inv

        val unread = PhoneNotificationManager.unreadCount(player.uniqueId)
        val listedCount = ProductCatalogManager.getListedProducts(player.uniqueId).size
        val hiredCount = DealerManager.hiredCount(player.uniqueId)
        val clock12 = DayPeriod.formatClock12(player.world.time)

        // Row 0 Center (0, 4): Live Time & Period Widget
        inv.setItem(
            PhoneUiHelper.slot(0, 4),
            appIcon(
                cmd = 3206,
                title = "Day $dayNum — $clock12",
                sub = "${period.displayName} (${period.timeRange})",
                subCol = period.color,
                description = "Live North City clock. Each day has 4 periods: Morning, Afternoon, Evening, and Late Night.",
                footer = "24h Clock: $time24"
            )
        )

        // Row 1: Map (1,3) & Dealers (1,5)
        inv.setItem(
            PhoneUiHelper.slot(1, 3),
            appIcon(
                cmd = 3201,
                title = "Map",
                sub = "North City Aerial GPS",
                subCol = BLUE,
                description = "Lift above North City in live top-down satellite view, pan with WASD, pick any point, and follow GPS particles."
            )
        )
        inv.setItem(
            PhoneUiHelper.slot(1, 5),
            appIcon(
                cmd = 3202,
                title = "Dealers",
                sub = "$hiredCount Hired Dealer(s)",
                subCol = PURPLE,
                description = "Check 5-slot stock & assign up to 10 unlocked customers per dealer remotely. Meet dealers in person to collect cash."
            )
        )

        // Row 2: Bank (2,2) | Messages (2,4) | Rank (2,6)
        val bankBal = BankManager.getBankBalance(player.uniqueId)
        val bankStr = MoneyHook.formatCurrency(bankBal, DialogConfig.moneyHud.currencySymbol, false)
        inv.setItem(
            PhoneUiHelper.slot(2, 2),
            appIcon(
                cmd = 3207,
                title = "Bank & Laundering",
                sub = "Bank: $bankStr",
                subCol = BLUE,
                description = "View your clean Bank balance, remaining weekly ATM deposit cap, and manage laundering front businesses."
            )
        )
        inv.setItem(
            PhoneUiHelper.slot(2, 4),
            appIcon(
                cmd = 3203,
                title = if (unread > 0) "Messages ($unread New)" else "Messages",
                sub = if (unread > 0) "$unread Unread Notifications" else "All Caught Up",
                subCol = if (unread > 0) GREEN else NamedTextColor.GRAY,
                description = "Receive customer orders with preset quantities, negotiate prices within their budget, schedule meetups, or decline orders."
            )
        )
        val curRank = RankManager.getRank(player.uniqueId)
        val curXp = RankManager.getXp(player.uniqueId)
        val pct = RankManager.getProgressPercent(player.uniqueId)
        val nextRank = curRank.next()
        val nextLine = if (nextRank != null) "Next: ${nextRank.displayName} (${RankManager.getXpToNext(player.uniqueId)} XP left)" else "MAX RANK!"
        inv.setItem(
            PhoneUiHelper.slot(2, 6),
            appIcon(
                cmd = 3208,
                title = "Rank: ${curRank.displayName}",
                sub = "$curXp XP ($pct%) • $nextLine",
                subCol = curRank.color,
                description = "Click to inspect all items, dealers & businesses unlocked at ${curRank.displayName}!"
            )
        )

        // Row 3: Products (3,3) & Suppliers (3,5)
        inv.setItem(
            PhoneUiHelper.slot(3, 3),
            appIcon(
                cmd = 3204,
                title = "Products",
                sub = "$listedCount Listed for Sale",
                subCol = TextColor.color(0x7CD676),
                description = "List products for sale so unlocked customers send orders, and browse custom mix recipes."
            )
        )
        inv.setItem(
            PhoneUiHelper.slot(3, 5),
            appIcon(
                cmd = 3205,
                title = "Suppliers",
                sub = "Dead Drops & Credit",
                subCol = ACCENT,
                description = "Order seeds & precursors on credit to dead-drop stashes, pay debt in supplier payment stashes, and unlock meetups above 90% trust."
            )
        )

        // Row 5 Dock: Close Phone (5, 4)
        inv.setItem(PhoneUiHelper.slot(5, 4), PhoneUiHelper.closeButton("Put Away Phone"))

        PhoneInventoryHider.hideForPhone(player)
        player.openInventory(inv)
        playClick(player, 1.25f)
    }

    // ==========================================================
    // 2. Vertical Messages & Notifications App (54-slot Custom UI)
    // ==========================================================
    fun openMessages(player: Player) {
        val holder = PhoneMenuHolder(PhoneScreen.MESSAGES)
        val clock = DayPeriod.formatClock24(player.world.time)
        val inv = Bukkit.createInventory(
            holder,
            54,
            PhoneUiHelper.buildTitle(PhoneUiHelper.UI_MESSAGES, "Messages $clock", GREEN)
        )
        holder.inv = inv

        val notifs = PhoneNotificationManager.getAll(player.uniqueId)
        for ((idx, n) in notifs.take(PhoneUiHelper.GRID_20_SLOTS.size).withIndex()) {
            val slot = PhoneUiHelper.GRID_20_SLOTS[idx]
            val mat = when (n.kind) {
                NotificationKind.CUSTOMER_ORDER -> Material.EMERALD
                NotificationKind.DEALER_OUT_OF_STOCK -> Material.REDSTONE
                NotificationKind.STASH_DROP -> Material.BARREL
                NotificationKind.SUPPLIER_MEETUP -> Material.ENDER_PEARL
                NotificationKind.INFO -> Material.PAPER
            }
            val badge = if (!n.read) "[NEW] ${n.kind.label}" else n.kind.label
            val footer = when (n.kind) {
                NotificationKind.CUSTOMER_ORDER -> "L-Click: Negotiate & Schedule | R-Click: Decline Order"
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
            inv.setItem(slot, item)
            holder.slotActionMap[slot] = n.id
        }

        inv.setItem(PhoneUiHelper.slot(5, 2), PhoneUiHelper.backButton("Phone Home"))
        inv.setItem(
            PhoneUiHelper.slot(5, 4),
            PhoneUiHelper.acceptButton("Mark All Read", "Inbox Action", "Clears the unread badge on all notifications.")
        )
        inv.setItem(PhoneUiHelper.slot(5, 6), PhoneUiHelper.closeButton("Close"))

        PhoneInventoryHider.hideForPhone(player)
        player.openInventory(inv)
    }

    // ==========================================================
    // 3. Vertical Negotiate Price & Schedule Order Screen (with Budget Guard + Decline Order!)
    // ==========================================================
    fun openScheduleOrder(player: Player, orderId: String) {
        val ord = CustomerOrderManager.getOrder(orderId)
        if (ord == null || ord.state != OrderState.PENDING_SCHEDULE) {
            player.sendMessage(Component.text("[Phone] This customer order is already scheduled, declined, or expired.", ACCENT))
            openMessages(player)
            return
        }

        val holder = PhoneMenuHolder(PhoneScreen.SCHEDULE_ORDER, contextId = orderId)
        val inv = Bukkit.createInventory(
            holder,
            54,
            PhoneUiHelper.buildTitle(PhoneUiHelper.UI_SCHEDULE, ord.customerName, GREEN)
        )
        holder.inv = inv

        val sym = DialogConfig.moneyHud.currencySymbol
        val baseStr = MoneyHook.formatCurrency(ord.offerCash, sym, false)
        val askStr = MoneyHook.formatCurrency(ord.askingPrice, sym, false)
        val chance = CustomerOrderManager.computeOrderAcceptanceChance(ord)
        val overBudget = ord.askingPrice > ord.maxBudget
        val chanceCol = when {
            overBudget -> RED
            chance >= 75 -> GREEN
            chance >= 45 -> ACCENT
            else -> RED
        }
        val unitLbl = if (ord.isJar) "Jar(s)" else "Baggie(s)"

        val targetTick = CustomerOrderManager.getOrInitTargetTick(player.world.time, ord)
        val targetClock = DayPeriod.formatClock12(targetTick)
        val targetPeriod = DayPeriod.current(targetTick)
        val walkPreview = CustomerOrderManager.previewWalkInfo(player, ord)

        // Row 0 Center (0, 4): Customer Order Card (Preset Quantity + Living Status + Exact Hour & Walk ETA!)
        val summary = ItemStack(Material.EMERALD, 1).apply {
            editMeta { m ->
                val riskNote = if (overBudget) "⚠ WAY TOO HIGH (Will Refuse!)" else "Accept Odds: $chance%"
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "${ord.customerName} (${ord.customerStatus.displayName})",
                    subtitleText = "Wants: ${ord.quantity}x ${ord.productName} $unitLbl",
                    subtitleColor = ord.customerStatus.color,
                    description = "Offer: $baseStr | Your Ask: $askStr ($riskNote). NPC will walk on foot from their workplace/region to arrive on time!",
                    footer = walkPreview
                )
            }
        }
        inv.setItem(PhoneUiHelper.slot(0, 4), summary)

        // Row 1 & Row 2: Price Haggle Controls (-100 / -50 / -10 | Live Price | +10 / +50 / +100) + Exact Hour (-1h / +1h)
        inv.setItem(PhoneUiHelper.slot(1, 2), PhoneUiHelper.minusButton("-${sym}100", "Decrease asking price by ${sym}100."))
        inv.setItem(PhoneUiHelper.slot(1, 3), PhoneUiHelper.minusButton("-${sym}50", "Decrease asking price by ${sym}50."))
        inv.setItem(PhoneUiHelper.slot(2, 3), PhoneUiHelper.minusButton("-${sym}10", "Decrease asking price by ${sym}10."))

        inv.setItem(
            PhoneUiHelper.slot(2, 2),
            PhoneUiHelper.uiButton(
                PhoneUiHelper.CMD_MINUS,
                "-1 Hour ($targetClock)",
                "Meetup Time (${targetPeriod.displayName})",
                targetPeriod.color,
                "Move exact meetup time 1 hour earlier (cannot pick a past hour today)."
            )
        )

        val priceDisplay = Schedule1Catalog.createItem("cash_bundle", 1) ?: ItemStack(Material.GOLD_INGOT, 1)
        priceDisplay.editMeta { m ->
            FarmingItems.applySchedule1Tooltip(
                meta = m,
                title = "Ask: $askStr | @$targetClock",
                subtitleText = if (overBudget) "OVER BUDGET! (0%)" else "Accept Chance: $chance%",
                subtitleColor = chanceCol,
                description = "Customer offered $baseStr for ${ord.quantity}x ${ord.productName}. Use -1h / +1h to pick exact hour, then click the matching period below!"
            )
        }
        inv.setItem(PhoneUiHelper.slot(1, 4), priceDisplay)

        inv.setItem(PhoneUiHelper.slot(2, 5), PhoneUiHelper.plusButton("+${sym}10", "Increase asking price by ${sym}10."))
        inv.setItem(PhoneUiHelper.slot(1, 5), PhoneUiHelper.plusButton("+${sym}50", "Increase asking price by ${sym}50."))
        inv.setItem(PhoneUiHelper.slot(1, 6), PhoneUiHelper.plusButton("+${sym}100", "Increase asking price by ${sym}100."))

        inv.setItem(
            PhoneUiHelper.slot(2, 6),
            PhoneUiHelper.uiButton(
                PhoneUiHelper.CMD_PLUS,
                "+1 Hour ($targetClock)",
                "Meetup Time (${targetPeriod.displayName})",
                targetPeriod.color,
                "Move exact meetup time 1 hour later (NPC calculates travel distance & walks from work on time)."
            )
        )

        holder.slotActionMap[PhoneUiHelper.slot(1, 2)] = "adj:-100"
        holder.slotActionMap[PhoneUiHelper.slot(1, 3)] = "adj:-50"
        holder.slotActionMap[PhoneUiHelper.slot(2, 3)] = "adj:-10"
        holder.slotActionMap[PhoneUiHelper.slot(2, 2)] = "hour:-1"
        holder.slotActionMap[PhoneUiHelper.slot(2, 5)] = "adj:10"
        holder.slotActionMap[PhoneUiHelper.slot(1, 5)] = "adj:50"
        holder.slotActionMap[PhoneUiHelper.slot(1, 6)] = "adj:100"
        holder.slotActionMap[PhoneUiHelper.slot(2, 6)] = "hour:1"

        // Row 3: 4 Day Period Confirm Buttons (3,2 / 3,3 / 3,5 / 3,6)
        val periodSlots = listOf(
            PhoneUiHelper.slot(3, 2),
            PhoneUiHelper.slot(3, 3),
            PhoneUiHelper.slot(3, 5),
            PhoneUiHelper.slot(3, 6)
        )
        val worldTime = player.world.time
        for ((i, p) in DayPeriod.entries.withIndex()) {
            val s = periodSlots[i]
            val available = DayPeriod.canScheduleToday(worldTime, p)
            val btn = if (available) {
                ItemStack(p.iconMaterial, 1).apply {
                    editMeta { m ->
                        FarmingItems.applySchedule1Tooltip(
                            meta = m,
                            title = "${p.displayName} ($askStr)",
                            subtitleText = "Available (${p.timeRange})",
                            subtitleColor = p.color,
                            description = "Click to pitch $askStr and schedule meetup with ${ord.customerName} during ${p.displayName}."
                        )
                    }
                }
            } else {
                PhoneUiHelper.uiButton(
                    PhoneUiHelper.CMD_CLOSE,
                    p.displayName,
                    "Period Ended (${p.timeRange})",
                    RED,
                    "This period has already ended today and cannot be scheduled."
                )
            }
            inv.setItem(s, btn)
            holder.slotActionMap[s] = "period:${p.id}"
        }

        // Row 5 Dock: Back (5,2) | DECLINE ORDER (5,4) | Close (5,6)
        inv.setItem(PhoneUiHelper.slot(5, 2), PhoneUiHelper.backButton("Messages"))
        inv.setItem(
            PhoneUiHelper.slot(5, 4),
            PhoneUiHelper.declineButton(
                "Decline Order",
                "Politely turn down ${ord.customerName}'s order for ${ord.quantity}x ${ord.productName} and clear it from your inbox."
            )
        )
        inv.setItem(PhoneUiHelper.slot(5, 6), PhoneUiHelper.closeButton("Close"))

        holder.slotActionMap[PhoneUiHelper.slot(5, 4)] = "decline"

        PhoneInventoryHider.hideForPhone(player)
        player.openInventory(inv)
    }

    // ==========================================================
    // 4. Vertical Products App (54-slot Custom UI)
    // ==========================================================
    fun openProducts(player: Player) {
        val holder = PhoneMenuHolder(PhoneScreen.PRODUCTS)
        val inv = Bukkit.createInventory(
            holder,
            54,
            PhoneUiHelper.buildTitle(PhoneUiHelper.UI_PRODUCTS, "Products", TextColor.color(0x7CD676))
        )
        holder.inv = inv

        val products = ProductCatalogManager.getProducts(player.uniqueId)
        for ((idx, prod) in products.take(PhoneUiHelper.GRID_20_SLOTS.size).withIndex()) {
            val slot = PhoneUiHelper.GRID_20_SLOTS[idx]
            val icon = FarmingItems.createBud(prod.baseStrain, ProductRarity.STANDARD, 1, prod.isCustomMix)
            val estVal = kotlin.math.round(prod.baseStrain.baseStreetValue * 1.35 * prod.valueMultiplier).toInt()
            val statusTxt = if (prod.listed) "● LISTED FOR SALE" else "○ UNLISTED"
            val statusCol = if (prod.listed) GREEN else NamedTextColor.GRAY
            icon.editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = prod.displayName,
                    subtitleText = statusTxt,
                    subtitleColor = statusCol,
                    description = prod.recipeText(),
                    footer = "Est. Baggie: ~$${estVal} | Click to Toggle"
                )
            }
            inv.setItem(slot, icon)
            holder.slotActionMap[slot] = prod.productId
        }

        val tip = ItemStack(Material.BREWING_STAND, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "Discover Custom Mixes",
                    subtitleText = "Mixing Station Recipes",
                    subtitleColor = PURPLE,
                    description = "Mix any bud with a Gas-Mart ingredient in a Mixing Station to permanently unlock its recipe here!"
                )
            }
        }
        inv.setItem(PhoneUiHelper.slot(4, 4), tip)
        inv.setItem(PhoneUiHelper.slot(5, 2), PhoneUiHelper.backButton("Phone Home"))
        inv.setItem(PhoneUiHelper.slot(5, 6), PhoneUiHelper.closeButton("Close"))
        PhoneInventoryHider.hideForPhone(player)
        player.openInventory(inv)
    }

    // ==========================================================
    // 5. Vertical Dealers App & Customer Assignment (54-slot Custom UI)
    // ==========================================================
    fun openDealersApp(player: Player) {
        val holder = PhoneMenuHolder(PhoneScreen.DEALERS_LIST)
        val inv = Bukkit.createInventory(
            holder,
            54,
            PhoneUiHelper.buildTitle(PhoneUiHelper.UI_DEALERS, "Dealers (5-Slot)", PURPLE)
        )
        holder.inv = inv

        val sym = DialogConfig.moneyHud.currencySymbol
        val slots = listOf(
            PhoneUiHelper.slot(1, 3),
            PhoneUiHelper.slot(1, 5),
            PhoneUiHelper.slot(2, 3),
            PhoneUiHelper.slot(2, 5)
        )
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

        inv.setItem(PhoneUiHelper.slot(5, 2), PhoneUiHelper.backButton("Phone Home"))
        inv.setItem(PhoneUiHelper.slot(5, 6), PhoneUiHelper.closeButton("Close"))
        PhoneInventoryHider.hideForPhone(player)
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
            54,
            PhoneUiHelper.buildTitle(PhoneUiHelper.UI_DEALERS, "${def.name} (${st.assignedCustomers.size}/10)", def.accentColor)
        )
        holder.inv = inv

        val allCust = CustomerOrderManager.allCustomers()
        for ((idx, cust) in allCust.take(PhoneUiHelper.GRID_20_SLOTS.size).withIndex()) {
            val slot = PhoneUiHelper.GRID_20_SLOTS[idx]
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
                        description = "District: ${cust.district} | Tier: ${cust.status.displayName} (Max Budget: $${cust.maxBudget.toInt()}). Likes: ${cust.favoriteStrain.displayName} (${cust.preferredEffects.joinToString(", ")}).",
                        footer = when {
                            !unlocked -> "Offer a Free Sample in person to unlock!"
                            assignedHere -> "Click to Unassign"
                            else -> "Click to Assign to ${def.name}"
                        }
                    )
                }
            }
            inv.setItem(slot, icon)
            holder.slotActionMap[slot] = cust.id
        }

        inv.setItem(PhoneUiHelper.slot(5, 2), PhoneUiHelper.backButton("Dealers"))
        inv.setItem(PhoneUiHelper.slot(5, 6), PhoneUiHelper.closeButton("Close"))
        PhoneInventoryHider.hideForPhone(player)
        player.openInventory(inv)
    }

    // ==========================================================
    // 6. Vertical Suppliers App (54-slot Custom UI)
    // ==========================================================
    fun openSuppliersList(player: Player) {
        val holder = PhoneMenuHolder(PhoneScreen.SUPPLIERS_LIST)
        val inv = Bukkit.createInventory(
            holder,
            54,
            PhoneUiHelper.buildTitle(PhoneUiHelper.UI_SUPPLIERS, "Suppliers", ACCENT)
        )
        holder.inv = inv

        val slots = listOf(PhoneUiHelper.slot(1, 2), PhoneUiHelper.slot(1, 4), PhoneUiHelper.slot(1, 6))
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
            val debt = SupplierPaymentStashManager.getDebt(player.uniqueId, sup.id)
            val lim = SupplierPaymentStashManager.getCreditLimit(player.uniqueId, sup.id)
            val sym = DialogConfig.moneyHud.currencySymbol
            val item = ItemStack(mat, 1).apply {
                editMeta { m ->
                    FarmingItems.applySchedule1Tooltip(
                        meta = m,
                        title = sup.name,
                        subtitleText = "Trust: $trust% | Debt: ${MoneyHook.formatCurrency(debt, sym, false)} / ${MoneyHook.formatCurrency(lim, sym, false)}",
                        subtitleColor = if (SupplierPaymentStashManager.getRemainingCredit(player.uniqueId, sup.id) < 30.0) RED else if (unlocked) GREEN else sup.accentColor,
                        description = "${sup.subtitle}. Dead drops charge your Credit Line — pay off debt at ${sup.name}'s private Payment Stash!",
                        footer = "City Stashes: $stashesAvail | Pending Drops: ${SupplierManager.pendingDropCountFor(player.uniqueId)}"
                    )
                }
            }
            inv.setItem(slot, item)
            holder.slotActionMap[slot] = sup.id
        }

        inv.setItem(PhoneUiHelper.slot(5, 2), PhoneUiHelper.backButton("Phone Home"))
        inv.setItem(PhoneUiHelper.slot(5, 6), PhoneUiHelper.closeButton("Close"))
        PhoneInventoryHider.hideForPhone(player)
        player.openInventory(inv)
    }

    fun openSupplierOrderMenu(player: Player, supplierId: String) {
        val sup = SupplierManager.getSupplier(supplierId) ?: return
        val holder = PhoneMenuHolder(PhoneScreen.SUPPLIER_ORDER, contextId = sup.id)
        val trust = SupplierManager.getTrust(player.uniqueId, sup.id)
        val inv = Bukkit.createInventory(
            holder,
            54,
            PhoneUiHelper.buildTitle(PhoneUiHelper.UI_SUPPLIERS, "${sup.name} $trust%", sup.accentColor)
        )
        holder.inv = inv

        val sym = DialogConfig.moneyHud.currencySymbol
        val itemSlots = (2..6).map { PhoneUiHelper.slot(1, it) }
        for ((i, offer) in sup.items.take(5).withIndex()) {
            val slot = itemSlots[i]
            val icon = Schedule1Catalog.createItem(offer.catalogId, 1) ?: continue
            val priceStr = MoneyHook.formatCurrency(offer.price, sym, false)
            val reqRank = RankManager.requiredRankForItem(offer.catalogId)
            val unlockedItem = RankManager.canPlayerUseItem(player, offer.catalogId)
            icon.editMeta { m ->
                val lore = m.lore()?.toMutableList() ?: mutableListOf()
                lore.add(Component.empty())
                if (!unlockedItem) {
                    lore.add(Component.text("🔒 LOCKED — Requires ${reqRank.displayName}", RED, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
                    lore.add(Component.text("Dead-Drop Price: $priceStr / unit", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false))
                } else {
                    lore.add(Component.text("Dead-Drop Price: $priceStr / unit", GREEN, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
                    lore.add(Component.text("L-Click: 1x | R-Click: 5x | Shift: 10x", ACCENT).decoration(TextDecoration.ITALIC, false))
                }
                m.lore(lore)
            }
            inv.setItem(slot, icon)
            holder.slotActionMap[slot] = offer.catalogId
        }

        // Row 3: Credit Card (3,3) & Face-to-Face Meetup (3,5)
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
        inv.setItem(PhoneUiHelper.slot(3, 3), debtCard)

        val unlocked = trust > 90
        val meetBtn = ItemStack(if (unlocked) Material.ENDER_PEARL else Material.GRAY_DYE, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "Meet Face-to-Face",
                    subtitleText = if (unlocked) "UNLOCKED (Trust: $trust%)" else "LOCKED (Need >90% — Now: $trust%)",
                    subtitleColor = if (unlocked) GREEN else RED,
                    description = if (unlocked) {
                        "Request a timed face-to-face meeting with ${sup.name} at a random city meetup spot (-10% loyal discount!)."
                    } else {
                        "Keep ordering via dead drops until your trust with ${sup.name} exceeds 90%."
                    }
                )
            }
        }
        inv.setItem(PhoneUiHelper.slot(3, 5), meetBtn)

        inv.setItem(PhoneUiHelper.slot(5, 2), PhoneUiHelper.backButton("Suppliers"))
        inv.setItem(PhoneUiHelper.slot(5, 6), PhoneUiHelper.closeButton("Close"))
        PhoneInventoryHider.hideForPhone(player)
        player.openInventory(inv)
    }

    fun openSupplierDirectMeetupMenu(player: Player, supplierId: String) {
        val sup = SupplierManager.getSupplier(supplierId) ?: return
        val holder = PhoneMenuHolder(PhoneScreen.SUPPLIER_DIRECT_MEETUP, contextId = sup.id)
        val inv = Bukkit.createInventory(
            holder,
            54,
            PhoneUiHelper.buildTitle(PhoneUiHelper.UI_SUPPLIERS, "${sup.name} -10%", sup.accentColor)
        )
        holder.inv = inv

        val sym = DialogConfig.moneyHud.currencySymbol
        val itemSlots = (2..6).map { PhoneUiHelper.slot(1, it) }
        for ((i, offer) in sup.items.take(5).withIndex()) {
            val slot = itemSlots[i]
            val icon = Schedule1Catalog.createItem(offer.catalogId, 1) ?: continue
            val directPrice = kotlin.math.round(offer.price * 0.90).coerceAtLeast(1.0)
            val priceStr = MoneyHook.formatCurrency(directPrice, sym, false)
            val reqRank = RankManager.requiredRankForItem(offer.catalogId)
            val unlockedItem = RankManager.canPlayerUseItem(player, offer.catalogId)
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

        inv.setItem(PhoneUiHelper.slot(5, 4), PhoneUiHelper.closeButton("Close"))
        PhoneInventoryHider.hideForPhone(player)
        player.openInventory(inv)
    }

    // ==========================================================
    // 7. Click Handlers & Locked Slot-9 Smartphone Protection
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
                PhoneUiHelper.slot(1, 3) -> AerialMapManager.enterAerialMap(player)
                PhoneUiHelper.slot(1, 5) -> openDealersApp(player)
                PhoneUiHelper.slot(2, 2) -> BankManager.openBankAppGui(player)
                PhoneUiHelper.slot(2, 4) -> openMessages(player)
                PhoneUiHelper.slot(2, 6) -> RankUnlockMenuManager.openUnlocksGui(player, listOf(RankManager.getRank(player.uniqueId)), isLiveRankUp = false)
                PhoneUiHelper.slot(3, 3) -> openProducts(player)
                PhoneUiHelper.slot(3, 5) -> openSuppliersList(player)
                PhoneUiHelper.slot(5, 4) -> player.closeInventory()
            }
            PhoneScreen.MESSAGES -> when (slot) {
                PhoneUiHelper.slot(5, 2) -> openHome(player)
                PhoneUiHelper.slot(5, 4) -> {
                    PhoneNotificationManager.markAllRead(player.uniqueId)
                    playClick(player, 1.35f)
                    openMessages(player)
                }
                PhoneUiHelper.slot(5, 6) -> player.closeInventory()
                else -> {
                    val notifId = holder.slotActionMap[slot] ?: return
                    val notif = PhoneNotificationManager.getAll(player.uniqueId).firstOrNull { it.id == notifId } ?: return
                    if (event.click == ClickType.RIGHT) {
                        if (notif.kind == NotificationKind.CUSTOMER_ORDER && notif.refId != null) {
                            CustomerOrderManager.declineOrder(player, notif.refId)
                        } else {
                            PhoneNotificationManager.removeNotification(player.uniqueId, notifId)
                        }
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
            PhoneScreen.SCHEDULE_ORDER -> when (slot) {
                PhoneUiHelper.slot(5, 2) -> openMessages(player)
                PhoneUiHelper.slot(5, 6) -> player.closeInventory()
                else -> {
                    val action = holder.slotActionMap[slot] ?: return
                    val orderId = holder.contextId ?: return
                    if (action == "decline") {
                        CustomerOrderManager.declineOrder(player, orderId)
                        openMessages(player)
                        return
                    }
                    if (action.startsWith("adj:")) {
                        val delta = action.removePrefix("adj:").toDoubleOrNull() ?: return
                        if (CustomerOrderManager.adjustOrderAskingPrice(orderId, delta)) {
                            playClick(player, if (delta > 0) 1.25f else 0.95f)
                            openScheduleOrder(player, orderId)
                        }
                        return
                    }
                    if (action.startsWith("hour:")) {
                        val dh = action.removePrefix("hour:").toIntOrNull() ?: return
                        if (CustomerOrderManager.adjustOrderTargetHour(player, orderId, dh)) {
                            playClick(player, if (dh > 0) 1.3f else 0.9f)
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
            }
            PhoneScreen.PRODUCTS -> when (slot) {
                PhoneUiHelper.slot(5, 2) -> openHome(player)
                PhoneUiHelper.slot(5, 6) -> player.closeInventory()
                else -> {
                    val pid = holder.slotActionMap[slot] ?: return
                    val nowListed = ProductCatalogManager.toggleListed(player.uniqueId, pid) ?: return
                    playClick(player, if (nowListed) 1.45f else 0.95f)
                    openProducts(player)
                }
            }
            PhoneScreen.DEALERS_LIST -> when (slot) {
                PhoneUiHelper.slot(5, 2) -> openHome(player)
                PhoneUiHelper.slot(5, 6) -> player.closeInventory()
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
                PhoneUiHelper.slot(5, 2) -> openDealersApp(player)
                PhoneUiHelper.slot(5, 6) -> player.closeInventory()
                else -> {
                    val custId = holder.slotActionMap[slot] ?: return
                    val did = holder.contextId ?: return
                    DealerManager.toggleCustomerAssignment(player, did, custId)
                    playClick(player, 1.25f)
                    openDealerCustomerAssignment(player, did)
                }
            }
            PhoneScreen.SUPPLIERS_LIST -> when (slot) {
                PhoneUiHelper.slot(5, 2) -> openHome(player)
                PhoneUiHelper.slot(5, 6) -> player.closeInventory()
                else -> {
                    val sid = holder.slotActionMap[slot] ?: return
                    openSupplierOrderMenu(player, sid)
                }
            }
            PhoneScreen.SUPPLIER_ORDER -> when (slot) {
                PhoneUiHelper.slot(5, 2) -> openSuppliersList(player)
                PhoneUiHelper.slot(5, 6) -> player.closeInventory()
                PhoneUiHelper.slot(3, 5) -> {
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
            PhoneScreen.SUPPLIER_DIRECT_MEETUP -> when (slot) {
                PhoneUiHelper.slot(5, 4) -> player.closeInventory()
                else -> {
                    val cid = holder.slotActionMap[slot] ?: return
                    val sid = holder.contextId ?: return
                    val sup = SupplierManager.getSupplier(sid) ?: return
                    val offer = sup.items.firstOrNull { it.catalogId == cid } ?: return
                    val reqRank = RankManager.requiredRankForItem(cid)
                    if (!RankManager.canPlayerUseItem(player, cid)) {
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
                        if (!MoneyEffectManager.withdrawCashWithEffect(player, totalCost)) return
                        DialogManager.refreshPlayerNow(player)
                    }
                    Schedule1Catalog.createItem(cid, qty)?.let { stack ->
                        PhoneInventoryHider.giveItemSafely(player, stack)
                    }
                    playClick(player, 1.45f)
                    val itemName = Schedule1Catalog.get(cid)?.displayName ?: cid
                    val costStr = MoneyHook.formatCurrency(totalCost, DialogConfig.moneyHud.currencySymbol, false)
                    player.sendMessage(Component.text("[${sup.name}] Handed over ${qty}x $itemName for $costStr!", GREEN))
                }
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
        val isCollect = (event.action == InventoryAction.COLLECT_TO_CURSOR && isPhoneItem(event.cursor))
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
        if (IntroManager.isInIntro(player.uniqueId) ||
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
        if (IntroManager.isInIntro(player.uniqueId) ||
            DialogManager.get(player.uniqueId) != null ||
            StealManager.isStealing(player.uniqueId)
        ) {
            player.sendMessage(Component.text("[Map] You cannot open the map right now.", NamedTextColor.RED))
            return true
        }
        val first = args.firstOrNull()?.lowercase()
        when (first) {
            null, "aerial" -> AerialMapManager.enterAerialMap(player)
            "item" -> MapAppManager.giveLiveGpsMapItem(player)
            "list", "gui" -> MapAppManager.openMapGui(player, 0)
            "clear", "stop", "off" -> AerialMapManager.clearRoute(player)
            else -> {
                // Support `/gps <x> <z>` OR `/gps <place_name>` (e.g. `/gps hardware`, `/gps benji`, `/gps hospital`)
                val xCoord = args.getOrNull(0)?.toDoubleOrNull()
                val zCoord = args.getOrNull(1)?.toDoubleOrNull()
                if (xCoord != null && zCoord != null) {
                    val yCoord = player.world.getHighestBlockYAt(xCoord.toInt(), zCoord.toInt()) + 1.0
                    AerialMapManager.startNavigationTo(player, org.bukkit.Location(player.world, xCoord, yCoord, zCoord))
                    return true
                }
                val query = args.joinToString(" ").trim()
                val match = MapAppManager.collectWorldMarkers(player.world.name).firstOrNull {
                    it.label.contains(query, ignoreCase = true) || it.id.contains(query, ignoreCase = true)
                }
                if (match != null) {
                    val w = Bukkit.getWorld(match.worldName) ?: player.world
                    AerialMapManager.startNavigationTo(player, org.bukkit.Location(w, match.x, match.y, match.z), match.label)
                } else {
                    player.sendMessage(Component.text("[GPS] Place '$query' not found. Use /map list to pick a destination, or /gps <x> <z>.", NamedTextColor.RED))
                }
            }
        }
        return true
    }
}
