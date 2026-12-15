package com.northcity.dialog.compat

import org.bukkit.Bukkit
import org.bukkit.entity.Player
import java.util.UUID

object PlatformHooks {

    fun isBedrockPlayer(player: Player): Boolean {
        val uuid: UUID = player.uniqueId
        if (uuid.mostSignificantBits == 0L) return true

        return runCatching {
            val apiClass = Class.forName("org.geysermc.floodgate.api.FloodgateApi")
            val getInstance = apiClass.getMethod("getInstance")
            val instance = getInstance.invoke(null) ?: return false
            val isFloodgate = apiClass.getMethod("isFloodgatePlayer", UUID::class.java)
            (isFloodgate.invoke(instance, uuid) as? Boolean) == true
        }.getOrDefault(false)
    }

    fun resolvePlaceholders(player: Player, text: String): String {
        if (!text.contains('%')) return text
        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") == null) {
            return text.replace("%player_name%", player.name)
        }
        return runCatching {
            val papiClass = Class.forName("me.clip.placeholderapi.PlaceholderAPI")
            val method = papiClass.getMethod("setPlaceholders", Player::class.java, String::class.java)
            (method.invoke(null, player, text) as? String) ?: text
        }.getOrElse {
            text.replace("%player_name%", player.name)
        }
    }
}
