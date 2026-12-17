package com.northcity.dialog.phone

import com.northcity.dialog.compat.FancyNpcsHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.npc.NpcLifeManager
import com.northcity.dialog.npc.NpcVoiceManager
import com.northcity.dialog.progression.RankManager
import com.northcity.dialog.progression.StreetRank
import com.northcity.dialog.quest.ObjectiveManager
import com.northcity.dialog.sales.DealerManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.DialogSession
import com.northcity.dialog.theme.FreezeMode
import com.northcity.dialog.util.SafeStorage
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.atan2
import kotlin.math.sqrt

data class DealerReferralRule(
    val dealerId: String,
    val connectorNpcIds: List<String>,
    val requiredTrust: Int,
    val requiredTrustedConnections: Int = 2,
    val requiredTotalDeals: Int = 3,
    val minRank: StreetRank = StreetRank.STREET_RAT_1,
    val praiseLine: String = "Hold up a second, %player_name%... I've gotta say, your product is the cleanest, most reliable stuff anyone's moved around here. Everybody is talking about your quality.",
    val recommendLine: String = "You're growing fast — too big to handle every single handoff yourself. I know a solid street dealer named %target_name% (%target_subtitle%). Go see them and tell them I recommended you!",
    val storyObjectiveId: String = "",
    val storyObjectiveLabel: String = "",
    val onUnlockCommands: List<String> = emptyList()
)

data class SupplierReferralRule(
    val supplierId: String,
    val connectorNpcIds: List<String>,
    val requiredTrust: Int,
    val requiredTrustedConnections: Int = 2,
    val requiredTotalDeals: Int = 5,
    val minRank: StreetRank = StreetRank.HOODLUM_1,
    val praiseLine: String = "Wait a second, %player_name%... I've been watching how consistent your batches are. You actually take this business seriously.",
    val recommendLine: String = "If you want to step up to higher-grade supplies, I'm giving you my supplier's private number: %target_name% (%target_subtitle%). Check your Messages — I'll pass your name along right now.",
    val storyObjectiveId: String = "",
    val storyObjectiveLabel: String = "",
    val onUnlockCommands: List<String> = emptyList()
)

data class ReferralProgress(
    val trustedCount: Int,
    val requiredTrustedCount: Int,
    val bestTrust: Int,
    val requiredTrust: Int,
    val completedDeals: Int,
    val requiredDeals: Int,
    val meetsRank: Boolean,
    val requiredRank: StreetRank
) {
    fun allConditionsMet(): Boolean =
        trustedCount >= requiredTrustedCount &&
            completedDeals >= requiredDeals &&
            meetsRank
}

object NpcNetworkManager {
    private val ACCENT = TextColor.color(0xFCC860)
    private val PURPLE = TextColor.color(0xC87DFF)

    private lateinit var plugin: Plugin
    private lateinit var saveFile: File
    private lateinit var rulesFile: File

    private val customerPrerequisites: Map<String, List<String>> = linkedMapOf(
        "janitor_hank" to emptyList(),
        "courier_devon" to emptyList(),
        "barista_chloe" to listOf("janitor_hank"),
        "chef_mateo" to listOf("janitor_hank"),
        "mech_victor" to listOf("courier_devon"),
        "dj_zara" to listOf("courier_devon"),
        "dr_nadia" to listOf("barista_chloe"),
        "banker_arthur" to listOf("barista_chloe"),
        "nurse_omar" to listOf("dr_nadia"),
        "lawyer_sofia" to listOf("chef_mateo", "banker_arthur"),
        "foreman_elena" to listOf("mech_victor", "chef_mateo"),
        "pawn_sal" to listOf("banker_arthur", "lawyer_sofia")
    )

    val dealerReferralRules = LinkedHashMap<String, DealerReferralRule>()
    val supplierReferralRules = LinkedHashMap<String, SupplierReferralRule>()

    private val unlockedDealersByPlayer = ConcurrentHashMap<UUID, MutableSet<String>>()
    private val unlockedSuppliersByPlayer = ConcurrentHashMap<UUID, MutableSet<String>>()
    private val completedDealsByPlayer = ConcurrentHashMap<UUID, Int>()

