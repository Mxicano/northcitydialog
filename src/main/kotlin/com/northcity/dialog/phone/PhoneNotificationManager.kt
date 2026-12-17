package com.northcity.dialog.phone

import com.northcity.dialog.sales.DealerManager
import com.northcity.dialog.util.SafeStorage
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.Plugin
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class SmsContactThread(
    val contactId: String,         // e.g. "supplier:albert", "customer:dr_nadia", "dealer:benji", "system"
    val displayName: String,
    val latestMessage: PhoneNotification?,
    val messages: List<PhoneNotification>,
    val unreadCount: Int,
    val isPinnedSupplier: Boolean = false
) {
    fun latestTimestampMs(): Long = latestMessage?.createdAtMs ?: 0L
}

object PhoneNotificationManager {
    private const val MAX_MESSAGES_PER_THREAD = 10
    private const val MAX_TOTAL_PER_PLAYER = 80
    private val inboxes = ConcurrentHashMap<UUID, MutableList<PhoneNotification>>()
    private val notifContactMap = ConcurrentHashMap<String, String>() // notifId -> contactId
    private lateinit var saveFile: File

    fun load(plugin: Plugin) {
        saveFile = File(plugin.dataFolder, "phone_notifications.yml")
        inboxes.clear()
        notifContactMap.clear()
        val yaml = SafeStorage.loadYaml(saveFile)
        val root = yaml.getConfigurationSection("players") ?: return
        for (uuidStr in root.getKeys(false)) {
            val uuid = runCatching { UUID.fromString(uuidStr) }.getOrNull() ?: continue
            val list = mutableListOf<PhoneNotification>()
            for (raw in root.getMapList(uuidStr)) {
                val id = raw["id"]?.toString() ?: continue
                val kindStr = raw["kind"]?.toString() ?: "INFO"
                val kind = NotificationKind.entries.firstOrNull { it.name.equals(kindStr, ignoreCase = true) } ?: NotificationKind.INFO
                val sender = raw["sender"]?.toString() ?: "North City"
                val savedContact = raw["contact"]?.toString()
                val contactId = savedContact?.takeIf { it.isNotBlank() } ?: resolveContactId(sender, kind, raw["ref"]?.toString())
                notifContactMap[id] = contactId
                list.add(
                    PhoneNotification(
                        id = id,
                        kind = kind,
                        sender = sender,
                        title = raw["title"]?.toString() ?: "Message",
                        body = raw["body"]?.toString() ?: "",
                        createdAtMs = (raw["time"] as? Number)?.toLong() ?: System.currentTimeMillis(),
                        read = (raw["read"] as? Boolean) ?: false,
                        refId = raw["ref"]?.toString()
                    )
                )
            }
            inboxes[uuid] = list
        }
    }

    fun save() {
        if (!::saveFile.isInitialized) return
        val yaml = YamlConfiguration()
        for ((uuid, list) in inboxes) {
            val serialized = list.take(MAX_TOTAL_PER_PLAYER).map { n ->
                val map = mutableMapOf<String, Any>(
                    "id" to n.id,
                    "kind" to n.kind.name,
                    "sender" to n.sender,
                    "contact" to (notifContactMap[n.id] ?: resolveContactId(n.sender, n.kind, n.refId)),
                    "title" to n.title,
                    "body" to n.body,
                    "time" to n.createdAtMs,
                    "read" to n.read
                )
                if (n.refId != null) map["ref"] = n.refId
                map
            }
            yaml.set("players.$uuid", serialized)
        }
        SafeStorage.saveYamlAsync(saveFile, yaml)
    }

