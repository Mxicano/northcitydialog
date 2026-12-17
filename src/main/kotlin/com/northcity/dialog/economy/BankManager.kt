package com.northcity.dialog.economy

import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.phone.NotificationKind
import com.northcity.dialog.phone.PhoneManager
import com.northcity.dialog.phone.PhoneNotificationManager
import com.northcity.dialog.progression.RankManager
import com.northcity.dialog.progression.StreetRank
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
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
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
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor

enum class LaunderingBusiness(
    val id: String,
    val displayName: String,
    val purchasePrice: Double,
    val launderCap: Double,
    val cycleSeconds: Int,
    val minRank: StreetRank,
    val iconMaterial: Material,
    val accentColor: TextColor
) {
    LAUNDROMAT("laundromat", "Laundromat", 4000.0, 2000.0, 120, StreetRank.HOODLUM_5, Material.WATER_BUCKET, TextColor.color(0x58C4F6)),
    POST_OFFICE("post_office", "Post Office", 10000.0, 4000.0, 180, StreetRank.HUSTLER_2, Material.CHEST, TextColor.color(0xFCC860)),
    CAR_WASH("car_wash", "Car Wash", 20000.0, 6000.0, 240, StreetRank.BAGMAN_1, Material.SPONGE, TextColor.color(0x4ADE80)),
    TACO_TICKLERS("taco_ticklers", "Taco Ticklers", 50000.0, 8000.0, 300, StreetRank.ENFORCER_2, Material.COOKED_BEEF, TextColor.color(0xFB923C));

    companion object {
        fun parse(raw: String?): LaunderingBusiness? =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) || it.name.equals(raw?.trim(), ignoreCase = true) }
    }
}

data class ActiveLaunderJob(
    val businessId: String,
    val amount: Double,
    val startedAtMs: Long,
    val durationMs: Long
) {
    fun isReady(nowMs: Long = System.currentTimeMillis()): Boolean = (nowMs - startedAtMs) >= durationMs
    fun remainingSeconds(nowMs: Long = System.currentTimeMillis()): Long =
        (((startedAtMs + durationMs) - nowMs) / 1000L).coerceAtLeast(0L)
}

data class PlayerBankProfile(
    var bankBalance: Double = 0.0,
    var weeklyDeposited: Double = 0.0,
    var lastDepositWeek: Long = 0L,
    val ownedBusinesses: MutableSet<String> = mutableSetOf(),
    val activeLaunders: MutableMap<String, ActiveLaunderJob> = mutableMapOf()
)

data class AtmLocation(
    val id: String,
    val worldName: String,
    val x: Int,
    val y: Int,
    val z: Int
)

class BankMenuHolder(
    val mode: String, // "ATM" | "BANK_APP" | "LAUNDER"
    val slotActionMap: MutableMap<Int, String> = mutableMapOf()
) : InventoryHolder {
    lateinit var inv: Inventory
    override fun getInventory(): Inventory = inv
}

object BankManager : Listener {
    private val ACCENT = TextColor.color(0xFCC860)
    private val BLUE = TextColor.color(0x58C4F6)
    private val GREEN = TextColor.color(0x5BFF82)
    private val RED = TextColor.color(0xFF5E5E)

    private val accounts = ConcurrentHashMap<UUID, PlayerBankProfile>()
    private val atms = ConcurrentHashMap<String, AtmLocation>()

    private lateinit var plugin: Plugin
    private lateinit var bankFile: File
    private lateinit var atmFile: File
    lateinit var cashValueKey: NamespacedKey
        private set

    private var tickTask: BukkitTask? = null

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.bankFile = File(plugin.dataFolder, "player_bank.yml")
        this.atmFile = File(plugin.dataFolder, "atms.yml")
        this.cashValueKey = NamespacedKey(plugin, "nc_cash_bundle_val")