    fun load(plugin: Plugin) {
        this.plugin = plugin
        this.saveFile = File(plugin.dataFolder, "player_dealer_unlocks.yml")
        this.rulesFile = File(plugin.dataFolder, "referrals.yml")

        loadRules()

        unlockedDealersByPlayer.clear()
        unlockedSuppliersByPlayer.clear()
        completedDealsByPlayer.clear()

        val yaml = SafeStorage.loadYaml(saveFile)
        yaml.getConfigurationSection("players")?.let { root ->
            for (uuidStr in root.getKeys(false)) {
                val uid = runCatching { UUID.fromString(uuidStr) }.getOrNull() ?: continue
                val set = ConcurrentHashMap.newKeySet<String>()
                set.addAll(root.getStringList(uuidStr).map { it.lowercase() })
                unlockedDealersByPlayer[uid] = set
            }
        }
        yaml.getConfigurationSection("suppliers")?.let { supRoot ->
            for (uuidStr in supRoot.getKeys(false)) {
                val uid = runCatching { UUID.fromString(uuidStr) }.getOrNull() ?: continue
                val set = ConcurrentHashMap.newKeySet<String>()
                set.addAll(supRoot.getStringList(uuidStr).map { it.lowercase() })
                unlockedSuppliersByPlayer[uid] = set
            }
        }
        yaml.getConfigurationSection("deals")?.let { dealsRoot ->
            for (uuidStr in dealsRoot.getKeys(false)) {
                val uid = runCatching { UUID.fromString(uuidStr) }.getOrNull() ?: continue
                completedDealsByPlayer[uid] = dealsRoot.getInt(uuidStr, 0).coerceAtLeast(0)
            }
        }
    }

    private fun loadRules() {
        dealerReferralRules.clear()
        supplierReferralRules.clear()
        if (!rulesFile.exists()) {
            rulesFile.parentFile?.mkdirs()
            rulesFile.writeText(DEFAULT_REFERRALS_YML, Charsets.UTF_8)
        }
        val yaml = YamlConfiguration.loadConfiguration(rulesFile)

        val dSec = yaml.getConfigurationSection("dealers")
        if (dSec != null) {
            for (did in dSec.getKeys(false)) {
                val s = dSec.getConfigurationSection(did) ?: continue
                val key = did.lowercase()
                val conns = s.getStringList("connectors").map { it.lowercase() }
                dealerReferralRules[key] = DealerReferralRule(
                    dealerId = key,
                    connectorNpcIds = conns,
                    requiredTrust = s.getInt("required-trust", 20).coerceAtLeast(1),
                    requiredTrustedConnections = s.getInt("required-trusted-connections", 2).coerceIn(1, conns.size.coerceAtLeast(1)),
                    requiredTotalDeals = s.getInt("required-total-deals", 3).coerceAtLeast(0),
                    minRank = StreetRank.parse(s.getString("min-rank")) ?: StreetRank.STREET_RAT_1,
                    praiseLine = s.getString("praise-line") ?: "Hold up, %player_name%... Your product quality has been top notch lately.",
                    recommendLine = s.getString("recommend-line") ?: "I think you're ready for a dealer. Go meet %target_name% (%target_subtitle%) and tell them I sent you!",
                    storyObjectiveId = s.getString("story-objective-id") ?: "",
                    storyObjectiveLabel = s.getString("story-objective-label") ?: "",
                    onUnlockCommands = s.getStringList("on-unlock-commands")
                )
            }
        }

        val sSec = yaml.getConfigurationSection("suppliers")
        if (sSec != null) {
            for (sid in sSec.getKeys(false)) {
                val s = sSec.getConfigurationSection(sid) ?: continue
                val key = sid.lowercase()
                val conns = s.getStringList("connectors").map { it.lowercase() }
                supplierReferralRules[key] = SupplierReferralRule(
                    supplierId = key,
                    connectorNpcIds = conns,
                    requiredTrust = s.getInt("required-trust", 25).coerceAtLeast(1),
                    requiredTrustedConnections = s.getInt("required-trusted-connections", 2).coerceIn(1, conns.size.coerceAtLeast(1)),
                    requiredTotalDeals = s.getInt("required-total-deals", 5).coerceAtLeast(0),
                    minRank = StreetRank.parse(s.getString("min-rank")) ?: StreetRank.HOODLUM_1,
                    praiseLine = s.getString("praise-line") ?: "Wait a second, %player_name%... Your consistency really stands out in this city.",
                    recommendLine = s.getString("recommend-line") ?: "I'm sharing my supplier's contact with you: %target_name% (%target_subtitle%). Check your Messages!",
                    storyObjectiveId = s.getString("story-objective-id") ?: "",
                    storyObjectiveLabel = s.getString("story-objective-label") ?: "",
                    onUnlockCommands = s.getStringList("on-unlock-commands")
                )
            }
        }
    }

