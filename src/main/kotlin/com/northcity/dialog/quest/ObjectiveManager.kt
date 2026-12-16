package com.northcity.dialog.quest

import com.northcity.dialog.compat.WorldGuardHook
import com.northcity.dialog.session.DialogManager
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class QuestObjective(
    val id: String,
    val label: String,
    var current: Int = 0,
    val target: Int = 1,
    var completed: Boolean = false,
    val regionId: String? = null
) {
    fun displayLine(): String {
        val prefix = if (completed) "[+] " else "- "
        val suffix = if (target > 1) " ($current/$target)" else ""
        return "$prefix$label$suffix"
    }
}

data class ActiveQuest(
    val title: String,
    val objectives: MutableList<QuestObjective> = mutableListOf()
)

object ObjectiveManager {
    private val activeQuests = ConcurrentHashMap<UUID, ActiveQuest>()
    private var file: File? = null
    private var wgWatcherTask: BukkitTask? = null

    fun load(plugin: Plugin) {
        val f = File(plugin.dataFolder, "player_objectives.yml")
        file = f
        activeQuests.clear()
        val yaml = com.northcity.dialog.util.SafeStorage.loadYaml(f)
        val root = yaml.getConfigurationSection("players") ?: return
        for (uuidStr in root.getKeys(false)) {
            val uuid = runCatching { UUID.fromString(uuidStr) }.getOrNull() ?: continue
            val pSec = root.getConfigurationSection(uuidStr) ?: continue
            val title = pSec.getString("title") ?: continue
            val objs = mutableListOf<QuestObjective>()
            val oSec = pSec.getConfigurationSection("objectives")
            if (oSec != null) {
                for (oid in oSec.getKeys(false)) {
                    val s = oSec.getConfigurationSection(oid) ?: continue
                    objs.add(
                        QuestObjective(
                            id = oid.lowercase(),
                            label = s.getString("label") ?: oid,
                            current = s.getInt("current", 0),
                            target = s.getInt("target", 1).coerceAtLeast(1),
                            completed = s.getBoolean("completed", false),
                            regionId = s.getString("region-id")?.takeIf { it.isNotBlank() }
                        )
                    )
                }
            }
            activeQuests[uuid] = ActiveQuest(title, objs)
        }
    }

    fun startRegionWatcher(plugin: Plugin) {
        wgWatcherTask?.cancel()
        wgWatcherTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            if (!WorldGuardHook.isAvailable()) return@Runnable
            var anyChanged = false
            for (player in Bukkit.getOnlinePlayers()) {
                val quest = activeQuests[player.uniqueId] ?: continue
                val pendingRegionObjs = quest.objectives.filter { !it.completed && !it.regionId.isNullOrBlank() }
                if (pendingRegionObjs.isEmpty()) continue

                val curRegions = WorldGuardHook.getRegionIdsAt(player.location)
                if (curRegions.isEmpty()) continue

                var updatedPlayer = false
                for (obj in pendingRegionObjs) {
                    val req = obj.regionId!!.lowercase()
                    if (curRegions.any { it.equals(req, ignoreCase = true) }) {
                        obj.current = obj.target
                        obj.completed = true
                        updatedPlayer = true
                        anyChanged = true
                        playChime(player, 1.55f)
                        player.sendMessage(
                            Component.text("[Objective Complete] ", TextColor.color(0x5BFF82), TextDecoration.BOLD)
                                .append(Component.text(obj.label, NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                        )
                    }
                }
                if (updatedPlayer) {
                    DialogManager.refreshPlayerNow(player)
                }
            }
            if (anyChanged) save()
        }, 20L, 20L)
    }

    fun shutdown() {
        wgWatcherTask?.cancel()
        wgWatcherTask = null
        save()
    }

    fun save() {
        val f = file ?: return
        val yaml = YamlConfiguration()
        for ((uuid, quest) in activeQuests) {
            val base = "players.$uuid"
            yaml.set("$base.title", quest.title)
            for (obj in quest.objectives) {
                yaml.set("$base.objectives.${obj.id}.label", obj.label)
                yaml.set("$base.objectives.${obj.id}.current", obj.current)
                yaml.set("$base.objectives.${obj.id}.target", obj.target)
                yaml.set("$base.objectives.${obj.id}.completed", obj.completed)
                yaml.set("$base.objectives.${obj.id}.region-id", obj.regionId)
            }
        }
        com.northcity.dialog.util.SafeStorage.saveYamlAsync(f, yaml)
    }

    fun getQuest(uuid: UUID): ActiveQuest? = activeQuests[uuid]

    fun setQuest(player: Player, title: String) {
        activeQuests[player.uniqueId] = ActiveQuest(title)
        save()
        DialogManager.refreshPlayerNow(player)
        playChime(player, 1.25f)
    }

    fun addObjective(player: Player, objId: String, label: String, target: Int = 1, regionId: String? = null): Boolean {
        val quest = activeQuests[player.uniqueId] ?: return false
        val key = objId.lowercase()
        quest.objectives.removeIf { it.id == key }
        if (quest.objectives.size >= 3) {
            quest.objectives.removeAt(0)
        }
        quest.objectives.add(
            QuestObjective(
                id = key,
                label = label,
                current = 0,
                target = target.coerceAtLeast(1),
                completed = false,
                regionId = regionId?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            )
        )
        save()
        DialogManager.refreshPlayerNow(player)
        return true
    }

    fun progressObjective(player: Player, objId: String, amount: Int = 1): Boolean {
        val quest = activeQuests[player.uniqueId] ?: return false
        val obj = quest.objectives.firstOrNull { it.id.equals(objId, ignoreCase = true) } ?: return false
        obj.current = (obj.current + amount).coerceIn(0, obj.target)
        if (obj.current >= obj.target) {
            obj.completed = true
            playChime(player, 1.55f)
        }
        save()
        DialogManager.refreshPlayerNow(player)
        return true
    }

    fun completeObjective(player: Player, objId: String): Boolean {
        val quest = activeQuests[player.uniqueId] ?: return false
        val obj = quest.objectives.firstOrNull { it.id.equals(objId, ignoreCase = true) } ?: return false
        obj.current = obj.target
        obj.completed = true
        save()
        DialogManager.refreshPlayerNow(player)
        playChime(player, 1.55f)
        com.northcity.dialog.progression.RankManager.addXp(player, 30, "Objective Complete")
        return true
    }

    fun clearQuest(player: Player) {
        activeQuests.remove(player.uniqueId)
        save()
        DialogManager.refreshPlayerNow(player)
    }

    fun startDemoQuest(player: Player) {
        setQuest(player, "Getting Started")
        addObjective(player, "buy_motel", "Buy Motel Room", 1)
        addObjective(player, "plant_og", "Plant OG Kush", 1)
        addObjective(player, "harvest_buds", "Cut Buds w/ Cutter", 1)
    }

    private fun playChime(player: Player, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key("minecraft:entity.experience_orb.pickup"), Sound.Source.MASTER, 0.55f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }
}
