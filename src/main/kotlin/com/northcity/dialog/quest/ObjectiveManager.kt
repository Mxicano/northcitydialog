package com.northcity.dialog.quest

import com.northcity.dialog.session.DialogManager
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class QuestObjective(
    val id: String,
    val label: String,
    var current: Int = 0,
    val target: Int = 1,
    var completed: Boolean = false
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

    fun load(plugin: Plugin) {
        val f = File(plugin.dataFolder, "player_objectives.yml")
        file = f
        activeQuests.clear()
        if (!f.exists()) return

        val yaml = YamlConfiguration.loadConfiguration(f)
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
                            completed = s.getBoolean("completed", false)
                        )
                    )
                }
            }
            activeQuests[uuid] = ActiveQuest(title, objs)
        }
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
            }
        }
        runCatching { yaml.save(f) }
    }

    fun getQuest(uuid: UUID): ActiveQuest? = activeQuests[uuid]

    fun setQuest(player: Player, title: String) {
        activeQuests[player.uniqueId] = ActiveQuest(title)
        save()
        DialogManager.refreshPlayerNow(player)
        playChime(player, 1.25f)
    }

    fun addObjective(player: Player, objId: String, label: String, target: Int = 1): Boolean {
        val quest = activeQuests[player.uniqueId] ?: return false
        val key = objId.lowercase()
        quest.objectives.removeIf { it.id == key }
        if (quest.objectives.size >= 3) {
            quest.objectives.removeAt(0)
        }
        quest.objectives.add(QuestObjective(key, label, 0, target.coerceAtLeast(1), false))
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