    fun save() {
        if (!::saveFile.isInitialized) return
        val yaml = YamlConfiguration()
        for ((uid, set) in unlockedDealersByPlayer) {
            yaml.set("players.$uid", set.sorted())
        }
        for ((uid, set) in unlockedSuppliersByPlayer) {
            yaml.set("suppliers.$uid", set.sorted())
        }
        for ((uid, deals) in completedDealsByPlayer) {
            if (deals > 0) yaml.set("deals.$uid", deals)
        }
        SafeStorage.saveYamlAsync(saveFile, yaml)
    }

    fun resetPlayer(uuid: UUID) {
        unlockedDealersByPlayer.remove(uuid)
        unlockedSuppliersByPlayer.remove(uuid)
        completedDealsByPlayer.remove(uuid)
        save()
    }

    fun getCompletedDeals(uuid: UUID): Int = completedDealsByPlayer[uuid] ?: 0

    fun recordCompletedDeal(uuid: UUID): Int {
        val next = (completedDealsByPlayer[uuid] ?: 0) + 1
        completedDealsByPlayer[uuid] = next
        save()
        return next
    }

    // ==========================================================
    // 1. Customer Mind-Map Connection Queries (Silent Unlock — Visible in Contacts App!)
    // ==========================================================
    fun getPrerequisites(customerId: String): List<String> =
        customerPrerequisites[customerId.lowercase()] ?: emptyList()

    fun canOfferSample(playerUuid: UUID, customerId: String): Boolean {
        val key = customerId.lowercase()
        if (CustomerOrderManager.isCustomerUnlocked(playerUuid, key)) return true
        val reqs = customerPrerequisites[key] ?: return true
        if (reqs.isEmpty()) return true
        return reqs.any { reqId -> CustomerOrderManager.isCustomerUnlocked(playerUuid, reqId) }
    }

    fun getMissingIntroducers(playerUuid: UUID, customerId: String): List<CustomerProfile> {
        val reqs = customerPrerequisites[customerId.lowercase()] ?: return emptyList()
        if (reqs.isEmpty()) return emptyList()
        return reqs.mapNotNull { CustomerOrderManager.getCustomer(it) }
    }

    fun getIntroducedCustomers(customerId: String): List<CustomerProfile> {
        val key = customerId.lowercase()
        return customerPrerequisites.entries
            .filter { (_, reqs) -> key in reqs }
            .mapNotNull { (downstreamId, _) -> CustomerOrderManager.getCustomer(downstreamId) }
    }

    fun getDealerReferralsForNpc(npcId: String): List<DealerReferralRule> {
        val key = npcId.lowercase()
        return dealerReferralRules.values.filter { key in it.connectorNpcIds }
    }

    fun getSupplierReferralsForNpc(npcId: String): List<SupplierReferralRule> {
        val key = npcId.lowercase()
        return supplierReferralRules.values.filter { key in it.connectorNpcIds }
    }

    // ==========================================================
    // 2. Multi-Condition Evaluation for Dealers & Suppliers
    // ==========================================================
    fun isDealerUnlocked(playerUuid: UUID, dealerId: String): Boolean {
        val key = dealerId.lowercase()
        if (key !in dealerReferralRules) return true
        if (DealerManager.getOrCreateState(key, playerUuid).hired) return true
        return unlockedDealersByPlayer[playerUuid]?.contains(key) == true
    }

