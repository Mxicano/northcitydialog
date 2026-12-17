package com.northcity.dialog.phone

import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.economy.BankManager
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.farming.ProductRarity
import com.northcity.dialog.gameplay.IntroManager
import com.northcity.dialog.npc.NpcLifeManager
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
    CHAT_THREAD,
    SCHEDULE_ORDER,
    PRODUCTS,
    DEALERS_LIST,
    DEALER_CUSTOMERS,
    NETWORK,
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
    private val lastRenderedClock = ConcurrentHashMap<UUID, String>()
    private var liveClockTask: org.bukkit.scheduler.BukkitTask? = null

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.phoneItemKey = NamespacedKey(plugin, "nc_smartphone")
        Bukkit.getPluginManager().registerEvents(this, plugin)

        liveClockTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickLiveOpenPhones()
        }, 20L, 20L)
    }

    fun shutdown() {
        liveClockTask?.cancel()
        liveClockTask = null
        phoneClickMs.clear()
        lastRenderedClock.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    private fun resolveHeaderClockLabel(player: Player): String {
        val raw = com.northcity.dialog.compat.PlatformHooks.resolvePlaceholders(player, "%northcity_day_time%")
        return if (raw.contains("%northcity_")) PlayerTimeManager.formatDayAndTime(player.uniqueId) else raw
    }

    private fun resolveClock24Label(player: Player): String {
        val raw = com.northcity.dialog.compat.PlatformHooks.resolvePlaceholders(player, "%northcity_time%")
        return if (raw.contains("%northcity_")) PlayerTimeManager.formatClock24(player.uniqueId) else raw
    }

    private fun buildLiveClockWidget(player: Player): ItemStack {
        val uuid = player.uniqueId
        val dayNum = PlayerTimeManager.getDay(uuid)
        val tick = PlayerTimeManager.getTickOfDay(uuid)
        val period = DayPeriod.current(tick)
        val clock12 = DayPeriod.formatClock12(tick)
        val clock24 = resolveClock24Label(player)
        val frozen = PlayerTimeManager.isFrozenForApartment(uuid)
        val sleepReq = PlayerTimeManager.needsSleep(uuid)

        val subLine = when {
            frozen -> "⏸ PAUSED — Buy an Apartment!"
            sleepReq -> "⏰ 04:00 AM — Go Sleep in a Bed!"
            else -> "${period.displayName} (${period.timeRange})"
        }
        val subCol = when {
            frozen -> ACCENT
            sleepReq -> RED
            else -> period.color
        }
        val descLine = when {
            frozen -> "Your personal clock starts once you buy your first apartment from the Landlord NPC or property door."
            sleepReq -> "Day $dayNum has stopped at 04:00 AM. Sleep in your bed to wake up on Day ${dayNum + 1} at 07:00 AM!"
            else -> "Your live personal North City clock (independent from other players). Day pauses at 04:00 AM until you sleep."
        }
        return appIcon(
            cmd = 3206,
            title = "Day $dayNum — $clock12",
            sub = subLine,
            subCol = subCol,
            description = descLine,
            footer = "Live 24h Clock: $clock24"
        )
    }

    private fun tickLiveOpenPhones() {
        val nowMs = System.currentTimeMillis()
        for (player in Bukkit.getOnlinePlayers()) {
            val uuid = player.uniqueId
            val holder = player.openInventory.topInventory.holder as? PhoneMenuHolder
            if (holder == null) {
                lastRenderedClock.remove(uuid)
                continue
            }
            val currentLabel = resolveHeaderClockLabel(player)
            val prevLabel = lastRenderedClock[uuid]

            if (holder.screen == PhoneScreen.HOME) {
                holder.inv.setItem(PhoneUiHelper.slot(0, 4), buildLiveClockWidget(player))
            }

            if (prevLabel != null && prevLabel != currentLabel) {
                val lastClick = phoneClickMs[uuid] ?: 0L
                if (nowMs - lastClick >= 450L) {
                    when (holder.screen) {
                        PhoneScreen.HOME -> openHome(player, silent = true)
                        PhoneScreen.MESSAGES -> openMessages(player)
                        else -> lastRenderedClock[uuid] = currentLabel
                    }
                }
            }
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
                description = "Right-click to open your Vertical Smartphone Apps (Messages SMS, Map, Bank, Products, Dealers, Rank & Connections Network). Shift+Right-Click opens Aerial GPS.",
                footer = "Shortcuts: /phone | /map"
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
    // 1. Vertical Portrait Phone Home Screen (Suppliers Removed — Now Inside Messages SMS!)
    // ==========================================================
    fun openHome(player: Player, silent: Boolean = false) {
        if (!DialogConfig.phone.enabled) return
        val holder = PhoneMenuHolder(PhoneScreen.HOME)
        val headerClock = resolveHeaderClockLabel(player)
        lastRenderedClock[player.uniqueId] = headerClock

        val headerCol = when {
            PlayerTimeManager.needsSleep(player.uniqueId) -> RED
            PlayerTimeManager.isFrozenForApartment(player.uniqueId) -> BLUE
            else -> ACCENT
        }
        val inv = Bukkit.createInventory(
            holder,
            54,
            PhoneUiHelper.buildTitle(PhoneUiHelper.UI_HOME, headerClock, headerCol)
        )
        holder.inv = inv

        val unread = PhoneNotificationManager.unreadCount(player.uniqueId)
        val listedCount = ProductCatalogManager.getListedProducts(player.uniqueId).size
        val hiredCount = DealerManager.hiredCount(player.uniqueId)

        inv.setItem(PhoneUiHelper.slot(0, 4), buildLiveClockWidget(player))

        // Row 1: Messages SMS (1,2) | Map GPS (1,4) | Bank (1,6)
        inv.setItem(
            PhoneUiHelper.slot(1, 2),
            appIcon(
                cmd = 3203,
                title = if (unread > 0) "Messages ($unread New)" else "Messages",
                sub = if (unread > 0) "$unread Unread SMS" else "Customers, Dealers & Suppliers",
                subCol = if (unread > 0) GREEN else NamedTextColor.GRAY,
                description = "Private SMS threads with every NPC & Supplier (Albert, Shirley, Salvador). Negotiate orders, order dead-drop supplies, or track meetups!"
            )
        )
        inv.setItem(
            PhoneUiHelper.slot(1, 4),
            appIcon(
                cmd = 3201,
                title = "Map & Smart GPS",
                sub = "Road-Aware Satellite GPS",
                subCol = BLUE,
                description = "Enter top-down satellite view or pick any city location for live obstacle-avoiding road GPS guidance."
            )
        )
        val bankBal = BankManager.getBankBalance(player.uniqueId)
        val bankStr = MoneyHook.formatCurrency(bankBal, DialogConfig.moneyHud.currencySymbol, false)
        inv.setItem(
            PhoneUiHelper.slot(1, 6),
            appIcon(
                cmd = 3207,
                title = "Bank & Laundering",
                sub = "Bank: $bankStr",
                subCol = BLUE,
                description = "Check your Bank balance, remaining weekly ATM deposit cap, and manage laundering front businesses."
            )
        )

        // Row 2: Products (2,2) | Dealers (2,4) | Rank (2,6)
        inv.setItem(
            PhoneUiHelper.slot(2, 2),
            appIcon(
                cmd = 3204,
                title = "Products",
                sub = "$listedCount Listed for Sale",
                subCol = TextColor.color(0x7CD676),
                description = "List products for sale so unlocked customers text you orders, and view discovered mix recipes."
            )
        )
        inv.setItem(
            PhoneUiHelper.slot(2, 4),
            appIcon(
                cmd = 3202,
                title = "Dealers",
                sub = "$hiredCount Hired Dealer(s)",
                subCol = PURPLE,
                description = "Manage hired Dealers (5 slots, up to 10 customers). Unlock new Dealers by earning trust with NPCs who know them!"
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
                description = "Click to view items, equipment & businesses unlocked at ${curRank.displayName}."
            )
        )

        // Row 3 Center (3, 4): Contacts App (Next Sample Targets + Mind-Map + Dealer & Supplier Referrals!)
        val unlockedCount = CustomerOrderManager.unlockedCustomersOf(player.uniqueId).size
        val allCustList = CustomerOrderManager.allCustomers()
        val readyToSampleCount = allCustList.count {
            !CustomerOrderManager.isCustomerUnlocked(player.uniqueId, it.id) &&
                NpcNetworkManager.canOfferSample(player.uniqueId, it.id)
        }
        val subText = if (readyToSampleCount > 0) {
            "$readyToSampleCount Ready for Sample! ($unlockedCount/${allCustList.size})"
        } else {
            "$unlockedCount/${allCustList.size} Unlocked"
        }
        inv.setItem(
            PhoneUiHelper.slot(3, 4),
            appIcon(
                cmd = PhoneUiHelper.CMD_APP_NETWORK,
                title = "Contacts",
                sub = subText,
                subCol = if (readyToSampleCount > 0) ACCENT else PURPLE,
                description = "Check who is NEXT to give a Free Sample to, view your Trust levels, and track Dealer & Supplier referrals!"
            )
        )

        // Row 5 Dock: Close Phone (5, 4)
        inv.setItem(PhoneUiHelper.slot(5, 4), PhoneUiHelper.closeButton("Put Away Phone"))

        PhoneInventoryHider.hideForPhone(player)
        player.openInventory(inv)
        if (!silent) playClick(player, 1.25f)
    }

    // ==========================================================
    // 2. Unified SMS Messages App (1 Deduplicated Head per NPC + Suppliers Included!)
    // ==========================================================
    fun openMessages(player: Player) {
        val holder = PhoneMenuHolder(PhoneScreen.MESSAGES)
        val clock = resolveClock24Label(player)
        lastRenderedClock[player.uniqueId] = resolveHeaderClockLabel(player)
        val inv = Bukkit.createInventory(
            holder,
            54,
            PhoneUiHelper.buildTitle(PhoneUiHelper.UI_MESSAGES, "SMS $clock", GREEN)
        )
        holder.inv = inv

        val threads = PhoneNotificationManager.getContactThreads(player.uniqueId)
        for ((idx, thread) in threads.take(PhoneUiHelper.GRID_20_SLOTS.size).withIndex()) {
            val slot = PhoneUiHelper.GRID_20_SLOTS[idx]
            val latest = thread.latestMessage
            val unreadTag = when {
                thread.unreadCount > 0 -> "[${thread.unreadCount} NEW]"
                thread.isPinnedSupplier -> "Supplier Contact"
                else -> "Read"
            }
            val subCol = when {
                thread.unreadCount > 0 -> GREEN
                thread.isPinnedSupplier -> ACCENT
                else -> NamedTextColor.GRAY
            }
            val preview = if (latest != null) {
                "${latest.title}: ${latest.body}"
            } else if (thread.contactId.startsWith("supplier:")) {
                val sid = thread.contactId.removePrefix("supplier:")
                val trust = SupplierManager.getTrust(player.uniqueId, sid)
                val debt = SupplierPaymentStashManager.getDebt(player.uniqueId, sid)
                val sym = DialogConfig.moneyHud.currencySymbol
                "Tap to message ${thread.displayName} — order dead-drop supplies on credit (Trust: $trust%, Debt: ${MoneyHook.formatCurrency(debt, sym, false)})."
            } else {
                "No messages yet."
            }

            val badgeTitle = if (thread.unreadCount > 0) "${thread.displayName} (${thread.unreadCount})" else thread.displayName
            val headItem = PhoneUiHelper.characterHead(
                rawIdOrContact = thread.contactId,
                title = badgeTitle,
                sub = "$unreadTag • ${thread.messages.size} msg(s)",
                subCol = subCol,
                desc = preview,
                footer = "Click to Open Private SMS Chat"
            )
            inv.setItem(slot, headItem)
            holder.slotActionMap[slot] = "chat:${thread.contactId}"
        }

        inv.setItem(PhoneUiHelper.slot(5, 2), PhoneUiHelper.backButton("Phone Home"))
        inv.setItem(
            PhoneUiHelper.slot(5, 4),
            PhoneUiHelper.acceptButton("Mark All Read", "SMS Inbox", "Clears all unread message badges across every contact.")
        )
        inv.setItem(PhoneUiHelper.slot(5, 6), PhoneUiHelper.closeButton("Close"))

        PhoneInventoryHider.hideForPhone(player)
        player.openInventory(inv)
    }

    // ==========================================================
    // 2B. Private SMS Chat Page (Per-NPC / Per-Supplier / Per-Dealer Conversation!)
    // ==========================================================
    fun openChatThread(player: Player, contactId: String) {
        val thread = PhoneNotificationManager.getThread(player.uniqueId, contactId)
        if (thread == null) {
            openMessages(player)
            return
        }
        PhoneNotificationManager.markThreadRead(player.uniqueId, contactId)

        val holder = PhoneMenuHolder(PhoneScreen.CHAT_THREAD, contextId = contactId)
        val inv = Bukkit.createInventory(
            holder,
            54,
            PhoneUiHelper.buildTitle(PhoneUiHelper.UI_CHAT, thread.displayName, GREEN)
        )
        holder.inv = inv

        val sym = DialogConfig.moneyHud.currencySymbol

        // Row 0 Center (0,4): Contact Profile Header with Character Head!
        val headerDesc = when {
            contactId.startsWith("supplier:") -> {
                val sid = contactId.removePrefix("supplier:")
                val sup = SupplierManager.getSupplier(sid)
                val trust = SupplierManager.getTrust(player.uniqueId, sid)
                val debt = SupplierPaymentStashManager.getDebt(player.uniqueId, sid)
                val lim = SupplierPaymentStashManager.getCreditLimit(player.uniqueId, sid)
                "${sup?.subtitle ?: "Supplier"} | Trust: $trust% | Credit Debt: ${MoneyHook.formatCurrency(debt, sym, false)} / ${MoneyHook.formatCurrency(lim, sym, false)}."
            }
            contactId.startsWith("customer:") -> {
                val cid = contactId.removePrefix("customer:")
                val cust = CustomerOrderManager.getCustomer(cid)
                val trust = NpcLifeManager.getTrust(player.uniqueId, cid)
                val dRefs = NpcNetworkManager.getDealerReferralsForNpc(cid)
                val sRefs = NpcNetworkManager.getSupplierReferralsForNpc(cid)
                val refParts = mutableListOf<String>()
                for (r in dRefs) {
                    val dName = DealerManager.getDealer(r.dealerId)?.name ?: r.dealerId
                    refParts.add("Dealer $dName ($trust/${r.requiredTrust})")
                }
                for (r in sRefs) {
                    val sName = SupplierManager.getSupplier(r.supplierId)?.name ?: r.supplierId
                    refParts.add("Supplier $sName ($trust/${r.requiredTrust})")
                }
                val refNote = if (refParts.isNotEmpty()) " | Referrals: ${refParts.joinToString(", ")}" else ""
                "${cust?.district ?: "Rustside"} (${cust?.status?.displayName ?: "LOW"}) | Trust: $trust$refNote."
            }
            contactId.startsWith("dealer:") -> {
                val did = contactId.removePrefix("dealer:")
                val st = DealerManager.getOrCreateState(did, player.uniqueId)
                if (st.hired) "Hired Dealer • Stock: ${st.stock.size}/5 | Customers: ${st.assignedCustomers.size}/10 | Cash: ${MoneyHook.formatCurrency(st.pendingCash, sym, false)}."
                else "Street Dealer • Earn trust with their connected contacts to unlock hiring."
            }
            else -> "North City Private SMS Conversation."
        }
        inv.setItem(
            PhoneUiHelper.slot(0, 4),
            PhoneUiHelper.characterHead(
                rawIdOrContact = contactId,
                title = thread.displayName,
                sub = "Private SMS • ${thread.messages.size} message(s)",
                subCol = GREEN,
                desc = headerDesc
            )
        )

        // Rows 1 & 2 (10 slots): Recent Private Chat Messages (Newest -> Older)
        val chatSlots = (1..2).flatMap { r -> (2..6).map { c -> PhoneUiHelper.slot(r, c) } }
        if (thread.messages.isEmpty()) {
            val emptyCard = ItemStack(Material.PAPER, 1).apply {
                editMeta { m ->
                    FarmingItems.applySchedule1Tooltip(
                        m,
                        "Start Conversation",
                        "No messages yet",
                        NamedTextColor.GRAY,
                        "Use the action buttons below to place a dead-drop order or message ${thread.displayName}."
                    )
                }
            }
            inv.setItem(PhoneUiHelper.slot(1, 4), emptyCard)
        } else {
            for ((idx, msg) in thread.messages.take(chatSlots.size).withIndex()) {
                val slot = chatSlots[idx]
                val mat = when {
                    msg.kind == NotificationKind.CUSTOMER_ORDER -> Material.EMERALD
                    msg.kind == NotificationKind.STASH_DROP -> Material.BARREL
                    msg.kind == NotificationKind.SUPPLIER_MEETUP -> Material.ENDER_PEARL
                    idx == 0 -> Material.LIME_DYE
                    else -> Material.PAPER
                }
                val ageMins = ((System.currentTimeMillis() - msg.createdAtMs) / 60_000L).coerceAtLeast(0L)
                val ageLbl = if (ageMins == 0L) "Just now" else "${ageMins}m ago"
                val card = ItemStack(mat, 1).apply {
                    editMeta { m ->
                        FarmingItems.applySchedule1Tooltip(
                            meta = m,
                            title = if (idx == 0) "★ ${msg.title}" else msg.title,
                            subtitleText = "${msg.kind.label} • $ageLbl",
                            subtitleColor = msg.kind.color,
                            description = msg.body
                        )
                    }
                }
                inv.setItem(slot, card)
            }
        }

        // Row 3 (3,2 | 3,4 | 3,6): Context-Aware Private SMS Actions!
        when {
            contactId.startsWith("supplier:") -> {
                val sid = contactId.removePrefix("supplier:")
                val trust = SupplierManager.getTrust(player.uniqueId, sid)
                val debt = SupplierPaymentStashManager.getDebt(player.uniqueId, sid)
                val rem = SupplierPaymentStashManager.getRemainingCredit(player.uniqueId, sid)

                inv.setItem(
                    PhoneUiHelper.slot(3, 2),
                    PhoneUiHelper.acceptButton(
                        "Order Dead-Drop Supplies",
                        "Open ${thread.displayName}'s Catalog",
                        "Order seeds or precursors on credit delivered straight to a hidden city Wall Stash."
                    )
                )
                holder.slotActionMap[PhoneUiHelper.slot(3, 2)] = "sup_order:$sid"

                val paySpot = SupplierPaymentStashManager.getPayStashesFor(sid).firstOrNull()
                val payHint = if (paySpot != null) "Click to GPS to '${paySpot.label}' (X:${paySpot.x}, Z:${paySpot.z}) to pay off debt!" else "No Payment Stash placed yet."
                val debtCard = Schedule1Catalog.createItem("cash_bundle", 1) ?: ItemStack(Material.GOLD_INGOT, 1)
                debtCard.editMeta { m ->
                    FarmingItems.applySchedule1Tooltip(
                        m,
                        "Credit & Debt",
                        "Debt: ${MoneyHook.formatCurrency(debt, sym, false)} | Left: ${MoneyHook.formatCurrency(rem, sym, false)}",
                        if (debt > 0.01) ACCENT else GREEN,
                        payHint
                    )
                }
                inv.setItem(PhoneUiHelper.slot(3, 4), debtCard)
                if (paySpot != null) {
                    holder.slotActionMap[PhoneUiHelper.slot(3, 4)] = "gps_paystash:$sid"
                }

                val meetUnlocked = trust > 90
                val meetBtn = ItemStack(if (meetUnlocked) Material.ENDER_PEARL else Material.GRAY_DYE, 1).apply {
                    editMeta { m ->
                        FarmingItems.applySchedule1Tooltip(
                            m,
                            "Meet Face-to-Face (-10%)",
                            if (meetUnlocked) "UNLOCKED (Trust: $trust%)" else "Need >90% Trust ($trust%)",
                            if (meetUnlocked) GREEN else RED,
                            if (meetUnlocked) "Text ${thread.displayName} to meet face-to-face at a random meetup spot with 10% off!" else "Keep ordering via dead drops until Trust exceeds 90%."
                        )
                    }
                }
                inv.setItem(PhoneUiHelper.slot(3, 6), meetBtn)
                holder.slotActionMap[PhoneUiHelper.slot(3, 6)] = "sup_meetup:$sid"
            }

            contactId.startsWith("customer:") -> {
                val cid = contactId.removePrefix("customer:")
                val activeOrders = CustomerOrderManager.getActiveOrders(player.uniqueId)
                    .filter { it.customerId.equals(cid, ignoreCase = true) }
                val pending = activeOrders.firstOrNull { it.state == OrderState.PENDING_SCHEDULE }
                val scheduled = activeOrders.firstOrNull { it.state == OrderState.SCHEDULED }

                if (pending != null) {
                    inv.setItem(
                        PhoneUiHelper.slot(3, 2),
                        PhoneUiHelper.acceptButton(
                            "Negotiate & Schedule",
                            "${pending.quantity}x ${pending.productName} (${MoneyHook.formatCurrency(pending.offerCash, sym, false)})",
                            "Haggle the price within ${thread.displayName}'s budget and choose an exact meetup hour!"
                        )
                    )
                    holder.slotActionMap[PhoneUiHelper.slot(3, 2)] = "open_sched:${pending.orderId}"

                    inv.setItem(
                        PhoneUiHelper.slot(3, 6),
                        PhoneUiHelper.declineButton(
                            "Decline Order",
                            "Turn down ${thread.displayName}'s order for ${pending.quantity}x ${pending.productName}."
                        )
                    )
                    holder.slotActionMap[PhoneUiHelper.slot(3, 6)] = "decline_ord:${pending.orderId}"
                } else if (scheduled != null) {
                    val timeStr = if (scheduled.targetMeetupTick >= 0L) DayPeriod.formatClock12(scheduled.targetMeetupTick) else (scheduled.scheduledPeriod?.displayName ?: "Today")
                    inv.setItem(
                        PhoneUiHelper.slot(3, 2),
                        ItemStack(Material.COMPASS, 1).apply {
                            editMeta { m ->
                                FarmingItems.applySchedule1Tooltip(
                                    m,
                                    "Smart GPS to Meetup",
                                    "${scheduled.meetupLabel} @ $timeStr",
                                    BLUE,
                                    "Deliver ${scheduled.quantity}x ${scheduled.productName} for ${MoneyHook.formatCurrency(scheduled.askingPrice, sym, false)}. Click to launch Road GPS!"
                                )
                            }
                        }
                    )
                    holder.slotActionMap[PhoneUiHelper.slot(3, 2)] = "gps_order:${scheduled.orderId}"
                } else {
                    val cust = CustomerOrderManager.getCustomer(cid)
                    val loc = cust?.let { CustomerOrderManager.getCustomerOriginLocation(it, player.world.name) }
                    if (loc != null) {
                        inv.setItem(
                            PhoneUiHelper.slot(3, 4),
                            ItemStack(Material.COMPASS, 1).apply {
                                editMeta { m ->
                                    FarmingItems.applySchedule1Tooltip(
                                        m,
                                        "Find ${thread.displayName} (GPS)",
                                        "Region: ${cust.district}",
                                        BLUE,
                                        "Start Smart Road GPS to ${thread.displayName}'s last known location."
                                    )
                                }
                            }
                        )
                        holder.slotActionMap[PhoneUiHelper.slot(3, 4)] = "gps_cust:$cid"
                    }
                }
            }

            contactId.startsWith("dealer:") -> {
                val did = contactId.removePrefix("dealer:")
                val st = DealerManager.getOrCreateState(did, player.uniqueId)
                if (st.hired) {
                    inv.setItem(
                        PhoneUiHelper.slot(3, 2),
                        PhoneUiHelper.acceptButton(
                            "Assign Customers (${st.assignedCustomers.size}/10)",
                            "Dealer Roster",
                            "Assign or unassign your unlocked customers to ${thread.displayName}."
                        )
                    )
                    holder.slotActionMap[PhoneUiHelper.slot(3, 2)] = "dealer_assign:$did"
                }
                val spawned = DealerManager.allSpawnedNpcs().firstOrNull { it.dealerId.equals(did, true) }
                if (spawned != null) {
                    inv.setItem(
                        PhoneUiHelper.slot(3, 4),
                        ItemStack(Material.COMPASS, 1).apply {
                            editMeta { m ->
                                FarmingItems.applySchedule1Tooltip(
                                    m,
                                    "Smart GPS to ${thread.displayName}",
                                    "Collect Cash / Restock",
                                    BLUE,
                                    "Starts Road GPS straight to ${thread.displayName}'s hangout spot."
                                )
                            }
                        }
                    )
                    holder.slotActionMap[PhoneUiHelper.slot(3, 4)] = "gps_dealer:$did"
                }
            }
        }

        // Row 5 Dock: Back to Messages (5,2) | Clear Thread (5,4) | Close (5,6)
        inv.setItem(PhoneUiHelper.slot(5, 2), PhoneUiHelper.backButton("Messages"))
        inv.setItem(
            PhoneUiHelper.slot(5, 4),
            PhoneUiHelper.declineButton("Clear History", "Clears older SMS messages from ${thread.displayName}'s chat.")
        )
        holder.slotActionMap[PhoneUiHelper.slot(5, 4)] = "clear_thread:$contactId"
        inv.setItem(PhoneUiHelper.slot(5, 6), PhoneUiHelper.closeButton("Close"))

        PhoneInventoryHider.hideForPhone(player)
        player.openInventory(inv)
    }

    // ==========================================================
    // 2C. Mind-Map Contacts Network Screen (Visualizing NPC Connections & Dealer Referrals!)
    // ==========================================================
    fun openNetworkMindMap(player: Player) {
        val holder = PhoneMenuHolder(PhoneScreen.NETWORK)
        val inv = Bukkit.createInventory(
            holder,
            54,
            PhoneUiHelper.buildTitle(PhoneUiHelper.UI_DEALERS, "Contacts", PURPLE)
        )
        holder.inv = inv

        val uuid = player.uniqueId
        val allCust = CustomerOrderManager.allCustomers()

        // Sort so `NEXT (Ready for Sample)` appears FIRST -> then `Unlocked` -> then `Locked`!
        val orderedCust = allCust.sortedWith(
            compareBy<CustomerProfile> { c ->
                when {
                    !CustomerOrderManager.isCustomerUnlocked(uuid, c.id) && NpcNetworkManager.canOfferSample(uuid, c.id) -> 0
                    CustomerOrderManager.isCustomerUnlocked(uuid, c.id) -> 1
                    else -> 2
                }
            }
        )

        // Slots 0..11 (Row 0, Row 1, Row 2 cols 2..3): All 12 Region 1 Customers!
        val custSlots = PhoneUiHelper.GRID_20_SLOTS.take(12)
        for ((idx, cust) in orderedCust.take(12).withIndex()) {
            val slot = custSlots[idx]
            val unlocked = CustomerOrderManager.isCustomerUnlocked(uuid, cust.id)
            val canSample = NpcNetworkManager.canOfferSample(uuid, cust.id)
            val trust = NpcLifeManager.getTrust(uuid, cust.id)
            val dealerRefs = NpcNetworkManager.getDealerReferralsForNpc(cust.id)
            val supRefs = NpcNetworkManager.getSupplierReferralsForNpc(cust.id)

            val statusLabel = when {
                !unlocked && canSample -> "★ NEXT — Offer Free Sample!"
                unlocked -> "✔ UNLOCKED (Trust: $trust)"
                else -> {
                    val reqNames = NpcNetworkManager.getMissingIntroducers(uuid, cust.id).joinToString(" or ") { it.name }
                    "🔒 LOCKED (Unlock $reqNames first)"
                }
            }
            val statusCol = when {
                !unlocked && canSample -> ACCENT
                unlocked -> GREEN
                else -> RED
            }

            val descParts = mutableListOf<String>()
            descParts.add("${cust.district} (${cust.status.displayName}, Max $${cust.maxBudget.toInt()})")
            descParts.add("Likes: ${cust.favoriteStrain.displayName} (${cust.preferredEffects.joinToString(", ")})")
            for (r in dealerRefs) {
                val dName = DealerManager.getDealer(r.dealerId)?.name ?: r.dealerId
                val dOk = NpcNetworkManager.isDealerUnlocked(uuid, r.dealerId)
                descParts.add(if (dOk) "Dealer Referral: $dName (✔)" else "Refers Dealer $dName at Trust ${r.requiredTrust} (Now: $trust)")
            }
            for (r in supRefs) {
                val sName = SupplierManager.getSupplier(r.supplierId)?.name ?: r.supplierId
                val sOk = NpcNetworkManager.isSupplierUnlocked(uuid, r.supplierId)
                descParts.add(if (sOk) "Supplier Referral: $sName (✔)" else "Refers Supplier $sName at Trust ${r.requiredTrust} (Now: $trust)")
            }

            val head = PhoneUiHelper.characterHead(
                rawIdOrContact = "customer:${cust.id}",
                title = if (!unlocked && canSample) "★ ${cust.name}" else cust.name,
                sub = statusLabel,
                subCol = statusCol,
                desc = descParts.joinToString(". ") + ".",
                footer = if (unlocked) "Click: Open Private SMS" else "Click: Smart GPS to ${cust.name}"
            )
            inv.setItem(slot, head)
            holder.slotActionMap[slot] = if (unlocked) "net_chat:customer:${cust.id}" else "net_gps:${cust.id}"
        }

        // Row 2 cols 4..6 (3 slots): The 3 Suppliers (Albert starter + Shirley & Salvador via Trust Referrals!)
        val supSlots = listOf(
            PhoneUiHelper.slot(2, 4),
            PhoneUiHelper.slot(2, 5),
            PhoneUiHelper.slot(2, 6)
        )
        for ((i, sup) in SupplierManager.allSuppliers().take(3).withIndex()) {
            val unlocked = NpcNetworkManager.isSupplierUnlocked(uuid, sup.id)
            val sTrust = SupplierManager.getTrust(uuid, sup.id)
            val rule = NpcNetworkManager.getSupplierRule(sup.id)
            val prog = NpcNetworkManager.evaluateSupplierProgress(uuid, sup.id)
            val friends = rule?.connectorNpcIds?.mapNotNull { CustomerOrderManager.getCustomer(it)?.name }?.joinToString(", ") ?: "Starter"

            val sub = if (unlocked) {
                "✔ SUPPLIER (Trust: $sTrust%)"
            } else if (prog.allConditionsMet()) {
                "★ READY — Deliver Order to $friends!"
            } else {
                "🔒 Friends ${prog.trustedCount}/${prog.requiredTrustedCount} | Deals ${prog.completedDeals}/${prog.requiredDeals}"
            }
            val subCol = when {
                unlocked -> GREEN
                prog.allConditionsMet() -> ACCENT
                else -> RED
            }
            val desc = if (unlocked) {
                "${sup.subtitle}. Tap to open Private SMS chat and order dead-drop supplies!"
            } else {
                "Needs ${prog.requiredTrustedCount} friend(s) at Trust ${prog.requiredTrust}+ ($friends), ${prog.requiredDeals} deals, Rank ${prog.requiredRank.displayName}. Then hand over an order for an in-person referral!"
            }
            val head = PhoneUiHelper.characterHead(
                rawIdOrContact = "supplier:${sup.id}",
                title = "Supplier: ${sup.name}",
                sub = sub,
                subCol = subCol,
                desc = desc,
                footer = if (unlocked) "Click: Open Supplier SMS" else "Locked until recommended!"
            )
            inv.setItem(supSlots[i], head)
            if (unlocked) {
                holder.slotActionMap[supSlots[i]] = "net_chat:supplier:${sup.id}"
            }
        }

        // Row 3 cols 2..5 (4 slots): The 4 Dealers (All via Trust Referrals!)
        val dealerSlots = listOf(
            PhoneUiHelper.slot(3, 2),
            PhoneUiHelper.slot(3, 3),
            PhoneUiHelper.slot(3, 4),
            PhoneUiHelper.slot(3, 5)
        )
        for ((i, did) in DealerManager.dealerIds().take(4).withIndex()) {
            val def = DealerManager.getDealer(did) ?: continue
            val st = DealerManager.getOrCreateState(did, uuid)
            val unlocked = NpcNetworkManager.isDealerUnlocked(uuid, did)
            val rule = NpcNetworkManager.getDealerRule(did)
            val prog = NpcNetworkManager.evaluateDealerProgress(uuid, did)
            val friends = rule?.connectorNpcIds?.mapNotNull { CustomerOrderManager.getCustomer(it)?.name }?.joinToString(", ") ?: "Locals"

            val sub = when {
                st.hired -> "✔ DEALER HIRED (${st.assignedCustomers.size}/10)"
                unlocked -> "★ REFERRED — Ready to Hire!"
                prog.allConditionsMet() -> "★ READY — Deliver Order to $friends!"
                else -> "🔒 Friends ${prog.trustedCount}/${prog.requiredTrustedCount} | Deals ${prog.completedDeals}/${prog.requiredDeals}"
            }
            val subCol = when {
                st.hired -> GREEN
                unlocked || prog.allConditionsMet() -> ACCENT
                else -> RED
            }
            val item = PhoneUiHelper.characterHead(
                rawIdOrContact = "dealer:$did",
                title = "Dealer: ${def.name}",
                sub = sub,
                subCol = subCol,
                desc = if (unlocked) {
                    "You've been recommended! Meet ${def.name} in ${def.subtitle} to hire or manage stock."
                } else {
                    "Needs ${prog.requiredTrustedCount} friend(s) at Trust ${prog.requiredTrust}+ ($friends), ${prog.requiredDeals} deals, Rank ${prog.requiredRank.displayName}. Deliver an order to one of them for an in-person referral dialog!"
                }
            )
            inv.setItem(dealerSlots[i], item)
            if (unlocked || st.hired) {
                holder.slotActionMap[dealerSlots[i]] = "net_chat:dealer:$did"
            }
        }

        // Row 3 col 6: Contacts Legend / Progress Summary
        val readyCnt = allCust.count { !CustomerOrderManager.isCustomerUnlocked(uuid, it.id) && NpcNetworkManager.canOfferSample(uuid, it.id) }
        val legend = ItemStack(Material.BOOK, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    m,
                    "How Contacts Work",
                    "$readyCnt Ready for Free Sample",
                    ACCENT,
                    "★ Gold = Next NPC ready for a Free Sample (click for GPS). Unlocking NPCs silently opens connected neighbors. Build Trust with NPCs to get Dealer & Supplier referrals!"
                )
            }
        }
        inv.setItem(PhoneUiHelper.slot(3, 6), legend)

        inv.setItem(PhoneUiHelper.slot(5, 2), PhoneUiHelper.backButton("Phone Home"))
        inv.setItem(PhoneUiHelper.slot(5, 6), PhoneUiHelper.closeButton("Close"))

        PhoneInventoryHider.hideForPhone(player)
        player.openInventory(inv)
    }

    // ==========================================================
    // 3. Vertical Negotiate Price & Schedule Order Screen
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

        val targetTick = CustomerOrderManager.getOrInitTargetTick(PlayerTimeManager.getTickOfDay(player.uniqueId), ord)
        val targetClock = DayPeriod.formatClock12(targetTick)
        val targetPeriod = DayPeriod.current(targetTick)
        val walkPreview = CustomerOrderManager.previewWalkInfo(player, ord)

        // Row 0 Center (0, 4): Customer Head + Order Card!
        val riskNote = if (overBudget) "⚠ WAY TOO HIGH (Will Refuse!)" else "Accept Odds: $chance%"
        val summary = PhoneUiHelper.characterHead(
            rawIdOrContact = "customer:${ord.customerId}",
            title = "${ord.customerName} (${ord.customerStatus.displayName})",
            sub = "Wants: ${ord.quantity}x ${ord.productName} $unitLbl",
            subCol = ord.customerStatus.color,
            desc = "Offer: $baseStr | Your Ask: $askStr ($riskNote). NPC will walk on foot to arrive on time!",
            footer = walkPreview
        )
        inv.setItem(PhoneUiHelper.slot(0, 4), summary)

        // Row 1 & Row 2: Price Haggle Controls + Exact Hour (-1h / +1h)
        inv.setItem(PhoneUiHelper.slot(1, 2), PhoneUiHelper.minusButton("-${sym}100", "Decrease asking price by ${sym}100."))
        inv.setItem(PhoneUiHelper.slot(1, 3), PhoneUiHelper.minusButton("-${sym}50", "Decrease asking price by ${sym}50."))
        inv.setItem(PhoneUiHelper.slot(2, 3), PhoneUiHelper.minusButton("-${sym}10", "Decrease asking price by ${sym}10."))
        inv.setItem(
            PhoneUiHelper.slot(2, 2),
            PhoneUiHelper.uiButton(PhoneUiHelper.CMD_MINUS, "-1 Hour ($targetClock)", "Meetup Time (${targetPeriod.displayName})", targetPeriod.color, "Move exact meetup time 1 hour earlier.")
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
            PhoneUiHelper.uiButton(PhoneUiHelper.CMD_PLUS, "+1 Hour ($targetClock)", "Meetup Time (${targetPeriod.displayName})", targetPeriod.color, "Move exact meetup time 1 hour later.")
        )

        holder.slotActionMap[PhoneUiHelper.slot(1, 2)] = "adj:-100"
        holder.slotActionMap[PhoneUiHelper.slot(1, 3)] = "adj:-50"
        holder.slotActionMap[PhoneUiHelper.slot(2, 3)] = "adj:-10"
        holder.slotActionMap[PhoneUiHelper.slot(2, 2)] = "hour:-1"
        holder.slotActionMap[PhoneUiHelper.slot(2, 5)] = "adj:10"
        holder.slotActionMap[PhoneUiHelper.slot(1, 5)] = "adj:50"
        holder.slotActionMap[PhoneUiHelper.slot(1, 6)] = "adj:100"
        holder.slotActionMap[PhoneUiHelper.slot(2, 6)] = "hour:1"

        val periodSlots = listOf(
            PhoneUiHelper.slot(3, 2),
            PhoneUiHelper.slot(3, 3),
            PhoneUiHelper.slot(3, 5),
            PhoneUiHelper.slot(3, 6)
        )
        val worldTime = PlayerTimeManager.getTickOfDay(player.uniqueId)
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
                PhoneUiHelper.uiButton(PhoneUiHelper.CMD_CLOSE, p.displayName, "Period Ended (${p.timeRange})", RED, "This period has already ended today.")
            }
            inv.setItem(s, btn)
            holder.slotActionMap[s] = "period:${p.id}"
        }

        inv.setItem(PhoneUiHelper.slot(5, 2), PhoneUiHelper.backButton("Chat"))
        inv.setItem(
            PhoneUiHelper.slot(5, 4),
            PhoneUiHelper.declineButton("Decline Order", "Turn down ${ord.customerName}'s order for ${ord.quantity}x ${ord.productName}.")
        )
        inv.setItem(PhoneUiHelper.slot(5, 6), PhoneUiHelper.closeButton("Close"))
        holder.slotActionMap[PhoneUiHelper.slot(5, 4)] = "decline"

        PhoneInventoryHider.hideForPhone(player)
        player.openInventory(inv)
    }

    // ==========================================================
    // 4. Vertical Products App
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
    // 5. Vertical Dealers App (With Character Heads + Referral Unlock Status!)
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
            val unlocked = NpcNetworkManager.isDealerUnlocked(player.uniqueId, did)
            val slot = slots.getOrNull(i) ?: continue
            val cashStr = MoneyHook.formatCurrency(st.pendingCash, sym, false)

            val item = if (st.hired) {
                val totalUnits = st.stock.sumOf { it.amount }
                PhoneUiHelper.characterHead(
                    rawIdOrContact = "dealer:${def.id}",
                    title = def.name,
                    sub = "HIRED • ${st.assignedCustomers.size}/10 Customers",
                    subCol = GREEN,
                    desc = "Stock Slots: ${st.stock.size}/5 ($totalUnits units) | Pending Cash: $cashStr. Meet ${def.name} face-to-face to collect cash or restock!",
                    footer = "Click: Assign Unlocked Customers (Max 10)"
                )
            } else if (unlocked) {
                val feeStr = MoneyHook.formatCurrency(def.signingFee, sym, false)
                PhoneUiHelper.characterHead(
                    rawIdOrContact = "dealer:${def.id}",
                    title = def.name,
                    sub = "★ UNLOCKED — Ready to Hire ($feeStr)",
                    subCol = ACCENT,
                    desc = "You have a referral! Meet ${def.name} in ${def.subtitle} and right-click them to hire (5 stock slots, ${(def.cutPercent * 100).roundToInt()}% cut)."
                )
            } else {
                val rule = NpcNetworkManager.getDealerRule(did)
                val (bestT, reqT) = NpcNetworkManager.getBestTrustProgressForDealer(player.uniqueId, did)
                val friends = rule?.connectorNpcIds?.mapNotNull { CustomerOrderManager.getCustomer(it)?.name }?.joinToString(", ") ?: "connected NPCs"
                PhoneUiHelper.characterHead(
                    rawIdOrContact = "dealer:${def.id}",
                    title = "${def.name} (LOCKED)",
                    sub = "🔒 Needs Referral (Trust $bestT/$reqT)",
                    subCol = RED,
                    desc = "Earn Trust $reqT+ with $friends by completing deals so one of them texts you an introduction to ${def.name}!"
                )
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

            val sub = when {
                !unlocked -> "🔒 LOCKED — Unlock via Mind-Map First"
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

            val icon = PhoneUiHelper.characterHead(
                rawIdOrContact = "customer:${cust.id}",
                title = cust.name,
                sub = sub,
                subCol = subCol,
                desc = "District: ${cust.district} | Tier: ${cust.status.displayName} (Max $${cust.maxBudget.toInt()}). Likes: ${cust.favoriteStrain.displayName}.",
                footer = when {
                    !unlocked -> "Check Contacts Network to unlock!"
                    assignedHere -> "Click to Unassign"
                    else -> "Click to Assign to ${def.name}"
                }
            )
            inv.setItem(slot, icon)
            holder.slotActionMap[slot] = cust.id
        }

        inv.setItem(PhoneUiHelper.slot(5, 2), PhoneUiHelper.backButton("Dealers"))
        inv.setItem(PhoneUiHelper.slot(5, 6), PhoneUiHelper.closeButton("Close"))

        PhoneInventoryHider.hideForPhone(player)
        player.openInventory(inv)
    }

    // ==========================================================
    // 6. Supplier Order Menu (Opened Directly From Supplier's Private SMS Chat!)
    // ==========================================================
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
                description = "Remaining Credit: ${MoneyHook.formatCurrency(rem, sym, false)}. $payLocStr."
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
                    description = if (unlocked) "Request a timed face-to-face meeting with ${sup.name} (-10% loyal discount!)." else "Keep ordering via dead drops until trust exceeds 90%."
                )
            }
        }
        inv.setItem(PhoneUiHelper.slot(3, 5), meetBtn)

        inv.setItem(PhoneUiHelper.slot(5, 2), PhoneUiHelper.backButton("SMS Chat"))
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
                PhoneUiHelper.slot(1, 2) -> openMessages(player)
                PhoneUiHelper.slot(1, 4) -> AerialMapManager.enterAerialMap(player)
                PhoneUiHelper.slot(1, 6) -> BankManager.openBankAppGui(player)
                PhoneUiHelper.slot(2, 2) -> openProducts(player)
                PhoneUiHelper.slot(2, 4) -> openDealersApp(player)
                PhoneUiHelper.slot(2, 6) -> RankUnlockMenuManager.openUnlocksGui(player, listOf(RankManager.getRank(player.uniqueId)), isLiveRankUp = false)
                PhoneUiHelper.slot(3, 4) -> openNetworkMindMap(player)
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
                    val act = holder.slotActionMap[slot] ?: return
                    if (act.startsWith("chat:")) {
                        val cid = act.removePrefix("chat:")
                        playClick(player, 1.2f)
                        openChatThread(player, cid)
                    }
                }
            }
            PhoneScreen.CHAT_THREAD -> when (slot) {
                PhoneUiHelper.slot(5, 2) -> openMessages(player)
                PhoneUiHelper.slot(5, 6) -> player.closeInventory()
                else -> {
                    val act = holder.slotActionMap[slot] ?: return
                    when {
                        act.startsWith("clear_thread:") -> {
                            val cid = act.removePrefix("clear_thread:")
                            PhoneNotificationManager.clearThread(player.uniqueId, cid)
                            playClick(player, 0.9f)
                            openChatThread(player, cid)
                        }
                        act.startsWith("sup_order:") -> {
                            openSupplierOrderMenu(player, act.removePrefix("sup_order:"))
                        }
                        act.startsWith("sup_meetup:") -> {
                            if (SupplierManager.requestFaceToFaceMeetup(player, act.removePrefix("sup_meetup:"))) {
                                player.closeInventory()
                            }
                        }
                        act.startsWith("gps_paystash:") -> {
                            val sid = act.removePrefix("gps_paystash:")
                            val ps = SupplierPaymentStashManager.getPayStashesFor(sid).firstOrNull() ?: return
                            val loc = ps.blockLocation() ?: return
                            player.closeInventory()
                            PhoneInventoryHider.restoreNow(player)
                            AerialMapManager.startNavigationTo(player, loc, ps.label)
                        }
                        act.startsWith("open_sched:") -> {
                            openScheduleOrder(player, act.removePrefix("open_sched:"))
                        }
                        act.startsWith("decline_ord:") -> {
                            val oid = act.removePrefix("decline_ord:")
                            CustomerOrderManager.declineOrder(player, oid)
                            openChatThread(player, holder.contextId ?: "system")
                        }
                        act.startsWith("gps_order:") -> {
                            val ord = CustomerOrderManager.getOrder(act.removePrefix("gps_order:")) ?: return
                            val loc = ord.meetupLocation() ?: return
                            player.closeInventory()
                            PhoneInventoryHider.restoreNow(player)
                            AerialMapManager.startNavigationTo(player, loc, ord.meetupLabel)
                        }
                        act.startsWith("gps_cust:") -> {
                            val cust = CustomerOrderManager.getCustomer(act.removePrefix("gps_cust:")) ?: return
                            val loc = CustomerOrderManager.getCustomerOriginLocation(cust, player.world.name) ?: return
                            player.closeInventory()
                            PhoneInventoryHider.restoreNow(player)
                            AerialMapManager.startNavigationTo(player, loc, cust.name)
                        }
                        act.startsWith("dealer_assign:") -> {
                            openDealerCustomerAssignment(player, act.removePrefix("dealer_assign:"))
                        }
                        act.startsWith("gps_dealer:") -> {
                            val did = act.removePrefix("gps_dealer:")
                            val sp = DealerManager.allSpawnedNpcs().firstOrNull { it.dealerId.equals(did, true) } ?: return
                            val loc = sp.toLocation() ?: return
                            player.closeInventory()
                            PhoneInventoryHider.restoreNow(player)
                            AerialMapManager.startNavigationTo(player, loc, sp.displayName)
                        }
                    }
                }
            }
            PhoneScreen.NETWORK -> when (slot) {
                PhoneUiHelper.slot(5, 2) -> openHome(player)
                PhoneUiHelper.slot(5, 6) -> player.closeInventory()
                else -> {
                    val act = holder.slotActionMap[slot] ?: return
                    if (act.startsWith("net_chat:")) {
                        openChatThread(player, act.removePrefix("net_chat:"))
                    } else if (act.startsWith("net_gps:")) {
                        val cust = CustomerOrderManager.getCustomer(act.removePrefix("net_gps:")) ?: return
                        val loc = CustomerOrderManager.getCustomerOriginLocation(cust, player.world.name)
                        if (loc != null) {
                            player.closeInventory()
                            PhoneInventoryHider.restoreNow(player)
                            AerialMapManager.startNavigationTo(player, loc, cust.name)
                        }
                    }
                }
            }
            PhoneScreen.SCHEDULE_ORDER -> when (slot) {
                PhoneUiHelper.slot(5, 2) -> {
                    val ord = CustomerOrderManager.getOrder(holder.contextId)
                    if (ord != null) openChatThread(player, "customer:${ord.customerId}") else openMessages(player)
                }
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
            PhoneScreen.SUPPLIER_ORDER -> when (slot) {
                PhoneUiHelper.slot(5, 2) -> {
                    val sid = holder.contextId
                    if (sid != null) openChatThread(player, "supplier:$sid") else openMessages(player)
                }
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
