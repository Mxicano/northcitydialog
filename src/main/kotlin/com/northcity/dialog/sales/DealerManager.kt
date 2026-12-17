package com.northcity.dialog.sales

import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.farming.CustomItemKind
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.farming.ProductRarity
import com.northcity.dialog.farming.StrainType
import com.northcity.dialog.npc.NpcVoiceManager
import com.northcity.dialog.npc.NpcVoiceType
import com.northcity.dialog.phone.CustomerOrderManager
import com.northcity.dialog.phone.PhoneManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.DialogSession
import com.northcity.dialog.session.MoneyEffectManager
import com.northcity.dialog.session.MoneySlot
import com.northcity.dialog.steal.StealManager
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
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

class DealerMenuHolder(
    val dealerId: String,
    val mode: String, // "HIRE" or "MANAGE"
    val stockSlotMap: MutableMap<Int, Int> = mutableMapOf()
) : InventoryHolder {
    lateinit var inv: Inventory
    override fun getInventory(): Inventory = inv
}

object DealerManager : Listener {
    private val ACCENT = TextColor.color(0xFCC860)
    private val GREEN = TextColor.color(0x5BFF82)
    private val BLUE = TextColor.color(0x58C4F6)
    private val RED = TextColor.color(0xFF5E5E)

    private val dealers = ConcurrentHashMap<String, DealerDefinition>()
    private val playerStates = ConcurrentHashMap<String, PlayerDealerState>() // "dealerId:playerUuid"
    private val spawnedNpcs = ConcurrentHashMap<UUID, SpawnedDealerNpc>()

    private lateinit var plugin: Plugin
    lateinit var dealerNpcKey: NamespacedKey
        private set

    private lateinit var dealersFile: File
    private lateinit var statesFile: File
    private lateinit var npcsFile: File
    private var tickTask: BukkitTask? = null
    private var tickCounter: Int = 0

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.dealerNpcKey = NamespacedKey(plugin, "nc_dealer_id")
        this.dealersFile = File(plugin.dataFolder, "dealers.yml")
        this.statesFile = File(plugin.dataFolder, "player_dealers.yml")
        this.npcsFile = File(plugin.dataFolder, "dealer_npcs.yml")

