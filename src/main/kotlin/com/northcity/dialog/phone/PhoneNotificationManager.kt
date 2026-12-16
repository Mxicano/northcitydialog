package com.northcity.dialog.phone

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

object PhoneNotificationManager {
    private const val MAX_PER_PLAYER = 27
    private val inboxes = ConcurrentHashMap<UUID, MutableList<PhoneNotification>>()
    private lateinit var saveFile: File

    fun load(plugin: Plugin) {
        saveFile = File(plugin.dataFolder, "phone_notifications.yml")
        inboxes.clear()
        val yaml = com.northcity.dialog.util.SafeStorage.loadYaml(saveFile)
        val root = yaml.getConfigurationSection("players") ?: return
        for (uuidStr in root.getKeys(false)) {
            val uuid = runCatching { UUID.fromString(uuidStr) }.getOrNull() ?: continue
            val list = mutableListOf<PhoneNotification>()
            for (raw in root.getMapList(uuidStr)) {
                val id = raw["id"]?.toString() ?: continue
                val kindStr = raw["kind"]?.toString() ?: "INFO"
                val kind = NotificationKind.entries.firstOrNull { it.name.equals(kindStr, ignoreCase = true) } ?: NotificationKind.INFO
                list.add(
                    PhoneNotification(
                        id = id,
                        kind = kind,
                        sender = raw["sender"]?.toString() ?: "North City",
                        title = raw["title"]?.toString() ?: "Notification",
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
            val serialized = list.take(MAX_PER_PLAYER).map { n ->
                val map = mutableMapOf<String, Any>(
                    "id" to n.id,
                    "kind" to n.kind.name,
                    "sender" to n.sender,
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
        com.northcity.dialog.util.SafeStorage.saveYamlAsync(saveFile, yaml)
    }

    fun getAll(uuid: UUID): List<PhoneNotification> =
        inboxes[uuid]?.toList() ?: emptyList()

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
        refId: String? = null
    ): PhoneNotification {
        val id = UUID.randomUUID().toString().substring(0, 8)
        val notif = PhoneNotification(id, kind, sender, title, body, System.currentTimeMillis(), false, refId)
        val list = inboxes.computeIfAbsent(playerUuid) { mutableListOf() }
        list.add(0, notif)
        while (list.size > MAX_PER_PLAYER) {
            list.removeAt(list.lastIndex)
        }
        save()

        Bukkit.getPlayer(playerUuid)?.let { player ->
            player.sendMessage(
                Component.text("[Phone • $sender] ", kind.color, TextDecoration.BOLD)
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