    fun unlockDealer(playerUuid: UUID, dealerId: String): Boolean {
        val key = dealerId.lowercase()
        val set = unlockedDealersByPlayer.computeIfAbsent(playerUuid) { ConcurrentHashMap.newKeySet() }
        val added = set.add(key)
        if (added) save()
        return added
    }

    fun unlockAllDealers(playerUuid: UUID): Int {
        val set = unlockedDealersByPlayer.computeIfAbsent(playerUuid) { ConcurrentHashMap.newKeySet() }
        var count = 0
        for (did in DealerManager.dealerIds()) {
            if (set.add(did.lowercase())) count++
        }
        if (count > 0) save()
        return count
    }

    fun getDealerRule(dealerId: String): DealerReferralRule? =
        dealerReferralRules[dealerId.lowercase()]

    fun evaluateDealerProgress(playerUuid: UUID, dealerId: String): ReferralProgress {
        val rule = dealerReferralRules[dealerId.lowercase()]
            ?: return ReferralProgress(1, 1, 100, 1, 1, 0, true, StreetRank.STREET_RAT_1)
        val trustedCount = rule.connectorNpcIds.count { NpcLifeManager.getTrust(playerUuid, it) >= rule.requiredTrust }
        val bestTrust = rule.connectorNpcIds.maxOfOrNull { NpcLifeManager.getTrust(playerUuid, it) } ?: 0
        val deals = getCompletedDeals(playerUuid)
        val meetsRank = RankManager.meetsRank(playerUuid, rule.minRank)
        return ReferralProgress(
            trustedCount = trustedCount,
            requiredTrustedCount = rule.requiredTrustedConnections,
            bestTrust = bestTrust.coerceAtLeast(0),
            requiredTrust = rule.requiredTrust,
            completedDeals = deals,
            requiredDeals = rule.requiredTotalDeals,
            meetsRank = meetsRank,
            requiredRank = rule.minRank
        )
    }

    fun getBestTrustProgressForDealer(playerUuid: UUID, dealerId: String): Pair<Int, Int> {
        val p = evaluateDealerProgress(playerUuid, dealerId)
        return p.bestTrust to p.requiredTrust
    }

    fun isSupplierUnlocked(playerUuid: UUID, supplierId: String): Boolean {
        val key = supplierId.lowercase()
        if (key !in supplierReferralRules) return true
        if (SupplierManager.getTrust(playerUuid, key) > 0) return true
        return unlockedSuppliersByPlayer[playerUuid]?.contains(key) == true
    }

    fun unlockSupplier(playerUuid: UUID, supplierId: String): Boolean {
        val key = supplierId.lowercase()
        val set = unlockedSuppliersByPlayer.computeIfAbsent(playerUuid) { ConcurrentHashMap.newKeySet() }
        val added = set.add(key)
        if (added) save()
        return added
    }

    fun unlockAllSuppliers(playerUuid: UUID): Int {
        val set = unlockedSuppliersByPlayer.computeIfAbsent(playerUuid) { ConcurrentHashMap.newKeySet() }
        var count = 0
        for (sid in SupplierManager.supplierIds()) {
            if (set.add(sid.lowercase())) count++
        }
        if (count > 0) save()
        return count
    }

    fun getSupplierRule(supplierId: String): SupplierReferralRule? =
        supplierReferralRules[supplierId.lowercase()]

    fun evaluateSupplierProgress(playerUuid: UUID, supplierId: String): ReferralProgress {
        val rule = supplierReferralRules[supplierId.lowercase()]
            ?: return ReferralProgress(1, 1, 100, 1, 1, 0, true, StreetRank.STREET_RAT_1)
        val trustedCount = rule.connectorNpcIds.count { NpcLifeManager.getTrust(playerUuid, it) >= rule.requiredTrust }
        val bestTrust = rule.connectorNpcIds.maxOfOrNull { NpcLifeManager.getTrust(playerUuid, it) } ?: 0
        val deals = getCompletedDeals(playerUuid)
        val meetsRank = RankManager.meetsRank(playerUuid, rule.minRank)
        return ReferralProgress(
            trustedCount = trustedCount,
            requiredTrustedCount = rule.requiredTrustedConnections,
            bestTrust = bestTrust.coerceAtLeast(0),
            requiredTrust = rule.requiredTrust,
            completedDeals = deals,
            requiredDeals = rule.requiredTotalDeals,
            meetsRank = meetsRank,
            requiredRank = rule.minRank
        )
    }