        loadDealers()
        loadPlayerStates()
        loadSpawnedNpcs()
        FancyNpcsHook.onReady { materializeAllPersistedDealers() }
        Bukkit.getPluginManager().registerEvents(this, plugin)

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickCounter++
            val interval = DialogConfig.sales.dealerTickIntervalSeconds.coerceAtLeast(1)
            if (tickCounter % interval == 0) {
                tickOnlineDealers()
            }
            if (tickCounter % 3 == 0) {
                ensureDealerHolograms()
            }
        }, 20L, 20L)
    }

    fun reload(plugin: Plugin) {
        savePlayerStates()
        saveSpawnedNpcs()
        loadDealers()
        ensureDealerHolograms()
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        savePlayerStates()
        saveSpawnedNpcs()
        for (npc in spawnedNpcs.values) {
            FancyNpcsHook.removeManagedNpc(npc.fancyKey)
            npc.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
            npc.holoUuid = null
        }
        dealers.clear()
        playerStates.clear()
        spawnedNpcs.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun dealerIds(): List<String> = dealers.keys.sorted()
    fun allSpawnedNpcs(): List<SpawnedDealerNpc> = spawnedNpcs.values.toList()

    fun resetPlayer(playerUuid: UUID) {
        playerStates.keys.removeIf { it.endsWith(":$playerUuid") }
        savePlayerStates()
    }

    fun hiredCount(playerUuid: UUID): Int =
        dealers.keys.count { playerStates[stateKey(it, playerUuid)]?.hired == true }

    fun totalPendingCash(playerUuid: UUID): Double {
        var total = 0.0
        for (did in dealers.keys) {
            total += playerStates[stateKey(did, playerUuid)]?.pendingCash ?: 0.0
        }
        return total
    }

    fun allAssignedCustomerIds(playerUuid: UUID): Set<String> {
        val out = HashSet<String>()
        for (did in dealers.keys) {
            playerStates[stateKey(did, playerUuid)]?.assignedCustomers?.let { out.addAll(it) }
        }
        return out
    }

    fun findAssignedDealerId(playerUuid: UUID, customerId: String): String? {
        val target = customerId.lowercase()
        for (did in dealers.keys) {
            val st = playerStates[stateKey(did, playerUuid)] ?: continue
            if (st.hired && st.assignedCustomers.any { it.equals(target, ignoreCase = true) }) {
                return did
            }
        }
        return null
    }

    fun toggleCustomerAssignment(player: Player, dealerId: String, customerId: String) {
        val st = getOrCreateState(dealerId, player.uniqueId)
        if (!st.hired) return
        val cid = customerId.lowercase()
        if (st.assignedCustomers.removeIf { it.equals(cid, ignoreCase = true) }) {
            savePlayerStates()
            return
        }
        if (!CustomerOrderManager.isCustomerUnlocked(player.uniqueId, cid)) {
            val cname = CustomerOrderManager.getCustomer(cid)?.name ?: cid
            player.sendMessage(
                Component.text("[Dealer] ", RED, TextDecoration.BOLD)
                    .append(Component.text("$cname is LOCKED! Give them a Free Sample in person first to unlock them.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            return
        }
        if (st.assignedCustomers.size >= 10) {
            player.sendMessage(Component.text("[Dealer] Maximum 10 customers can be assigned per dealer!", RED))
            return
        }
        // Remove customer from any other dealer of this player first
        for (otherId in dealers.keys) {
            if (!otherId.equals(dealerId, ignoreCase = true)) {
                playerStates[stateKey(otherId, player.uniqueId)]?.assignedCustomers?.removeIf { it.equals(cid, ignoreCase = true) }
            }
        }
        st.assignedCustomers.add(cid)
        st.lastSaleTickMs = System.currentTimeMillis()
        savePlayerStates()
    }

    fun collectCashRemote(player: Player, dealerId: String): Double {
        val def = getDealer(dealerId) ?: return 0.0
        val state = getOrCreateState(dealerId, player.uniqueId)
        if (!state.hired) return 0.0
        catchUpSales(def, state, System.currentTimeMillis())
        val payout = kotlin.math.floor(state.pendingCash)
        if (payout < 1.0) {
            playSound(player, "minecraft:entity.villager.no", 1.0f)
            return 0.0
        }
        state.pendingCash = (state.pendingCash - payout).coerceAtLeast(0.0)
        savePlayerStates()
        if (MoneyHook.isVaultConnected()) {
            MoneyEffectManager.depositCashWithEffect(player, payout)
        } else {
            MoneyEffectManager.triggerEffect(player, MoneySlot.CASH, payout)
        }
        DialogManager.refreshPlayerNow(player)
        playSound(player, "minecraft:entity.player.levelup", 1.45f)
        val payStr = MoneyHook.formatCurrency(payout, DialogConfig.moneyHud.currencySymbol, false)
        player.sendMessage(
            Component.text("[${def.name}] ", def.accentColor, TextDecoration.BOLD)
                .append(Component.text("Transferred $payStr from dealer earnings!", GREEN).decoration(TextDecoration.BOLD, false))
        )
        return payout
    }
    fun dealerCount(): Int = dealers.size
    fun npcCount(): Int = spawnedNpcs.size
    fun getDealer(id: String?): DealerDefinition? = if (id.isNullOrBlank()) null else dealers[id.trim().lowercase()]

    fun isDealerNpc(entity: LivingEntity): Boolean = false

    fun getDealerIdOf(entity: LivingEntity): String? = null

    private fun stateKey(dealerId: String, playerUuid: UUID): String = "${dealerId.lowercase()}:$playerUuid"

    fun getOrCreateState(dealerId: String, playerUuid: UUID): PlayerDealerState =
        playerStates.computeIfAbsent(stateKey(dealerId, playerUuid)) {
            PlayerDealerState(dealerId.lowercase(), playerUuid)
        }

    // ==========================================================
    // 1. Spawning & Removing Persistent Dealer NPCs
    // ==========================================================
    fun spawnDealerNpc(location: Location, dealerId: String, customName: String? = null, customSkin: String? = null): SpawnedDealerNpc? {
        val def = getDealer(dealerId) ?: return null
        val name = customName?.takeIf { it.isNotBlank() } ?: def.name
        val skin = customSkin?.takeIf { it.isNotBlank() } ?: def.skin
        val fKey = "nc_dealer_${def.id}_${location.blockX}_${location.blockZ}".replace("-", "n")
        val uid = FancyNpcsHook.deterministicUuid(fKey)

        val rec = SpawnedDealerNpc(
            entityUuid = uid,
            fancyKey = fKey,
            dealerId = def.id,
            displayName = name,
            skin = skin,
            worldName = location.world.name,
            x = location.x,
            y = location.y,
            z = location.z,
            yaw = location.yaw
        )
        materializeDealerRecord(rec, def)
        spawnedNpcs[rec.entityUuid] = rec
        spawnHologramFor(rec, def)
        saveSpawnedNpcs()
        return rec
    }

    private fun materializeAllPersistedDealers() {
        for (rec in spawnedNpcs.values) {
            val def = dealers[rec.dealerId] ?: continue
            materializeDealerRecord(rec, def)
            spawnHologramFor(rec, def)
        }
    }

    private fun materializeDealerRecord(rec: SpawnedDealerNpc, def: DealerDefinition) {
        val loc = rec.toLocation() ?: return
        val hex = String.format(Locale.US, "#%06X", def.accentColor.value())
        FancyNpcsHook.spawnManagedNpc(
            key = rec.fancyKey,
            role = ManagedNpcRole.DEALER,
            refId = def.id,
            displayName = rec.displayName,
            miniMessageName = "<$hex><bold>${rec.displayName}",
            jobId = "dealer",
            location = loc,
            skin = rec.skin.ifBlank { def.skin },
            stealable = false,
            turnToPlayer = true,
            fixedUuid = rec.entityUuid
        )
    }

    fun removeNearestDealerNpc(origin: Location, maxRadius: Double = 5.0): SpawnedDealerNpc? {
        val maxSq = maxRadius * maxRadius
        var best: SpawnedDealerNpc? = null
        var bestSq = maxSq
        for (rec in spawnedNpcs.values) {
            val loc = rec.toLocation() ?: continue
            if (loc.world != origin.world) continue
            val dSq = loc.distanceSquared(origin)
            if (dSq <= bestSq) {
                bestSq = dSq
                best = rec
            }
        }
        val target = best ?: return null
        spawnedNpcs.remove(target.entityUuid)
        FancyNpcsHook.removeManagedNpc(target.fancyKey)
        target.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
        saveSpawnedNpcs()
        return target
    }

    private fun ensureDealerHolograms() {
        for (rec in spawnedNpcs.values) {
            val def = dealers[rec.dealerId] ?: continue
            val loc = rec.toLocation() ?: continue
            if (!loc.world.isChunkLoaded(loc.blockX shr 4, loc.blockZ shr 4)) continue
            if (FancyNpcsHook.getManagedByKey(rec.fancyKey) == null) continue
            val existingHolo = rec.holoUuid?.let { Bukkit.getEntity(it) as? TextDisplay }
            if (existingHolo == null || !existingHolo.isValid) {
                spawnHologramFor(rec, def)
            }
        }
    }

    private fun spawnHologramFor(rec: SpawnedDealerNpc, def: DealerDefinition) {
        rec.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
        val loc = rec.toLocation() ?: return
        if (!loc.world.isChunkLoaded(loc.blockX shr 4, loc.blockZ shr 4)) return

        val cutPct = (def.cutPercent * 100.0).roundToInt()
        val disp = loc.world.spawn(loc.clone().add(0.0, 2.35, 0.0), TextDisplay::class.java) { td ->
            SafeStorage.tagManagedDisplay(td)
            td.billboard = Display.Billboard.CENTER
            td.isShadowed = true
            td.backgroundColor = Color.fromARGB(185, 16, 18, 24)
            td.text(
                Component.text(def.name, def.accentColor, TextDecoration.BOLD)
                    .append(Component.newline())
                    .append(Component.text("${def.subtitle} • $cutPct% Cut", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                    .append(Component.newline())
                    .append(Component.text("[Right-Click to Manage]", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
        }
        rec.holoUuid = disp.uniqueId
    }

    // ==========================================================
    // 2. Passive Sales Engine (Timestamp Catch-Up — Works Offline!)
    // ==========================================================
    private fun catchUpSales(def: DealerDefinition, state: PlayerDealerState, nowMs: Long): Int {
        if (!state.hired || state.stock.isEmpty()) {
            state.lastSaleTickMs = nowMs
            return 0
        }
        if (DialogConfig.phone.dealerRequireAssignedCustomers && state.assignedCustomers.isEmpty()) {
            state.lastSaleTickMs = nowMs
            return 0
        }
        // More assigned customers = faster passive street sales (up to 1.7x speed with 8 customers)
        val custFactor = 1.0 + (state.assignedCustomers.size.coerceIn(0, 10) * 0.08)
        val intervalMs = ((def.saleIntervalSeconds * 1000.0) / custFactor).toLong().coerceAtLeast(5000L)
        val elapsedMs = (nowMs - state.lastSaleTickMs).coerceAtLeast(0L)
        val cycles = (elapsedMs / intervalMs).toInt()
        if (cycles <= 0) return 0

        var unitsSold = 0
        val playerCut = (1.0 - def.cutPercent).coerceIn(0.1, 1.0)

        for (c in 0 until cycles) {
            val slot = state.stock.firstOrNull { it.amount > 0 } ?: break
            val gross = FarmingItems.calculatePackagedUnitValue(slot.isJar, slot.strain, slot.rarity, slot.mixed)
            val netPayout = kotlin.math.round(gross * playerCut).coerceAtLeast(1.0)

            slot.amount -= 1
            if (slot.amount <= 0) {
                state.stock.remove(slot)
            }
            state.pendingCash += netPayout
            state.totalUnitsSold += 1
            state.totalEarned += netPayout
            unitsSold++
        }

        state.lastSaleTickMs = if (state.stock.isEmpty()) nowMs else state.lastSaleTickMs + (unitsSold.toLong() * intervalMs)
        return unitsSold
    }

    private fun tickOnlineDealers() {
        val nowMs = System.currentTimeMillis()
        var changed = false
        for (player in Bukkit.getOnlinePlayers()) {
            val uuid = player.uniqueId
            for (def in dealers.values) {
                val st = playerStates[stateKey(def.id, uuid)] ?: continue
                if (!st.hired || st.stock.isEmpty()) continue
                val sold = catchUpSales(def, st, nowMs)
                if (sold > 0) {
                    changed = true
                    // Subtle notification when dealer finishes selling their whole stash!
                    if (st.stock.isEmpty()) {
                        val cashStr = MoneyHook.formatCurrency(st.pendingCash, DialogConfig.moneyHud.currencySymbol, false)
                        com.northcity.dialog.phone.PhoneNotificationManager.pushNotification(
                            playerUuid = uuid,
                            kind = com.northcity.dialog.phone.NotificationKind.DEALER_OUT_OF_STOCK,
                            sender = def.name,
                            title = "Out of Stock! ($cashStr ready)",
                            body = "I sold all my product to your assigned customers! Bring more Baggies/Jars and collect $cashStr.",
                            refId = def.id
                        )
                    }
                }
            }
        }
        if (changed) savePlayerStates()
    }

    // ==========================================================
    // 3. Opening Dealer GUIs (Hire Menu OR Manage Stock & Collect Cash Menu)
    // ==========================================================
    fun openDealer(player: Player, dealerId: String): Boolean {
        if (!DialogConfig.sales.enabled) return false
        val def = getDealer(dealerId) ?: return false
        val state = getOrCreateState(def.id, player.uniqueId)

        NpcVoiceManager.speak(player, NpcVoiceType.DEALER, def.name, player.location)

        if (!state.hired) {
            if (!com.northcity.dialog.phone.NpcNetworkManager.isDealerUnlocked(player.uniqueId, def.id)) {
                val rule = com.northcity.dialog.phone.NpcNetworkManager.getDealerRule(def.id)
                val (bestT, reqT) = com.northcity.dialog.phone.NpcNetworkManager.getBestTrustProgressForDealer(player.uniqueId, def.id)
                val friends = rule?.connectorNpcIds?.mapNotNull { com.northcity.dialog.phone.CustomerOrderManager.getCustomer(it)?.name }
                    ?.joinToString(", ") ?: "my contacts"
                val theme = DialogConfig.themeForSpeaker(def.name)
                val lockedDialog = DialogSession(
                    player = player,
                    theme = theme,
                    rawSpeakerName = def.name,
                    rawText = "Who sent you? I don't work with strangers. Build trust ($bestT/$reqT) and complete deals with $friends until one of them recommends me to you in person.",
                    rawOptions = listOf("Leave (Got it)"),
                    origin = player.location.clone(),
                    onSelectOption = {},
                    onAdvance = {},
                    onCancel = {}
                )
                DialogManager.start(lockedDialog)
                return true
            }
            openDealerHireDialogue(player, def, state)
            return true
        }

        val soldNow = catchUpSales(def, state, System.currentTimeMillis())
        if (soldNow > 0) savePlayerStates()

        openHiredDealerDialog(player, def, state)
        return true
    }

    fun openHiredDealerDialog(player: Player, def: DealerDefinition, state: PlayerDealerState) {
        val sym = DialogConfig.moneyHud.currencySymbol
        val pending = kotlin.math.floor(state.pendingCash)
        val pendingStr = MoneyHook.formatCurrency(pending, sym, false)
        val totalUnits = state.stock.sumOf { it.amount }
        val greeting = when {
            pending >= 1.0 && state.stock.isEmpty() ->
                "Good timing, boss! I cleared the whole stash — got $pendingStr cash ready for you. Bring more product!"
            pending >= 1.0 ->
                "Business is moving steady. I've got $pendingStr cash ready for pickup and ${state.stock.size}/5 slots ($totalUnits units) stocked."
            state.assignedCustomers.isEmpty() ->
                "I'm ready to work, boss, but you haven't assigned any unlocked customers to me yet! Check your Phone."
            state.stock.isEmpty() ->
                "Pockets are dry right now, boss. Hand me some packaged Baggies or 5x Jars and I'll hit the block."
            else ->
                "Still working through ${state.stock.size}/5 slots ($totalUnits units) for your ${state.assignedCustomers.size} customer(s)."
        }

        val theme = DialogConfig.themeForSpeaker(def.name)
        val session = DialogSession(
            player = player,
            theme = theme,
            rawSpeakerName = def.name,
            rawText = greeting,
            rawOptions = listOf(
                "Collect Cash ($pendingStr)",
                "Manage Stock (${state.stock.size}/5 Slots)",
                "Assign Customers (${state.assignedCustomers.size}/10)",
                "Leave (Nevermind)"
            ),
            origin = player.location.clone(),
            onSelectOption = { idx ->
                when (idx) {
                    0 -> collectCashFaceToFace(player, def, state)
                    1 -> openManageMenu(player, def, state)
                    2 -> PhoneManager.openDealerCustomerAssignment(player, def.id)
                }
            },
            onAdvance = {},
            onCancel = {}
        )
        DialogManager.start(session)
    }

    private fun collectCashFaceToFace(player: Player, def: DealerDefinition, state: PlayerDealerState) {
        catchUpSales(def, state, System.currentTimeMillis())
        val payout = kotlin.math.floor(state.pendingCash)
        NpcVoiceManager.speak(player, NpcVoiceType.DEALER, def.name, player.location)

        if (payout < 1.0) {
            playSound(player, "minecraft:entity.villager.no", 1.0f)
            player.sendMessage(
                Component.text("[${def.name}] ", def.accentColor, TextDecoration.BOLD)
                    .append(Component.text("Nothing to collect yet, boss. Give me a bit more time to move product.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
            )
            return
        }

        state.pendingCash = (state.pendingCash - payout).coerceAtLeast(0.0)
        savePlayerStates()

        if (MoneyHook.isVaultConnected()) {
            MoneyEffectManager.depositCashWithEffect(player, payout)
        } else {
            MoneyEffectManager.triggerEffect(player, MoneySlot.CASH, payout)
        }
        DialogManager.refreshPlayerNow(player)
        playSound(player, "minecraft:entity.player.levelup", 1.45f)

        com.northcity.dialog.progression.RankManager.addXp(player, 20, "Dealer Collection")
        val payStr = MoneyHook.formatCurrency(payout, DialogConfig.moneyHud.currencySymbol, false)
        player.sendMessage(
            Component.text("[${def.name}] ", def.accentColor, TextDecoration.BOLD)
                .append(Component.text("Here's your cut: ", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                .append(Component.text(payStr, GREEN, TextDecoration.BOLD))
                .append(Component.text(" — deposited straight into your cash!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
        )
    }

    /**
     * Face-to-face 2-step Schedule 1 Narrative Hiring Dialogue:
     * Step 1: Dealer introduces themselves & explains how they heard about the player.
     * Step 2: Dealer states mandatory signing fee + cut % + 5-slot terms with Accept / Decline choices.
     */
    private fun openDealerHireDialogue(player: Player, def: DealerDefinition, state: PlayerDealerState) {
        val sym = DialogConfig.moneyHud.currencySymbol
        val feeStr = MoneyHook.formatCurrency(def.signingFee, sym, false)
        val cutPct = (def.cutPercent * 100.0).roundToInt()
        val theme = DialogConfig.themeForSpeaker(def.name)

        val introText = def.introLine
            .replace("%player_name%", player.name)
            .replace("%fee%", feeStr)
            .replace("%cut%", "$cutPct%")

        val step1 = DialogSession(
            player = player,
            theme = theme,
            rawSpeakerName = def.name,
            rawText = introText,
            rawOptions = emptyList(),
            origin = player.location.clone(),
            onSelectOption = {},
            onAdvance = {
                NpcVoiceManager.speak(player, NpcVoiceType.DEALER, def.name, player.location)
                val pitchText = def.pitchLine
                    .replace("%player_name%", player.name)
                    .replace("%fee%", feeStr)
                    .replace("%cut%", "$cutPct%")
                val step2 = DialogSession(
                    player = player,
                    theme = theme,
                    rawSpeakerName = def.name,
                    rawText = pitchText,
                    rawOptions = listOf(
                        "Accept Deal (Pay $feeStr + $cutPct% Cut)",
                        "Decline for Now"
                    ),
                    origin = player.location.clone(),
                    onSelectOption = { idx ->
                        if (idx == 0) {
                            handleHireDealer(player, def, state)
                        } else {
                            NpcVoiceManager.speak(player, NpcVoiceType.DEALER, def.name, player.location)
                            player.sendMessage(
                                Component.text("[${def.name}] ", def.accentColor, TextDecoration.BOLD)
                                    .append(Component.text("No hard feelings. Come talk to me whenever you're ready to scale up.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                            )
                        }
                    },
                    onAdvance = {},
                    onCancel = {}
                )
                DialogManager.start(step2)
            },
            onCancel = {}
        )
        DialogManager.start(step1)
    }

    private fun openManageMenu(player: Player, def: DealerDefinition, state: PlayerDealerState) {
        val holder = DealerMenuHolder(def.id, "MANAGE")
        val inv = Bukkit.createInventory(
            holder,
            36,
            Component.text("Dealer: ${def.name}", def.accentColor)
        )
        holder.inv = inv

        val sym = DialogConfig.moneyHud.currencySymbol
        val cutPct = (def.cutPercent * 100.0).roundToInt()
        val stockAreaSlots = (0 until 27).toList()

        // Populate locked/empty/filled slots up to def.maxSlots
        for (i in 0 until 27) {
            if (i >= def.maxSlots) {
                val locked = ItemStack(Material.GRAY_STAINED_GLASS_PANE, 1).apply {
                    editMeta { m -> m.displayName(Component.text(" ", NamedTextColor.DARK_GRAY)) }
                }
                inv.setItem(i, locked)
                continue
            }

            val stocked = state.stock.getOrNull(i)
            if (stocked != null && stocked.amount > 0) {
                val icon = if (stocked.isJar) {
                    FarmingItems.createJar(stocked.strain, stocked.rarity, stocked.amount.coerceAtMost(64), stocked.mixed)
                } else {
                    FarmingItems.createBaggie(stocked.strain, stocked.rarity, stocked.amount.coerceAtMost(64), stocked.mixed)
                }
                val unitGross = FarmingItems.calculatePackagedUnitValue(stocked.isJar, stocked.strain, stocked.rarity, stocked.mixed)
                val unitNet = kotlin.math.round(unitGross * (1.0 - def.cutPercent))
                val netStr = MoneyHook.formatCurrency(unitNet, sym, false)
                icon.editMeta { m ->
                    val lore = m.lore()?.toMutableList() ?: mutableListOf()
                    lore.add(Component.empty())
                    lore.add(Component.text("Stocked: ${stocked.amount}x (Net: $netStr/unit)", GREEN).decoration(TextDecoration.ITALIC, false))
                    lore.add(Component.text("Click to withdraw back to inventory", ACCENT).decoration(TextDecoration.ITALIC, false))
                    m.lore(lore)
                }
                inv.setItem(stockAreaSlots[i], icon)
                holder.stockSlotMap[stockAreaSlots[i]] = i
            }
        }

        // Bottom Bar (slots 27..35)
        // Slot 27: Collect Pending Cash!
        val cashStr = MoneyHook.formatCurrency(state.pendingCash, sym, false)
        val collectBtn = Schedule1Catalog.createItem("cash_bundle", 1) ?: ItemStack(Material.EMERALD, 1)
        collectBtn.editMeta { m ->
            FarmingItems.applySchedule1Tooltip(
                meta = m,
                title = "Pending Cash: $cashStr",
                subtitleText = "Face-to-Face Handover",
                subtitleColor = if (state.pendingCash >= 1.0) GREEN else NamedTextColor.GRAY,
                description = "Click to collect your dealer earnings here in person, or select Collect Cash in the dealer dialogue.",
                footer = "Lifetime Sold: ${state.totalUnitsSold} | Customers: ${state.assignedCustomers.size}/10"
            )
        }
        inv.setItem(27, collectBtn)

        // Slot 31: How to Stock Info
        val guide = ItemStack(Material.PAPER, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "${def.name} ($cutPct% Cut)",
                    subtitleText = "Slots Used: ${state.stock.size}/${def.maxSlots}",
                    subtitleColor = def.accentColor,
                    description = "Click any packaged Baggie or Jar in YOUR inventory below to give it to ${def.name} for passive street sales.",
                    footer = "Rate: 1 unit every ${def.saleIntervalSeconds}s (Works Offline!)"
                )
            }
        }
        inv.setItem(31, guide)

        // Slot 35: Close
        val close = ItemStack(Material.BARRIER, 1).apply {
            editMeta { m ->
                m.displayName(Component.text("Close", RED, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            }
        }
        inv.setItem(35, close)

        player.openInventory(inv)
    }

    // ==========================================================
    // 4. Events: Right-Click Dealer NPC, Hire, Stock Transfer & Cash Pickup
    // ==========================================================


    @EventHandler(priority = EventPriority.HIGHEST)
    fun onDealerMenuClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? DealerMenuHolder ?: return
        val player = event.whoClicked as? Player ?: return
        event.isCancelled = true

        val def = getDealer(holder.dealerId) ?: run {
            player.closeInventory()
            return
        }
        val state = getOrCreateState(def.id, player.uniqueId)

        if (holder.mode == "HIRE") {
            if (event.clickedInventory != event.view.topInventory) return
            when (event.slot) {
                11 -> handleHireDealer(player, def, state)
                15 -> player.closeInventory()
            }
            return
        }

        // MANAGE mode
        // A. Clicked inside player's OWN bottom inventory -> deposit Baggie or Jar to dealer stock!
        if (event.clickedInventory == event.view.bottomInventory) {
            if (event.click != ClickType.LEFT && event.click != ClickType.RIGHT &&
                event.click != ClickType.SHIFT_LEFT && event.click != ClickType.SHIFT_RIGHT
            ) return
            val clicked = event.view.bottomInventory.getItem(event.slot) ?: return
            if (clicked.amount <= 0) return
            if (!FarmingItems.isPackagedProduct(clicked)) {
                player.sendMessage(Component.text("[${def.name}] I only accept packaged Baggies or 5x Jars!", ACCENT))
                playSound(player, "minecraft:entity.villager.no", 1.0f)
                return
            }

            val isJar = (FarmingItems.getKind(clicked) == CustomItemKind.JAR)
            val strain = FarmingItems.getStrain(clicked) ?: return
            val rarity = FarmingItems.getRarity(clicked)
            val mixed = FarmingItems.isMixed(clicked)
            val transferQty = if (event.click == ClickType.RIGHT) 1 else clicked.amount

            // Merge into existing matching stock slot or allocate new slot up to def.maxSlots
            val existing = state.stock.firstOrNull {
                it.isJar == isJar && it.strain == strain && it.rarity == rarity && it.mixed == mixed
            }
            if (existing == null && state.stock.size >= def.maxSlots) {
                player.sendMessage(Component.text("[${def.name}] My stash is full (${def.maxSlots}/${def.maxSlots} slots)!", RED))
                playSound(player, "minecraft:entity.villager.no", 0.9f)
                return
            }

            if (state.stock.isEmpty()) {
                state.lastSaleTickMs = System.currentTimeMillis()
            }

            if (existing != null) {
                existing.amount += transferQty
            } else {
                state.stock.add(DealerStockSlot(isJar, strain, rarity, mixed, transferQty))
            }

            // Deduct from player's clicked slot
            if (clicked.amount <= transferQty) {
                event.view.bottomInventory.setItem(event.slot, null)
            } else {
                clicked.amount -= transferQty
            }

            savePlayerStates()
            playSound(player, "minecraft:entity.item.pickup", 1.25f)
            openManageMenu(player, def, state)
            return
        }

        // B. Clicked inside Dealer's top inventory
        if (event.clickedInventory != event.view.topInventory) return
        when (event.slot) {
            27 -> {
                // Collect Pending Cash!
                catchUpSales(def, state, System.currentTimeMillis())
                val payout = kotlin.math.floor(state.pendingCash)
                if (payout < 1.0) {
                    playSound(player, "minecraft:entity.villager.no", 1.0f)
                    return
                }
                state.pendingCash = (state.pendingCash - payout).coerceAtLeast(0.0)
                savePlayerStates()

                if (MoneyHook.isVaultConnected()) {
                    MoneyEffectManager.depositCashWithEffect(player, payout)
                } else {
                    MoneyEffectManager.triggerEffect(player, MoneySlot.CASH, payout)
                }
                DialogManager.refreshPlayerNow(player)
                playSound(player, "minecraft:entity.player.levelup", 1.45f)

                val payStr = MoneyHook.formatCurrency(payout, DialogConfig.moneyHud.currencySymbol, false)
                player.sendMessage(
                    Component.text("[${def.name}] ", def.accentColor, TextDecoration.BOLD)
                        .append(Component.text("Collected ", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                        .append(Component.text(payStr, GREEN, TextDecoration.BOLD))
                        .append(Component.text(" from street sales!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
                openManageMenu(player, def, state)
            }
            35 -> player.closeInventory()
            else -> {
                // Withdraw stocked item back into player's inventory
                val idx = holder.stockSlotMap[event.slot] ?: return
                val stocked = state.stock.getOrNull(idx) ?: return
                val withdrawQty = stocked.amount.coerceAtMost(64)
                val returned = if (stocked.isJar) {
                    FarmingItems.createJar(stocked.strain, stocked.rarity, withdrawQty, stocked.mixed)
                } else {
                    FarmingItems.createBaggie(stocked.strain, stocked.rarity, withdrawQty, stocked.mixed)
                }

                stocked.amount -= withdrawQty
                if (stocked.amount <= 0) {
                    state.stock.removeAt(idx)
                }
                val leftovers = player.inventory.addItem(returned)
                for (extra in leftovers.values) {
                    player.world.dropItemNaturally(player.location, extra)
                }
                savePlayerStates()
                playSound(player, "minecraft:entity.item.pickup", 0.95f)
                openManageMenu(player, def, state)
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onDealerMenuDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is DealerMenuHolder) {
            event.isCancelled = true
        }
    }

    private fun handleHireDealer(player: Player, def: DealerDefinition, state: PlayerDealerState) {
        if (state.hired) {
            openManageMenu(player, def, state)
            return
        }
        val reqRank = when (def.id) {
            "benji" -> com.northcity.dialog.progression.StreetRank.STREET_RAT_2
            "molly" -> com.northcity.dialog.progression.StreetRank.HOODLUM_1
            "brad" -> com.northcity.dialog.progression.StreetRank.HUSTLER_1
            "jane" -> com.northcity.dialog.progression.StreetRank.BAGMAN_1
            else -> null
        }
        if (reqRank != null && !com.northcity.dialog.progression.RankManager.meetsRank(player.uniqueId, reqRank)) {
            NpcVoiceManager.speak(player, NpcVoiceType.DEALER, def.name, player.location)
            player.sendMessage(
                Component.text("[${def.name}] ", RED, TextDecoration.BOLD)
                    .append(Component.text("Build your street reputation first! You need Rank ${reqRank.displayName} to hire me.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            return
        }
        val vaultOn = MoneyHook.isVaultConnected()
        if (def.signingFee > 0.0) {
            if (vaultOn) {
                if (!MoneyHook.hasEnough(player, def.signingFee)) {
                    val need = MoneyHook.formatCurrency(def.signingFee, DialogConfig.moneyHud.currencySymbol, false)
                    NpcVoiceManager.speak(player, NpcVoiceType.DEALER, def.name, player.location)
                    player.sendMessage(
                        Component.text("[${def.name}] ", RED, TextDecoration.BOLD)
                            .append(Component.text("You're short on cash, boss — come back when you have $need upfront.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                    )
                    playSound(player, "minecraft:entity.villager.no", 0.9f)
                    return
                }
                if (!MoneyEffectManager.withdrawCashWithEffect(player, def.signingFee)) return
                DialogManager.refreshPlayerNow(player)
            } else if (!DialogConfig.sales.allowFreeDealerHireWithoutVault) {
                player.sendMessage(Component.text("[Dealer] Vault economy is not connected on this server.", RED))
                return
            }
        }

        state.hired = true
        state.lastSaleTickMs = System.currentTimeMillis()
        savePlayerStates()
        NpcVoiceManager.speak(player, NpcVoiceType.DEALER, def.name, player.location)
        playSound(player, "minecraft:entity.player.levelup", 1.35f)
        player.sendMessage(
            Component.text("[${def.name}] ", def.accentColor, TextDecoration.BOLD)
                .append(Component.text("Pleasure doing business! Assign unlocked customers via your Phone, hand me up to 5 slots of Baggies/Jars, and meet me here to collect your cash.", GREEN).decoration(TextDecoration.BOLD, false))
        )
        openManageMenu(player, def, state)
    }

    private fun playSound(player: Player, id: String, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key(id), Sound.Source.MASTER, 0.7f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }

    // ==========================================================
    // 5. YAML Persistence (dealers.yml, player_dealers.yml, dealer_npcs.yml)
    // ==========================================================
    private fun loadDealers() {
        dealers.clear()
        if (!dealersFile.exists()) {
            dealersFile.parentFile?.mkdirs()
            dealersFile.writeText(DEFAULT_DEALERS_YML, Charsets.UTF_8)
        }
        val yaml = YamlConfiguration.loadConfiguration(dealersFile)
        val root = yaml.getConfigurationSection("dealers") ?: return
        for (id in root.getKeys(false)) {
            val s = root.getConfigurationSection(id) ?: continue
            val key = id.lowercase()
            val dName = s.getString("name") ?: key
            val dSub = s.getString("subtitle") ?: "Street Dealer"
            dealers[key] = DealerDefinition(
                id = key,
                name = dName,
                subtitle = dSub,
                introLine = s.getString("intro-line")
                    ?: "Yo, I'm $dName. Word on the street is you're moving real quality around North City.",
                pitchLine = s.getString("pitch-line")
                    ?: "My terms are simple: %fee% upfront signing fee and a %cut% cut on every sale. I carry 5 slots for up to 10 customers. Deal?",
                signingFee = s.getDouble("signing-fee", 500.0).coerceAtLeast(0.0),
                cutPercent = s.getDouble("cut-percent", 0.20).coerceIn(0.0, 0.75),
                maxSlots = 5,
                saleIntervalSeconds = s.getInt("sale-interval-seconds", 45).coerceIn(5, 600),
                accentColor = DialogConfig.parseHex(s.getString("accent-color"), 0x58C4F6),
                skin = s.getString("skin") ?: ""
            )
        }
    }

    private fun loadPlayerStates() {
        playerStates.clear()
        val yaml = SafeStorage.loadYaml(statesFile)
        val root = yaml.getConfigurationSection("states") ?: return
        for (safeKey in root.getKeys(false)) {
            val s = root.getConfigurationSection(safeKey) ?: continue
            val dealerId = s.getString("dealer-id")?.lowercase() ?: continue
            val playerUuid = runCatching { UUID.fromString(s.getString("player-uuid") ?: "") }.getOrNull() ?: continue
            val st = PlayerDealerState(
                dealerId = dealerId,
                playerUuid = playerUuid,
                hired = s.getBoolean("hired", false),
                pendingCash = s.getDouble("pending-cash", 0.0),
                totalUnitsSold = s.getInt("total-sold", 0),
                totalEarned = s.getDouble("total-earned", 0.0),
                lastSaleTickMs = s.getLong("last-sale-ms", System.currentTimeMillis())
            )
            for (raw in s.getMapList("stock")) {
                val strain = StrainType.parse(raw["strain"]?.toString()) ?: continue
                val rarity = ProductRarity.parse(raw["rarity"]?.toString())
                val isJar = (raw["jar"] as? Boolean) ?: false
                val mixed = (raw["mixed"] as? Boolean) ?: false
                val amt = (raw["amount"] as? Number)?.toInt() ?: 0
                if (amt > 0) {
                    st.stock.add(DealerStockSlot(isJar, strain, rarity, mixed, amt))
                }
            }
            st.assignedCustomers.addAll(s.getStringList("assigned-customers").map { it.lowercase() })
            playerStates[stateKey(dealerId, playerUuid)] = st
        }
    }

    fun savePlayerStates() {
        val yaml = YamlConfiguration()
        for ((k, st) in playerStates) {
            val safe = k.replace(":", "__")
            val p = "states.$safe"
            yaml.set("$p.dealer-id", st.dealerId)
            yaml.set("$p.player-uuid", st.playerUuid.toString())
            yaml.set("$p.hired", st.hired)
            yaml.set("$p.pending-cash", st.pendingCash)
            yaml.set("$p.total-sold", st.totalUnitsSold)
            yaml.set("$p.total-earned", st.totalEarned)
            yaml.set("$p.last-sale-ms", st.lastSaleTickMs)
            val stockList = st.stock.filter { it.amount > 0 }.map { slot ->
                mapOf(
                    "jar" to slot.isJar,
                    "strain" to slot.strain.id,
                    "rarity" to slot.rarity.id,
                    "mixed" to slot.mixed,
                    "amount" to slot.amount
                )
            }
            yaml.set("$p.stock", stockList)
            yaml.set("$p.assigned-customers", st.assignedCustomers.toList())
        }
        SafeStorage.saveYamlAsync(statesFile, yaml)
    }

    private fun loadSpawnedNpcs() {
        spawnedNpcs.clear()
        val yaml = SafeStorage.loadYaml(npcsFile)
        val root = yaml.getConfigurationSection("npcs") ?: return
        for (uidStr in root.getKeys(false)) {
            val uid = runCatching { UUID.fromString(uidStr) }.getOrNull() ?: continue
            val s = root.getConfigurationSection(uidStr) ?: continue
            val did = s.getString("dealer-id")?.lowercase() ?: continue
            val worldName = s.getString("world") ?: continue
            val fKey = s.getString("fancy-key") ?: "nc_dealer_${did}_${s.getDouble("x").toInt()}_${s.getDouble("z").toInt()}".replace("-", "n")
            spawnedNpcs[uid] = SpawnedDealerNpc(
                entityUuid = uid,
                fancyKey = fKey,
                dealerId = did,
                displayName = s.getString("name") ?: did,
                skin = s.getString("skin") ?: "",
                worldName = worldName,
                x = s.getDouble("x"),
                y = s.getDouble("y"),
                z = s.getDouble("z"),
                yaw = s.getDouble("yaw", 0.0).toFloat()
            )
        }
    }

    private fun saveSpawnedNpcs() {
        val yaml = YamlConfiguration()
        for ((uid, rec) in spawnedNpcs) {
            val p = "npcs.$uid"
            yaml.set("$p.fancy-key", rec.fancyKey)
            yaml.set("$p.dealer-id", rec.dealerId)
            yaml.set("$p.name", rec.displayName)
            yaml.set("$p.skin", rec.skin)
            yaml.set("$p.world", rec.worldName)
            yaml.set("$p.x", rec.x)
            yaml.set("$p.y", rec.y)
            yaml.set("$p.z", rec.z)
            yaml.set("$p.yaw", rec.yaw.toDouble())
        }
        SafeStorage.saveYamlAsync(npcsFile, yaml)
    }

    private val DEFAULT_DEALERS_YML = """
        # ====================================================================
        # North City Hireable Dealers (dealers.yml)
        # Per-player instanced stock & earnings with offline Timestamp Catch-Up!
        # Spawn a Dealer NPC: /ncdialog dealer spawn <benji|molly|brad|jane>
        # Open Dealer Menu:   /ncdialog dealer open <dealer_id> [player]
        # ====================================================================
        dealers:
          benji:
            name: "Benji Coleman"
            subtitle: "Motel District Dealer"
            intro-line: "Yo, I'm Benji Coleman. Albert Hoover told me you're cooking up top-shelf stuff by the motel strip."
            pitch-line: "Pay my %fee% signing fee and give me a %cut% cut per sale. I'll hold 5 slots and handle up to 10 unlocked customers for you. Deal?"
            signing-fee: 500
            cut-percent: 0.20
            max-slots: 5
            sale-interval-seconds: 45
            accent-color: "#58C4F6"
            profession: "NITWIT"

          molly:
            name: "Molly Presley"
            subtitle: "Westville Street Dealer"
            intro-line: "Hey, name's Molly Presley. Half of Westville is asking where your batches come from — I already know every buyer here."
            pitch-line: "I need %fee% upfront plus a %cut% cut on everything I move. Keep my 5 slots stocked and I'll handle up to 10 customers. You in?"
            signing-fee: 1000
            cut-percent: 0.20
            max-slots: 5
            sale-interval-seconds: 35
            accent-color: "#C87DFF"
            profession: "NITWIT"

          brad:
            name: "Brad Crosby"
            subtitle: "Downtown Volume Dealer"
            intro-line: "Brad Crosby. I've been watching your name climb downtown — big-money clients are tired of weak street product."
            pitch-line: "Here's the offer: %fee% signing fee and a %cut% cut. Give me 5 slots of Baggies or Jars and up to 10 buyers, and I'll move fast."
            signing-fee: 2000
            cut-percent: 0.20
            max-slots: 5
            sale-interval-seconds: 28
            accent-color: "#FCC860"
            profession: "NITWIT"

          jane:
            name: "Jane Lucero"
            subtitle: "Docks High-Speed Dealer"
            intro-line: "I'm Jane Lucero down at the Docks. My crew heard you're the sharpest supplier in North City — I move product faster than anyone."
            pitch-line: "%fee% upfront signing fee and %cut% of every sale. Stock my 5 slots, assign up to 10 unlocked clients, and meet me here for cash."
            signing-fee: 3000
            cut-percent: 0.20
            max-slots: 5
            sale-interval-seconds: 22
            accent-color: "#5BFF82"
            profession: "NITWIT"
    """.trimIndent() + "\n"
}
