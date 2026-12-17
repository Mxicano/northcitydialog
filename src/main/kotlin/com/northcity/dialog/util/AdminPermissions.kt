package com.northcity.dialog.util

import org.bukkit.command.CommandSender

object AdminPermissions {
    const val MASTER = "northcity.dialog.admin"
    const val WILDCARD = "northcity.admin.*"
    const val SETUP = "northcity.admin.setup"
    const val NPC = "northcity.admin.npc"
    const val ECONOMY = "northcity.admin.economy"
    const val WORLD = "northcity.admin.world"
    const val CONFIG = "northcity.admin.config"
    const val BYPASS = "northcity.admin.bypass"

    /**
     * OP is ALWAYS sufficient for every admin feature, command, and edit in North City.
     * Non-OP staff can also be granted either `northcity.admin.*`, `northcity.dialog.admin`,
     * or any granular sub-permission node (`northcity.admin.setup`, `.npc`, `.economy`, `.world`, `.config`, `.bypass`).
     */
    fun isAdmin(sender: CommandSender, subNode: String? = null): Boolean {
        if (sender.isOp) return true
        if (sender.hasPermission(WILDCARD) || sender.hasPermission(MASTER)) return true
        if (!subNode.isNullOrBlank() && sender.hasPermission(subNode)) return true
        return false
    }
}