    fun getBestTrustProgressForSupplier(playerUuid: UUID, supplierId: String): Pair<Int, Int> {
        val p = evaluateSupplierProgress(playerUuid, supplierId)
        return p.bestTrust to p.requiredTrust
    }

    // ==========================================================
    // 3. In-Person Cinematic 2-Page Referral Dialog (Right After Order/Deal Handoff!)
    // ==========================================================
    fun checkAndTriggerInPersonReferral(
        player: Player,
        speakerNpcId: String,
        speakerName: String,
        npcLocation: Location,
        onFinished: () -> Unit = {}
    ): Boolean {
        val key = speakerNpcId.lowercase()
        val uuid = player.uniqueId

        // Priority 1: Dealers linked to this NPC whose ALL conditions are met!
        for (rule in getDealerReferralsForNpc(key)) {
            if (isDealerUnlocked(uuid, rule.dealerId)) continue
            val prog = evaluateDealerProgress(uuid, rule.dealerId)
            if (!prog.allConditionsMet()) continue
            val dealerDef = DealerManager.getDealer(rule.dealerId) ?: continue

            scheduleDealerReferralDialog(player, key, speakerName, npcLocation, rule, dealerDef.name, dealerDef.subtitle, dealerDef.accentColor, onFinished)
            return true
        }

        // Priority 2: Suppliers linked to this NPC whose ALL conditions are met!
        for (rule in getSupplierReferralsForNpc(key)) {
            if (isSupplierUnlocked(uuid, rule.supplierId)) continue
            val prog = evaluateSupplierProgress(uuid, rule.supplierId)
            if (!prog.allConditionsMet()) continue
            val supDef = SupplierManager.getSupplier(rule.supplierId) ?: continue

            scheduleSupplierReferralDialog(player, key, speakerName, npcLocation, rule, supDef.name, supDef.subtitle, supDef.accentColor, onFinished)
            return true
        }

        return false
    }

    fun previewDealerReferralDialog(player: Player, dealerId: String): Boolean {
        val rule = getDealerRule(dealerId) ?: return false
        val def = DealerManager.getDealer(dealerId) ?: return false
        val firstNpcId = rule.connectorNpcIds.firstOrNull() ?: "janitor_hank"
        val npcName = CustomerOrderManager.getCustomer(firstNpcId)?.name ?: firstNpcId
        val fakeNpcLoc = player.location.clone().add(player.location.direction.clone().setY(0.0).normalize().multiply(2.2))
        scheduleDealerReferralDialog(player, firstNpcId, npcName, fakeNpcLoc, rule, def.name, def.subtitle, def.accentColor) {}
        return true
    }

    fun previewSupplierReferralDialog(player: Player, supplierId: String): Boolean {
        val rule = getSupplierRule(supplierId) ?: return false
        val def = SupplierManager.getSupplier(supplierId) ?: return false
        val firstNpcId = rule.connectorNpcIds.firstOrNull() ?: "dr_nadia"
        val npcName = CustomerOrderManager.getCustomer(firstNpcId)?.name ?: firstNpcId
        val fakeNpcLoc = player.location.clone().add(player.location.direction.clone().setY(0.0).normalize().multiply(2.2))
        scheduleSupplierReferralDialog(player, firstNpcId, npcName, fakeNpcLoc, rule, def.name, def.subtitle, def.accentColor) {}
        return true
    }

