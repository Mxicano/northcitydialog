package com.northcity.dialog

import com.northcity.dialog.command.NorthCityCommand
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.dialogue.DialogueRegistry
import com.northcity.dialog.session.DialogManager
import org.bukkit.plugin.java.JavaPlugin

class NorthCityDialogPlugin : JavaPlugin() {

    override fun onEnable() {
        DialogConfig.load(this)
        DialogueRegistry.loadAll(this)
        DialogManager.register(this)

        val cmd = NorthCityCommand(this)
        getCommand("ncdialog")?.let { pluginCmd ->
            pluginCmd.setExecutor(cmd)
            pluginCmd.tabCompleter = cmd
        }

        logger.info("NorthCityDialog v1.1.0 enabled! Loaded ${DialogueRegistry.count()} dialogue(s). Use /ncdialog test in-game.")
    }

    override fun onDisable() {
        DialogManager.shutdown()
        logger.info("NorthCityDialog disabled cleanly.")
    }
}