        loadAccounts()
        loadAtms()
        Bukkit.getPluginManager().registerEvents(this, plugin)

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickLaunderingJobs()
        }, 40L, 40L)
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        saveAccounts()
        saveAtms()
        accounts.clear()
        atms.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    private fun currentInGameWeek(): Long {
        val world = Bukkit.getWorlds().firstOrNull() ?: return 0L
        val day = world.fullTime / 24_000L
        return day / 7L
    }

    private fun getOrCreate(uuid: UUID): PlayerBankProfile {
        val prof = accounts.computeIfAbsent(uuid) { PlayerBankProfile(lastDepositWeek = currentInGameWeek()) }
        val curWeek = currentInGameWeek()
        if (prof.lastDepositWeek != curWeek) {
            prof.lastDepositWeek = curWeek
            prof.weeklyDeposited = 0.0
        }
        return prof
    }

    // ==========================================================
    // 1. Core Bank Operations & Physical Cash Bundle Item
    // ==========================================================
    fun getBankBalance(uuid: UUID): Double = getOrCreate(uuid).bankBalance

    fun getWeeklyDepositRemaining(uuid: UUID): Double {
        val limit = DialogConfig.economy.atmWeeklyDepositLimit
        return (limit - getOrCreate(uuid).weeklyDeposited).coerceAtLeast(0.0)
    }

    fun setBankBalance(player: Player, amount: Double) {
        val prof = getOrCreate(player.uniqueId)
        val delta = amount.coerceAtLeast(0.0) - prof.bankBalance
        prof.bankBalance = amount.coerceAtLeast(0.0)
        saveAccounts()
        if (kotlin.math.abs(delta) >= 0.01) {
            MoneyEffectManager.triggerEffect(player, MoneySlot.BANK, delta)
            DialogManager.refreshPlayerNow(player)
        }
    }

    fun depositBankDirect(player: Player, amount: Double) {
        if (amount <= 0.0) return
        val prof = getOrCreate(player.uniqueId)
        prof.bankBalance += amount
        saveAccounts()
        MoneyEffectManager.triggerEffect(player, MoneySlot.BANK, amount)
        DialogManager.refreshPlayerNow(player)
    }

    fun withdrawBankDirect(player: Player, amount: Double): Boolean {
        if (amount <= 0.0) return true
        val prof = getOrCreate(player.uniqueId)
        if (prof.bankBalance + 0.0001 < amount) return false
        prof.bankBalance = (prof.bankBalance - amount).coerceAtLeast(0.0)
        saveAccounts()
        MoneyEffectManager.triggerEffect(player, MoneySlot.BANK, -amount)
        DialogManager.refreshPlayerNow(player)
        return true
    }

    fun resetPlayer(uuid: UUID) {
        accounts[uuid] = PlayerBankProfile(bankBalance = 0.0, weeklyDeposited = 0.0, lastDepositWeek = currentInGameWeek())
        saveAccounts()
    }

    fun createCashBundleItem(amount: Double): ItemStack {
        val clean = amount.coerceAtLeast(1.0)
        val sym = DialogConfig.moneyHud.currencySymbol
        val label = MoneyHook.formatCurrency(clean, sym, false)
        val stack = Schedule1Catalog.createItem("cash_bundle", 1) ?: ItemStack(Material.PAPER, 1)
        stack.editMeta { m ->
            FarmingItems.applySchedule1Tooltip(
                meta = m,
                title = "Cash Bundle ($label)",
                subtitleText = "Physical Cash",
                subtitleColor = GREEN,
                description = "A banded stack of real North City cash. Right-click to deposit $label directly into your Cash wallet."
            )
            m.persistentDataContainer.set(cashValueKey, PersistentDataType.DOUBLE, clean)
        }
        return stack
    }

    // ==========================================================
    // 2. ATM Block Registration & Protection
    // ==========================================================
    fun addAtm(id: String, loc: Location): AtmLocation {
        val clean = id.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "_")
        val rec = AtmLocation(clean, loc.world.name, loc.blockX, loc.blockY, loc.blockZ)
        atms[clean] = rec
        saveAtms()
        return rec
    }

    fun removeAtm(id: String): Boolean {
        val ok = atms.remove(id.trim().lowercase()) != null
        if (ok) saveAtms()
        return ok
    }

    fun allAtms(): List<AtmLocation> = atms.values.sortedBy { it.id }

    fun isAtmAt(worldName: String, x: Int, y: Int, z: Int): Boolean =
        atms.values.any { it.worldName.equals(worldName, ignoreCase = true) && it.x == x && it.y == y && it.z == z }

    // ==========================================================
    // 3. ATM GUI (Deposit Cash->Bank up to Weekly Limit | Withdraw Bank->Cash Unlimited)
    // ==========================================================
    fun openAtmGui(player: Player) {
        val holder = BankMenuHolder("ATM")
        val inv = Bukkit.createInventory(holder, 36, Component.text("North City ATM", BLUE))
        holder.inv = inv

        val sym = DialogConfig.moneyHud.currencySymbol
        val cash = MoneyHook.resolveNumericBalance(player, DialogConfig.moneyHud.cashPlaceholder, true)
        val bank = getBankBalance(player.uniqueId)
        val remLimit = getWeeklyDepositRemaining(player.uniqueId)
        val limitStr = MoneyHook.formatCurrency(DialogConfig.economy.atmWeeklyDepositLimit, sym, false)

        // Row 1 (Slot 4): Account Summary
        val card = Schedule1Catalog.createItem("cash_bundle", 1) ?: ItemStack(Material.EMERALD, 1)
        card.editMeta { m ->
            FarmingItems.applySchedule1Tooltip(
                meta = m,
                title = "North City Bank ATM",
                subtitleText = "Bank: ${MoneyHook.formatCurrency(bank, sym, false)} | Cash: ${MoneyHook.formatCurrency(cash, sym, false)}",
                subtitleColor = BLUE,
                description = "Weekly ATM deposit limit: ${MoneyHook.formatCurrency(remLimit, sym, false)} remaining of $limitStr. Buy laundering businesses for unlimited clean bank deposits!"
            )
        }
        inv.setItem(4, card)

        // Row 2 (Slots 10, 11, 12, 13): Deposit Cash -> Bank
        val depAmounts = listOf(100.0, 500.0, 1000.0, 5000.0)
        for ((i, amt) in depAmounts.withIndex()) {
            val s = 10 + i
            val lbl = MoneyHook.formatCurrency(amt, sym, false)
            val ok = cash >= amt && remLimit >= amt
            val btn = ItemStack(if (ok) Material.LIME_CONCRETE else Material.GRAY_CONCRETE, 1).apply {
                editMeta { m ->
                    FarmingItems.applySchedule1Tooltip(
                        meta = m,
                        title = "Deposit $lbl -> Bank",
                        subtitleText = if (ok) "Cash -> Bank" else "Insufficient Cash or Weekly Limit",
                        subtitleColor = if (ok) GREEN else RED,
                        description = "Moves $lbl from Cash into your Bank account (counts toward your $limitStr weekly ATM cap)."
                    )
                }
            }
            inv.setItem(s, btn)
            holder.slotActionMap[s] = "dep:${amt.toInt()}"
        }

        // Row 3 (Slots 19, 20, 21, 22): Withdraw Bank -> Cash
        for ((i, amt) in depAmounts.withIndex()) {
            val s = 19 + i
            val lbl = MoneyHook.formatCurrency(amt, sym, false)
            val ok = bank >= amt
            val btn = ItemStack(if (ok) Material.LIGHT_BLUE_CONCRETE else Material.GRAY_CONCRETE, 1).apply {
                editMeta { m ->
                    FarmingItems.applySchedule1Tooltip(
                        meta = m,
                        title = "Withdraw $lbl -> Cash",
                        subtitleText = if (ok) "Bank -> Cash (No Limit)" else "Insufficient Bank Balance",
                        subtitleColor = if (ok) BLUE else RED,
                        description = "Withdraws $lbl from your Bank account straight into Cash."
                    )
                }
            }
            inv.setItem(s, btn)
            holder.slotActionMap[s] = "wd:${amt.toInt()}"
        }

        // Right Column: Laundering Portal (Slot 15) + Close (Slot 35)
        val laundBtn = ItemStack(Material.GOLD_BLOCK, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "Money Laundering",
                    subtitleText = "Bypass ATM Weekly Cap",
                    subtitleColor = ACCENT,
                    description = "Buy city businesses (Laundromat, Post Office, Car Wash, Taco Ticklers) to wash large cash stacks cleanly into your Bank!"
                )
            }
        }
        inv.setItem(15, laundBtn)
        holder.slotActionMap[15] = "open:launder"

        val close = ItemStack(Material.BARRIER, 1).apply {
            editMeta { m -> m.displayName(Component.text("Close ATM", RED, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false)) }
        }
        inv.setItem(35, close)
        holder.slotActionMap[35] = "close"

        player.openInventory(inv)
        playSound(player, "luxtw:atm.cash", 1.0f)
    }

    // ==========================================================
    // 4. Phone Bank & Money Laundering App GUI
    // ==========================================================
    fun openBankAppGui(player: Player) {
        val holder = BankMenuHolder("BANK_APP")
        val inv = Bukkit.createInventory(
            holder,
            54,
            com.northcity.dialog.phone.PhoneUiHelper.buildTitle(com.northcity.dialog.phone.PhoneUiHelper.UI_BANK, "Bank & Launder", BLUE)
        )
        holder.inv = inv

        val sym = DialogConfig.moneyHud.currencySymbol
        val prof = getOrCreate(player.uniqueId)
        val cash = MoneyHook.resolveNumericBalance(player, DialogConfig.moneyHud.cashPlaceholder, true)
        val remLimit = getWeeklyDepositRemaining(player.uniqueId)

        // Row 0 Center (0, 4): Balance Overview
        val overview = Schedule1Catalog.createItem("cash_bundle", 1) ?: ItemStack(Material.EMERALD, 1)
        overview.editMeta { m ->
            FarmingItems.applySchedule1Tooltip(
                meta = m,
                title = "Bank: ${MoneyHook.formatCurrency(prof.bankBalance, sym, false)}",
                subtitleText = "Cash: ${MoneyHook.formatCurrency(cash, sym, false)} | ATM Left: ${MoneyHook.formatCurrency(remLimit, sym, false)}",
                subtitleColor = BLUE,
                description = "Visit any city ATM to deposit/withdraw Cash, or run your owned laundering fronts below to convert Cash into clean Bank funds."
            )
        }
        inv.setItem(com.northcity.dialog.phone.PhoneUiHelper.slot(0, 4), overview)

        // Row 2 (2,2 / 2,3 / 2,5 / 2,6): All 4 Laundering Businesses inside Vertical Phone!
        val bizSlots = listOf(
            com.northcity.dialog.phone.PhoneUiHelper.slot(2, 2),
            com.northcity.dialog.phone.PhoneUiHelper.slot(2, 3),
            com.northcity.dialog.phone.PhoneUiHelper.slot(2, 5),
            com.northcity.dialog.phone.PhoneUiHelper.slot(2, 6)
        )
        val now = System.currentTimeMillis()
        for ((i, biz) in LaunderingBusiness.entries.withIndex()) {
            val slot = bizSlots[i]
            val owned = biz.id in prof.ownedBusinesses
            val activeJob = prof.activeLaunders[biz.id]
            val meetsRank = RankManager.meetsRank(player.uniqueId, biz.minRank)
            val capStr = MoneyHook.formatCurrency(biz.launderCap, sym, false)
            val buyStr = MoneyHook.formatCurrency(biz.purchasePrice, sym, false)

            val item = ItemStack(if (owned) biz.iconMaterial else Material.IRON_BARS, 1).apply {
                editMeta { m ->
                    when {
                        !owned && !meetsRank -> FarmingItems.applySchedule1Tooltip(
                            meta = m,
                            title = "${biz.displayName} (LOCKED)",
                            subtitleText = "Requires ${biz.minRank.displayName}",
                            subtitleColor = RED,
                            description = "Purchase Price: $buyStr (Bank). Launders up to $capStr Cash per ${biz.cycleSeconds}s cycle."
                        )
                        !owned -> FarmingItems.applySchedule1Tooltip(
                            meta = m,
                            title = "Buy ${biz.displayName} ($buyStr Bank)",
                            subtitleText = "Unlocked — Click to Purchase",
                            subtitleColor = ACCENT,
                            description = "Front business that cleans up to $capStr Cash into your Bank every ${biz.cycleSeconds}s.",
                            footer = "Paid from your Bank Balance!"
                        )
                        activeJob != null -> {
                            val rem = activeJob.remainingSeconds(now)
                            val amtStr = MoneyHook.formatCurrency(activeJob.amount, sym, false)
                            FarmingItems.applySchedule1Tooltip(
                                meta = m,
                                title = "${biz.displayName} (LAUNDERING)",
                                subtitleText = "Cleaning $amtStr • ${rem}s remaining",
                                subtitleColor = GREEN,
                                description = "Laundering in progress (works offline). Clean funds deposit directly into your Bank upon completion!"
                            )
                        }
                        else -> FarmingItems.applySchedule1Tooltip(
                            meta = m,
                            title = "${biz.displayName} (READY)",
                            subtitleText = "Click to Launder up to $capStr Cash",
                            subtitleColor = biz.accentColor,
                            description = "Takes up to $capStr from your Cash wallet and deposits it cleanly into your Bank after ${biz.cycleSeconds}s."
                        )
                    }
                }
            }
            inv.setItem(slot, item)
            holder.slotActionMap[slot] = "biz:${biz.id}"
        }

        // Row 5 Dock inside Vertical Phone: Back (5,2) & Close (5,6)
        val backSlot = com.northcity.dialog.phone.PhoneUiHelper.slot(5, 2)
        val closeSlot = com.northcity.dialog.phone.PhoneUiHelper.slot(5, 6)
        inv.setItem(backSlot, com.northcity.dialog.phone.PhoneUiHelper.backButton("Phone Home"))
        holder.slotActionMap[backSlot] = "home"
        inv.setItem(closeSlot, com.northcity.dialog.phone.PhoneUiHelper.closeButton("Close"))
        holder.slotActionMap[closeSlot] = "close"

        com.northcity.dialog.phone.PhoneInventoryHider.hideForPhone(player)
        player.openInventory(inv)
    }

    // ==========================================================
    // 5. Passive Laundering Ticker (Offline Timestamp Catch-Up!)
    // ==========================================================
    private fun tickLaunderingJobs() {
        val now = System.currentTimeMillis()
        var anyChanged = false
        for ((uuid, prof) in accounts) {
            if (prof.activeLaunders.isEmpty()) continue
            val doneIds = prof.activeLaunders.entries.filter { it.value.isReady(now) }.map { it.key }
            if (doneIds.isEmpty()) continue

            for (bid in doneIds) {
                val job = prof.activeLaunders.remove(bid) ?: continue
                prof.bankBalance += job.amount
                anyChanged = true
                val bizName = LaunderingBusiness.parse(bid)?.displayName ?: bid
                val amtStr = MoneyHook.formatCurrency(job.amount, DialogConfig.moneyHud.currencySymbol, false)
                Bukkit.getPlayer(uuid)?.let { p ->
                    MoneyEffectManager.triggerEffect(p, MoneySlot.BANK, job.amount)
                    DialogManager.refreshPlayerNow(p)
                    RankManager.addXp(p, 35, "Laundered at $bizName")
                }
                PhoneNotificationManager.pushNotification(
                    playerUuid = uuid,
                    kind = NotificationKind.INFO,
                    sender = bizName,
                    title = "Laundering Complete (+$amtStr Bank)",
                    body = "$amtStr in clean funds from $bizName has been deposited into your Bank account."
                )
            }
        }
        if (anyChanged) saveAccounts()
    }

    // ==========================================================
    // 6. Event Handlers: ATM Click, Cash Bundle Deposit & Bank/ATM Menu Clicks
    // ==========================================================
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onInteractAtmOrCashBundle(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        val player = event.player

        // A. Right-click physical Cash Bundle item -> deposit into Cash wallet!
        val hand = player.inventory.itemInMainHand
        if ((event.action == Action.RIGHT_CLICK_AIR || event.action == Action.RIGHT_CLICK_BLOCK) && !hand.type.isAir) {
            val cashVal = hand.itemMeta?.persistentDataContainer?.get(cashValueKey, PersistentDataType.DOUBLE)
            if (cashVal != null && cashVal > 0.0) {
                event.isCancelled = true
                if (hand.amount <= 1) player.inventory.setItemInMainHand(null) else hand.amount -= 1
                if (MoneyHook.isVaultConnected()) {
                    MoneyEffectManager.depositCashWithEffect(player, cashVal)
                } else {
                    MoneyEffectManager.triggerEffect(player, MoneySlot.CASH, cashVal)
                }
                DialogManager.refreshPlayerNow(player)
                playSound(player, "luxtw:atm.cash", 1.25f)
                val lbl = MoneyHook.formatCurrency(cashVal, DialogConfig.moneyHud.currencySymbol, false)
                player.sendMessage(Component.text("[Cash] Added $lbl to your Cash wallet!", GREEN))
                return
            }
        }

        // B. Right-click registered ATM block
        if (event.action != Action.RIGHT_CLICK_BLOCK) return
        val b = event.clickedBlock ?: return
        if (!isAtmAt(b.world.name, b.x, b.y, b.z)) return
        event.isCancelled = true
        openAtmGui(player)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onBankMenuClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? BankMenuHolder ?: return
        val player = event.whoClicked as? Player ?: return
        event.isCancelled = true
        if (event.clickedInventory != event.view.topInventory) return

        val action = holder.slotActionMap[event.slot] ?: return
        val sym = DialogConfig.moneyHud.currencySymbol
        when {
            action == "close" -> player.closeInventory()
            action == "home" -> PhoneManager.openHome(player)
            action == "open:launder" -> openBankAppGui(player)
            action.startsWith("dep:") -> {
                val amt = action.removePrefix("dep:").toDoubleOrNull() ?: return
                val rem = getWeeklyDepositRemaining(player.uniqueId)
                if (rem + 0.0001 < amt) {
                    player.sendMessage(Component.text("[ATM] Exceeds your remaining weekly deposit limit (${MoneyHook.formatCurrency(rem, sym, false)}). Use Money Laundering!", RED))
                    playSound(player, "minecraft:entity.villager.no", 0.9f)
                    return
                }
                if (MoneyHook.isVaultConnected()) {
                    if (!MoneyHook.hasEnough(player, amt)) {
                        player.sendMessage(Component.text("[ATM] You don't have ${MoneyHook.formatCurrency(amt, sym, false)} in Cash.", RED))
                        playSound(player, "minecraft:entity.villager.no", 0.9f)
                        return
                    }
                    if (!MoneyEffectManager.withdrawCashWithEffect(player, amt)) return
                }
                val prof = getOrCreate(player.uniqueId)
                prof.weeklyDeposited += amt
                depositBankDirect(player, amt)
                playSound(player, "luxtw:atm.cash", 1.2f)
                openAtmGui(player)
            }
            action.startsWith("wd:") -> {
                val amt = action.removePrefix("wd:").toDoubleOrNull() ?: return
                if (!withdrawBankDirect(player, amt)) {
                    player.sendMessage(Component.text("[ATM] Not enough funds in your Bank account.", RED))
                    playSound(player, "minecraft:entity.villager.no", 0.9f)
                    return
                }
                if (MoneyHook.isVaultConnected()) {
                    MoneyEffectManager.depositCashWithEffect(player, amt)
                } else {
                    MoneyEffectManager.triggerEffect(player, MoneySlot.CASH, amt)
                }
                DialogManager.refreshPlayerNow(player)
                playSound(player, "luxtw:atm.cash", 0.95f)
                openAtmGui(player)
            }
            action.startsWith("biz:") -> {
                val biz = LaunderingBusiness.parse(action.removePrefix("biz:")) ?: return
                handleBusinessClick(player, biz)
                openBankAppGui(player)
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onBankMenuDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is BankMenuHolder) event.isCancelled = true
    }

    private fun handleBusinessClick(player: Player, biz: LaunderingBusiness) {
        val prof = getOrCreate(player.uniqueId)
        val sym = DialogConfig.moneyHud.currencySymbol

        if (biz.id !in prof.ownedBusinesses) {
            if (!RankManager.meetsRank(player.uniqueId, biz.minRank)) {
                player.sendMessage(Component.text("[Bank] Requires Rank ${biz.minRank.displayName} to buy ${biz.displayName}!", RED))
                playSound(player, "minecraft:entity.villager.no", 0.9f)
                return
            }
            if (!withdrawBankDirect(player, biz.purchasePrice)) {
                player.sendMessage(Component.text("[Bank] You need ${MoneyHook.formatCurrency(biz.purchasePrice, sym, false)} in your BANK account to purchase ${biz.displayName}!", RED))
                playSound(player, "minecraft:entity.villager.no", 0.9f)
                return
            }
            prof.ownedBusinesses.add(biz.id)
            saveAccounts()
            playSound(player, "minecraft:entity.player.levelup", 1.3f)
            player.sendMessage(Component.text("[Business Purchased] You now own ${biz.displayName}! Click again to launder Cash into Bank.", GREEN))
            return
        }

        if (prof.activeLaunders.containsKey(biz.id)) {
            val rem = prof.activeLaunders[biz.id]!!.remainingSeconds()
            player.sendMessage(Component.text("[${biz.displayName}] Laundering in progress — ${rem}s remaining.", ACCENT))
            return
        }

        val cashAvail = if (MoneyHook.isVaultConnected()) {
            MoneyHook.resolveNumericBalance(player, DialogConfig.moneyHud.cashPlaceholder, true)
        } else {
            biz.launderCap
        }
        val toLaunder = floor(minOf(cashAvail, biz.launderCap))
        if (toLaunder < 10.0) {
            player.sendMessage(Component.text("[${biz.displayName}] You need at least ${sym}10 Cash to start a laundering batch.", RED))
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            return
        }
        if (MoneyHook.isVaultConnected() && !MoneyEffectManager.withdrawCashWithEffect(player, toLaunder)) return

        prof.activeLaunders[biz.id] = ActiveLaunderJob(
            businessId = biz.id,
            amount = toLaunder,
            startedAtMs = System.currentTimeMillis(),
            durationMs = biz.cycleSeconds * 1000L
        )
        saveAccounts()
        playSound(player, "luxtw:atm.cash", 1.35f)
        player.sendMessage(
            Component.text("[${biz.displayName}] ", biz.accentColor, TextDecoration.BOLD)
                .append(Component.text("Laundering ${MoneyHook.formatCurrency(toLaunder, sym, false)} Cash — clean Bank deposit arrives in ${biz.cycleSeconds}s!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
        )
    }

    private fun playSound(player: Player, id: String, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key(id), Sound.Source.MASTER, 0.7f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }

    // ==========================================================
    // 7. Persistence via SafeStorage (SQLite / MySQL / YAML)
    // ==========================================================
    private fun loadAccounts() {
        accounts.clear()
        val yaml = SafeStorage.loadYaml(bankFile)
        val root = yaml.getConfigurationSection("players") ?: return
        for (uidStr in root.getKeys(false)) {
            val uuid = runCatching { UUID.fromString(uidStr) }.getOrNull() ?: continue
            val s = root.getConfigurationSection(uidStr) ?: continue
            val prof = PlayerBankProfile(
                bankBalance = s.getDouble("bank", 0.0).coerceAtLeast(0.0),
                weeklyDeposited = s.getDouble("weekly-dep", 0.0).coerceAtLeast(0.0),
                lastDepositWeek = s.getLong("last-week", currentInGameWeek())
            )
            prof.ownedBusinesses.addAll(s.getStringList("businesses").map { it.lowercase() })
            val lSec = s.getConfigurationSection("launders")
            if (lSec != null) {
                for (bid in lSec.getKeys(false)) {
                    val ls = lSec.getConfigurationSection(bid) ?: continue
                    prof.activeLaunders[bid.lowercase()] = ActiveLaunderJob(
                        businessId = bid.lowercase(),
                        amount = ls.getDouble("amount", 0.0),
                        startedAtMs = ls.getLong("started", System.currentTimeMillis()),
                        durationMs = ls.getLong("duration", 120_000L)
                    )
                }
            }
            accounts[uuid] = prof
        }
    }

    fun saveAccounts() {
        if (!::bankFile.isInitialized) return
        val yaml = YamlConfiguration()
        for ((uuid, prof) in accounts) {
            val p = "players.$uuid"
            yaml.set("$p.bank", prof.bankBalance)
            yaml.set("$p.weekly-dep", prof.weeklyDeposited)
            yaml.set("$p.last-week", prof.lastDepositWeek)
            yaml.set("$p.businesses", prof.ownedBusinesses.sorted())
            for ((bid, job) in prof.activeLaunders) {
                yaml.set("$p.launders.$bid.amount", job.amount)
                yaml.set("$p.launders.$bid.started", job.startedAtMs)
                yaml.set("$p.launders.$bid.duration", job.durationMs)
            }
        }
        SafeStorage.saveYamlAsync(bankFile, yaml)
    }

    private fun loadAtms() {
        atms.clear()
        val yaml = SafeStorage.loadYaml(atmFile)
        val root = yaml.getConfigurationSection("atms") ?: return
        for (id in root.getKeys(false)) {
            val s = root.getConfigurationSection(id) ?: continue
            val w = s.getString("world") ?: continue
            atms[id.lowercase()] = AtmLocation(id.lowercase(), w, s.getInt("x"), s.getInt("y"), s.getInt("z"))
        }
    }

    private fun saveAtms() {
        if (!::atmFile.isInitialized) return
        val yaml = YamlConfiguration()
        for ((id, a) in atms) {
            yaml.set("atms.$id.world", a.worldName)
            yaml.set("atms.$id.x", a.x)
            yaml.set("atms.$id.y", a.y)
            yaml.set("atms.$id.z", a.z)
        }
        SafeStorage.saveYamlAsync(atmFile, yaml)
    }
}
