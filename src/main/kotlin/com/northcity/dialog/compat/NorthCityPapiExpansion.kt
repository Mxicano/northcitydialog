package com.northcity.dialog.compat

import com.northcity.dialog.phone.DayPeriod
import com.northcity.dialog.phone.PhoneNotificationManager
import com.northcity.dialog.phone.PlayerTimeManager
import com.northcity.dialog.phone.SupplierManager
import com.northcity.dialog.quest.ObjectiveManager
import com.northcity.dialog.sales.DealerManager
import me.clip.placeholderapi.expansion.PlaceholderExpansion
import org.bukkit.OfflinePlayer
import org.bukkit.plugin.Plugin

class NorthCityPapiExpansion(private val plugin: Plugin) : PlaceholderExpansion() {

    override fun getIdentifier(): String = "northcity"

    override fun getAuthor(): String = "NorthCity"

    override fun getVersion(): String = "5.1.0"

    override fun persist(): Boolean = true

    override fun onRequest(offlinePlayer: OfflinePlayer?, params: String): String? {
        val key = params.lowercase()
        val player = offlinePlayer?.player
        val uuid = offlinePlayer?.uniqueId

        val world = player?.world ?: org.bukkit.Bukkit.getWorlds().firstOrNull()
        when (key) {
            "time" -> return if (uuid != null) PlayerTimeManager.formatClock24(uuid) else (world?.let { DayPeriod.formatClock24(it.time) } ?: "07:00")
            "time_12h" -> return if (uuid != null) PlayerTimeManager.formatClock12(uuid) else (world?.let { DayPeriod.formatClock12(it.time) } ?: "07:00 AM")
            "day" -> return if (uuid != null) PlayerTimeManager.getDay(uuid).toString() else (world?.let { (it.fullTime / 24_000L + 1L).toString() } ?: "1")
            "day_time" -> return if (uuid != null) PlayerTimeManager.formatDayAndTime(uuid) else "D1 07:00"
            "period" -> return if (uuid != null) PlayerTimeManager.getPeriod(uuid).displayName else (world?.let { DayPeriod.current(it.time).displayName } ?: "Morning")
            "period_id" -> return if (uuid != null) PlayerTimeManager.getPeriod(uuid).id else (world?.let { DayPeriod.current(it.time).id } ?: "morning")
            "time_frozen" -> return if (uuid != null) PlayerTimeManager.isFrozenForApartment(uuid).toString() else "false"
            "needs_sleep" -> return if (uuid != null) PlayerTimeManager.needsSleep(uuid).toString() else "false"
            "apartment_bought" -> return if (uuid != null) PlayerTimeManager.hasBoughtApartment(uuid).toString() else "false"
            "wg_region" -> return if (player != null) WorldGuardHook.primaryRegionName(player.location) else "Wilderness"
        }

        if (uuid == null) return ""

        val quest = ObjectiveManager.getQuest(uuid)
        when (key) {
            "quest_title" -> return quest?.title ?: "None"
            "quest_active" -> return (quest != null).toString()
            "quest_completed" -> return (quest != null && quest.objectives.isNotEmpty() && quest.objectives.all { it.completed }).toString()
            "quest_done_count" -> return (quest?.objectives?.count { it.completed } ?: 0).toString()
            "quest_total_count" -> return (quest?.objectives?.size ?: 0).toString()
            "quest_progress" -> return if (quest == null) "0/0" else "${quest.objectives.count { it.completed }}/${quest.objectives.size}"
            "quest_obj_1" -> return quest?.objectives?.getOrNull(0)?.displayLine() ?: ""
            "quest_obj_2" -> return quest?.objectives?.getOrNull(1)?.displayLine() ?: ""
            "quest_obj_3" -> return quest?.objectives?.getOrNull(2)?.displayLine() ?: ""
            "unread", "phone_unread" -> return PhoneNotificationManager.unreadCount(uuid).toString()
            "dealer_cash" -> return DealerManager.totalPendingCash(uuid).toLong().toString()
            "dealer_hired_count" -> return DealerManager.hiredCount(uuid).toString()
            "rank" -> return com.northcity.dialog.progression.RankManager.getRank(uuid).displayName
            "rank_id" -> return com.northcity.dialog.progression.RankManager.getRank(uuid).id
            "xp" -> return com.northcity.dialog.progression.RankManager.getXp(uuid).toString()
            "xp_next" -> return com.northcity.dialog.progression.RankManager.getXpToNext(uuid).toString()
            "xp_progress" -> return "${com.northcity.dialog.progression.RankManager.getProgressPercent(uuid)}%"
            "bank" -> return com.northcity.dialog.economy.BankManager.getBankBalance(uuid).toLong().toString()
            "atm_remaining" -> return com.northcity.dialog.economy.BankManager.getWeeklyDepositRemaining(uuid).toLong().toString()
            "intro_done" -> return com.northcity.dialog.progression.RankManager.isIntroCompleted(uuid).toString()
            "is_new_player" -> return (!com.northcity.dialog.progression.RankManager.isIntroCompleted(uuid)).toString()
            "backpack_slots" -> return com.northcity.dialog.gameplay.InventoryLockManager.getUnlockedExtraSlots(uuid).toString()
        }

        if (key.startsWith("quest_done_")) {
            val objId = key.removePrefix("quest_done_")
            val done = quest?.objectives?.firstOrNull { it.id.equals(objId, ignoreCase = true) }?.completed == true
            return done.toString()
        }
        if (key.startsWith("quest_has_")) {
            val objId = key.removePrefix("quest_has_")
            val has = quest?.objectives?.any { it.id.equals(objId, ignoreCase = true) } == true
            return has.toString()
        }
        if (key.startsWith("supplier_trust_")) {
            val supId = key.removePrefix("supplier_trust_")
            return SupplierManager.getTrust(uuid, supId).toString()
        }
        if (key.startsWith("supplier_debt_")) {
            val supId = key.removePrefix("supplier_debt_")
            return com.northcity.dialog.phone.SupplierPaymentStashManager.getDebt(uuid, supId).toLong().toString()
        }
        if (key.startsWith("supplier_credit_")) {
            val supId = key.removePrefix("supplier_credit_")
            return com.northcity.dialog.phone.SupplierPaymentStashManager.getRemainingCredit(uuid, supId).toLong().toString()
        }

        return null
    }

    companion object {
        fun tryRegister(plugin: Plugin): Boolean {
            if (org.bukkit.Bukkit.getPluginManager().getPlugin("PlaceholderAPI") == null) return false
            return runCatching {
                NorthCityPapiExpansion(plugin).register()
            }.getOrDefault(false)
        }
    }
}