    private fun scheduleDealerReferralDialog(
        player: Player,
        speakerNpcId: String,
        speakerName: String,
        npcLocation: Location,
        rule: DealerReferralRule,
        dealerName: String,
        dealerSubtitle: String,
        dealerColor: TextColor,
        onFinished: () -> Unit
    ) {
        if (!::plugin.isInitialized) {
            onFinished()
            return
        }
        val lockedOrigin = npcLocation.clone()
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            if (!player.isOnline) {
                onFinished()
                return@Runnable
            }
            faceEachOther(player, speakerNpcId, lockedOrigin)

            val theme = DialogConfig.themeForSpeaker(speakerName).copy(freezeMode = FreezeMode.POSITION)
            val voiceType = NpcVoiceManager.voiceForJob("citizen", speakerName)
            val praise = formatLine(rule.praiseLine, player.name, dealerName, dealerSubtitle)
            val pitch = formatLine(rule.recommendLine, player.name, dealerName, dealerSubtitle)

            var finalized = false
            fun finalizeUnlock(startGps: Boolean) {
                if (finalized) return
                finalized = true
                unlockDealer(player.uniqueId, rule.dealerId)
                runStoryHooks(player, "referral_${rule.dealerId}", rule.storyObjectiveId, rule.storyObjectiveLabel, rule.onUnlockCommands)
                playUnlockChime(player)
                player.sendMessage(
                    Component.text("[Dealer Unlocked!] ", PURPLE, TextDecoration.BOLD)
                        .append(Component.text("$speakerName recommended you to ", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                        .append(Component.text(dealerName, dealerColor, TextDecoration.BOLD))
                        .append(Component.text("! You can now hire them as a Dealer.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
                if (startGps) {
                    val spawned = DealerManager.allSpawnedNpcs().firstOrNull { it.dealerId.equals(rule.dealerId, true) }
                    spawned?.toLocation()?.let { loc ->
                        AerialMapManager.startNavigationTo(player, loc, dealerName)
                    }
                }
                onFinished()
            }

            fun openPage2() {
                if (!player.isOnline) {
                    finalizeUnlock(false)
                    return
                }
                faceEachOther(player, speakerNpcId, lockedOrigin)
                NpcVoiceManager.speak(player, voiceType, speakerName, lockedOrigin)
                val page2 = DialogSession(
                    player = player,
                    theme = theme,
                    rawSpeakerName = speakerName,
                    rawText = pitch,
                    rawOptions = listOf(
                        "I'll go meet $dealerName (Start GPS)",
                        "Thanks, I'll check them out later (Leave)"
                    ),
                    origin = player.location.clone(),
                    onSelectOption = { idx -> finalizeUnlock(startGps = (idx == 0)) },
                    onAdvance = { finalizeUnlock(startGps = false) },
                    onCancel = { finalizeUnlock(startGps = false) }
                )
                DialogManager.start(page2)
            }

            NpcVoiceManager.speak(player, voiceType, speakerName, lockedOrigin)
            val page1 = DialogSession(
                player = player,
                theme = theme,
                rawSpeakerName = speakerName,
                rawText = praise,
                rawOptions = emptyList(),
                origin = player.location.clone(),
                onSelectOption = {},
                onAdvance = { openPage2() },
                onCancel = { finalizeUnlock(startGps = false) }
            )
            DialogManager.start(page1)
        }, 6L)
    }

    private fun scheduleSupplierReferralDialog(
        player: Player,
        speakerNpcId: String,
        speakerName: String,
        npcLocation: Location,
        rule: SupplierReferralRule,
        supName: String,
        supSubtitle: String,
        supColor: TextColor,
        onFinished: () -> Unit
    ) {
        if (!::plugin.isInitialized) {
            onFinished()
            return
        }
        val lockedOrigin = npcLocation.clone()
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            if (!player.isOnline) {
                onFinished()
                return@Runnable
            }
            faceEachOther(player, speakerNpcId, lockedOrigin)

            val theme = DialogConfig.themeForSpeaker(speakerName).copy(freezeMode = FreezeMode.POSITION)
            val voiceType = NpcVoiceManager.voiceForJob("citizen", speakerName)
            val praise = formatLine(rule.praiseLine, player.name, supName, supSubtitle)
            val pitch = formatLine(rule.recommendLine, player.name, supName, supSubtitle)

            var finalized = false
            fun finalizeUnlock(openSms: Boolean) {
                if (finalized) return
                finalized = true
                unlockSupplier(player.uniqueId, rule.supplierId)
                PhoneNotificationManager.pushNotification(
                    playerUuid = player.uniqueId,
                    kind = NotificationKind.INFO,
                    sender = supName,
                    title = "New Supplier Contact",
                    body = "Heard good things about you from $speakerName. Message me here anytime to order $supSubtitle supplies delivered to a dead-drop stash.",
                    refId = "supplier_welcome:${rule.supplierId}",
                    contactIdOverride = "supplier:${rule.supplierId}"
                )
                runStoryHooks(player, "referral_${rule.supplierId}", rule.storyObjectiveId, rule.storyObjectiveLabel, rule.onUnlockCommands)
                playUnlockChime(player)
                player.sendMessage(
                    Component.text("[Supplier Unlocked!] ", ACCENT, TextDecoration.BOLD)
                        .append(Component.text("$speakerName shared ", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                        .append(Component.text(supName, supColor, TextDecoration.BOLD))
                        .append(Component.text("'s contact in your Messages app!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
                if (openSms) {
                    Bukkit.getScheduler().runTaskLater(plugin, Runnable {
                        if (player.isOnline) PhoneManager.openChatThread(player, "supplier:${rule.supplierId}")
                    }, 3L)
                }
                onFinished()
            }

            fun openPage2() {
                if (!player.isOnline) {
                    finalizeUnlock(false)
                    return
                }
                faceEachOther(player, speakerNpcId, lockedOrigin)
                NpcVoiceManager.speak(player, voiceType, speakerName, lockedOrigin)
                val page2 = DialogSession(
                    player = player,
                    theme = theme,
                    rawSpeakerName = speakerName,
                    rawText = pitch,
                    rawOptions = listOf(
                        "Save $supName's number (Open SMS)",
                        "Thanks, I'll text them later (Leave)"
                    ),
                    origin = player.location.clone(),
                    onSelectOption = { idx -> finalizeUnlock(openSms = (idx == 0)) },
                    onAdvance = { finalizeUnlock(openSms = false) },
                    onCancel = { finalizeUnlock(openSms = false) }
                )
                DialogManager.start(page2)
            }

            NpcVoiceManager.speak(player, voiceType, speakerName, lockedOrigin)
            val page1 = DialogSession(
                player = player,
                theme = theme,
                rawSpeakerName = speakerName,
                rawText = praise,
                rawOptions = emptyList(),
                origin = player.location.clone(),
                onSelectOption = {},
                onAdvance = { openPage2() },
                onCancel = { finalizeUnlock(openSms = false) }
            )
            DialogManager.start(page1)
        }, 6L)
    }

    private fun faceEachOther(player: Player, npcId: String, npcLoc: Location) {
        if (player.world == npcLoc.world) {
            val pEye = player.eyeLocation
            val nEye = npcLoc.clone().add(0.0, 1.62, 0.0)
            val dx = nEye.x - pEye.x
            val dy = nEye.y - pEye.y
            val dz = nEye.z - pEye.z
            val horiz = sqrt(dx * dx + dz * dz).coerceAtLeast(0.001)
            val yaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
            val pitch = (-Math.toDegrees(atan2(dy, horiz))).toFloat().coerceIn(-45f, 45f)
            val lookLoc = player.location.clone()
            lookLoc.yaw = yaw
            lookLoc.pitch = pitch
            player.teleport(lookLoc)
        }
        FancyNpcsHook.faceTowards("nc_life_${npcId.lowercase()}", player.location)
    }

    private fun runStoryHooks(
        player: Player,
        defaultObjId: String,
        storyObjId: String,
        storyObjLabel: String,
        commands: List<String>
    ) {
        ObjectiveManager.progressObjective(player, defaultObjId, 1)
        if (storyObjId.isNotBlank() && storyObjLabel.isNotBlank() && ObjectiveManager.getQuest(player.uniqueId) != null) {
            ObjectiveManager.addObjective(player, storyObjId, storyObjLabel, 1)
        }
        for (raw in commands) {
            val cmd = raw.trim().removePrefix("/")
                .replace("%player_name%", player.name)
                .replace("%player_uuid%", player.uniqueId.toString())
            if (cmd.isNotEmpty()) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd)
            }
        }
    }

    private fun formatLine(template: String, playerName: String, targetName: String, targetSubtitle: String): String =
        template
            .replace("%player_name%", playerName)
            .replace("%target_name%", targetName)
            .replace("%target_subtitle%", targetSubtitle)

    private fun playUnlockChime(player: Player) {
        runCatching {
            val s = Sound.sound(Key.key("minecraft:ui.toast.challenge_complete"), Sound.Source.MASTER, 0.65f, 1.25f)
            player.playSound(s, Sound.Emitter.self())
        }
    }

    private val DEFAULT_REFERRALS_YML = """
        # ====================================================================
        # North City — In-Person Dealer & Supplier Referral Rules (referrals.yml)
        # Triggers a 2-page camera-facing Dialog right after handing over an order/deal
        # once ALL required conditions below are met! (Story-ready for quest hooks)
        # ====================================================================
        dealers:
          benji:
            connectors: ["janitor_hank", "courier_devon", "pawn_sal"]
            required-trust: 20
            required-trusted-connections: 2
            required-total-deals: 3
            min-rank: "STREET_RAT_1"
            praise-line: "Hold on a second, %player_name%... I've gotta be honest — your OG Kush is the cleanest product anyone's moved in Rustside. Everybody I know is talking about your quality."
            recommend-line: "You're growing too fast to run every single baggie yourself. I suggest you go talk to %target_name% (%target_subtitle%) — tell them I recommended you and they'll work as your Dealer!"
            story-objective-id: "hire_benji"
            story-objective-label: "Hire Benji Coleman"
            on-unlock-commands: []
          molly:
            connectors: ["mech_victor", "foreman_elena"]
            required-trust: 30
            required-trusted-connections: 2
            required-total-deals: 6
            min-rank: "HOODLUM_1"
            praise-line: "Hey %player_name%, hold up — your consistency and quality are miles ahead of the amateurs around here. My whole crew respects your work."
            recommend-line: "If you want serious distribution, look up %target_name% (%target_subtitle%). Drop my name and they'll run product for you."
            story-objective-id: "hire_molly"
            story-objective-label: "Hire Molly Presley"
            on-unlock-commands: []
          brad:
            connectors: ["banker_arthur", "lawyer_sofia"]
            required-trust: 40
            required-trusted-connections: 2
            required-total-deals: 10
            min-rank: "PEDDLER_1"
            praise-line: "One moment, %player_name%. Discretion and top-tier product are rare in this city — you've proved you can deliver both."
            recommend-line: "I know someone who handles wealthier clientele: %target_name% (%target_subtitle%). Mention my name and they'll join your network."
            story-objective-id: "hire_brad"
            story-objective-label: "Hire Brad Crosby"
            on-unlock-commands: []
          jane:
            connectors: ["dj_zara", "pawn_sal"]
            required-trust: 50
            required-trusted-connections: 2
            required-total-deals: 14
            min-rank: "HUSTLER_1"
            praise-line: "Yo %player_name%, wait up! Everyone on the night scene is obsessed with your stuff — you've built a serious reputation."
            recommend-line: "You need someone who owns the big blocks: %target_name% (%target_subtitle%). Tell them I vouched for you!"
            story-objective-id: "hire_jane"
            story-objective-label: "Hire Jane Lucero"
            on-unlock-commands: []

        suppliers:
          shirley:
            connectors: ["dr_nadia", "nurse_omar"]
            required-trust: 25
            required-trusted-connections: 2
            required-total-deals: 5
            min-rank: "HOODLUM_1"
            praise-line: "Wait a second, %player_name%... You've been reliable every single time we've met, and your product is way cleaner than street junk."
            recommend-line: "If you're ready to expand beyond basic herbs, I'm giving you %target_name%'s private number (%target_subtitle%). Check your Messages — I'm texting them your name right now."
            story-objective-id: "contact_shirley"
            story-objective-label: "Message Shirley Watts"
            on-unlock-commands: []
          salvador:
            connectors: ["pawn_sal", "foreman_elena"]
            required-trust: 40
            required-trusted-connections: 2
            required-total-deals: 10
            min-rank: "PEDDLER_1"
            praise-line: "Hold on, %player_name% — I deal with a lot of hustlers, and almost none of them keep quality this high week after week."
            recommend-line: "You've earned access to the top shelf. I'm connecting you with %target_name% (%target_subtitle%) — check your Messages for their private line."
            story-objective-id: "contact_salvador"
            story-objective-label: "Message Salvador Moreno"
            on-unlock-commands: []
    """.trimIndent() + "\n"
}