    fun resolveContactId(senderName: String, kind: NotificationKind, refId: String?): String {
        val norm = senderName.trim().lowercase()
        // 1. Match Suppliers (Albert, Shirley, Salvador)
        for (sup in SupplierManager.allSuppliers()) {
            if (sup.id.equals(norm, true) || sup.name.equals(norm, true) || norm.contains(sup.id)) {
                return "supplier:${sup.id}"
            }
        }
        // 2. Match Customers
        for (cust in CustomerOrderManager.allCustomers()) {
            if (cust.id.equals(norm, true) || cust.name.equals(norm, true)) {
                return "customer:${cust.id}"
            }
        }
        // 3. Match Dealers
        for (did in DealerManager.dealerIds()) {
            val d = DealerManager.getDealer(did) ?: continue
            if (d.id.equals(norm, true) || d.name.equals(norm, true)) {
                return "dealer:${d.id}"
            }
        }
        // 4. Fallback slug
        if (norm.contains("north city") || norm.contains("system") || norm.contains("police") || norm.contains("bank")) {
            return "system"
        }
        val slug = norm.replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "system" }
        return "npc:$slug"
    }

    fun getContactIdOf(notif: PhoneNotification): String =
        notifContactMap[notif.id] ?: resolveContactId(notif.sender, notif.kind, notif.refId)

    fun getAll(uuid: UUID): List<PhoneNotification> =
        inboxes[uuid]?.toList() ?: emptyList()

    /**
     * Returns DEDUPLICATED SMS Contact Threads (EXACTLY ONE ENTRY PER NPC — NEVER DUPLICATED!).
     * - Always includes the 3 Suppliers (`Albert Hoover`, `Shirley Watts`, `Salvador Moreno`) so players
     *   message Suppliers directly inside the SMS app (no separate Suppliers app needed!).
     * - Sorts active conversations with unread/most recent messages to the top!
     */
    fun getContactThreads(uuid: UUID): List<SmsContactThread> {
        val list = inboxes[uuid]?.toList() ?: emptyList()
        val grouped = LinkedHashMap<String, MutableList<PhoneNotification>>()

        for (n in list) {
            val cid = getContactIdOf(n)
            val bucket = grouped.computeIfAbsent(cid) { mutableListOf() }
            if (bucket.size < MAX_MESSAGES_PER_THREAD) {
                bucket.add(n)
            }
        }

        val result = mutableListOf<SmsContactThread>()
        val seen = HashSet<String>()

        // 1. Add all active message threads (Customers, Suppliers with messages, Dealers, System)
        for ((cid, msgs) in grouped) {
            seen.add(cid)
            val sortedMsgs = msgs.sortedByDescending { it.createdAtMs }
            val latest = sortedMsgs.firstOrNull()
            val dispName = resolveDisplayName(cid, latest?.sender ?: cid)
            val unread = sortedMsgs.count { !it.read }
            result.add(
                SmsContactThread(
                    contactId = cid,
                    displayName = dispName,
                    latestMessage = latest,
                    messages = sortedMsgs,
                    unreadCount = unread,
                    isPinnedSupplier = cid.startsWith("supplier:")
                )
            )
        }

        // 2. Pin ONLY unlocked Suppliers (starter Albert + any Supplier referred via NPC Trust!)
        for (sup in SupplierManager.allSuppliers()) {
            if (!NpcNetworkManager.isSupplierUnlocked(uuid, sup.id)) continue
            val scid = "supplier:${sup.id}"
            if (scid !in seen) {
                seen.add(scid)
                result.add(
                    SmsContactThread(
                        contactId = scid,
                        displayName = sup.name,
                        latestMessage = null,
                        messages = emptyList(),
                        unreadCount = 0,
                        isPinnedSupplier = true
                    )
                )
            }
        }

        // Sort: Unread threads first -> Latest message timestamp descending -> Pinned suppliers cleanly ordered
        return result.sortedWith(
            compareByDescending<SmsContactThread> { it.unreadCount > 0 }
                .thenByDescending { it.latestTimestampMs() }
                .thenByDescending { it.isPinnedSupplier }
                .thenBy { it.displayName }
        )
    }

    fun getThread(uuid: UUID, contactId: String): SmsContactThread? =
        getContactThreads(uuid).firstOrNull { it.contactId.equals(contactId, ignoreCase = true) }

    fun markThreadRead(uuid: UUID, contactId: String) {
        val list = inboxes[uuid] ?: return
        var changed = false
        for (n in list) {
            if (getContactIdOf(n).equals(contactId, ignoreCase = true) && !n.read) {
                n.read = true
                changed = true
            }
        }
        if (changed) save()
    }

    fun clearThread(uuid: UUID, contactId: String) {
        val list = inboxes[uuid] ?: return
        val removed = list.removeIf { getContactIdOf(it).equals(contactId, ignoreCase = true) }
        if (removed) save()
    }

    private fun resolveDisplayName(contactId: String, fallback: String): String {
        return when {
            contactId.startsWith("supplier:") -> SupplierManager.getSupplier(contactId.removePrefix("supplier:"))?.name ?: fallback
            contactId.startsWith("customer:") -> CustomerOrderManager.getCustomer(contactId.removePrefix("customer:"))?.name ?: fallback
            contactId.startsWith("dealer:") -> DealerManager.getDealer(contactId.removePrefix("dealer:"))?.name ?: fallback
            contactId == "system" -> "North City Alerts"
            else -> fallback
        }
    }

    fun unreadCount(uuid: UUID): Int =
        inboxes[uuid]?.count { !it.read } ?: 0

    fun markRead(uuid: UUID, notifId: String) {
        inboxes[uuid]?.firstOrNull { it.id == notifId }?.read = true
        save()
    }

    fun markAllRead(uuid: UUID) {
        inboxes[uuid]?.forEach { it.read = true }
        save()
    }

    fun removeNotification(uuid: UUID, notifId: String) {
        inboxes[uuid]?.removeIf { it.id == notifId }
        notifContactMap.remove(notifId)
        save()
    }

    fun resetPlayer(uuid: UUID) {
        inboxes.remove(uuid)
        save()
    }

    fun removeByRef(uuid: UUID, refId: String) {
        inboxes[uuid]?.removeIf { it.refId == refId }
        save()
    }

    fun pushNotification(
        playerUuid: UUID,
        kind: NotificationKind,
        sender: String,
        title: String,
        body: String,
        refId: String? = null,
        contactIdOverride: String? = null
    ): PhoneNotification {
        val id = UUID.randomUUID().toString().substring(0, 8)
        val cid = contactIdOverride?.takeIf { it.isNotBlank() } ?: resolveContactId(sender, kind, refId)
        val notif = PhoneNotification(id, kind, sender, title, body, System.currentTimeMillis(), false, refId)
        notifContactMap[id] = cid

        val list = inboxes.computeIfAbsent(playerUuid) { mutableListOf() }
        list.add(0, notif)

        // Trim older messages per thread to keep SMS history crisp & fast
        var threadCount = 0
        val iter = list.iterator()
        while (iter.hasNext()) {
            val item = iter.next()
            if (getContactIdOf(item).equals(cid, ignoreCase = true)) {
                threadCount++
                if (threadCount > MAX_MESSAGES_PER_THREAD) iter.remove()
            }
        }
        while (list.size > MAX_TOTAL_PER_PLAYER) {
            list.removeAt(list.lastIndex)
        }
        save()

        Bukkit.getPlayer(playerUuid)?.let { player ->
            player.sendMessage(
                Component.text("[SMS • $sender] ", kind.color, TextDecoration.BOLD)
                    .append(Component.text("$title — ", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                    .append(Component.text("(Open /phone -> Messages)", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
            )
            runCatching {
                val s = Sound.sound(Key.key("minecraft:block.note_block.chime"), Sound.Source.MASTER, 0.55f, 1.35f)
                player.playSound(s, Sound.Emitter.self())
            }
        }
        return notif
    }
}
