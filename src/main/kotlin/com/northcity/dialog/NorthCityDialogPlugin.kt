package com.northcity.dialog

import com.northcity.dialog.command.NorthCityCommand
import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.dialogue.DialogueRegistry
import com.northcity.dialog.session.DialogManager
import org.bukkit.plugin.java.JavaPlugin

class NorthCityDialogPlugin : JavaPlugin() {

    override fun onEnable() {
        DialogConfig.load(this)
        DialogueRegistry.loadAll(this)
        MoneyHook.refreshHooks()
        DialogManager.register(this)

        val cmd = NorthCityCommand(this)
        getCommand("ncdialog")?.let { pluginCmd ->
            pluginCmd.setExecutor(cmd)
            pluginCmd.tabCompleter = cmd
        }

        logger.info(
            "NorthCityDialog v1.3.0 enabled! Dialogues: ${DialogueRegistry.count()} | " +
                "Vault: ${MoneyHook.isVaultConnected()} | PlaceholderAPI: ${MoneyHook.isPlaceholderApiConnected()}"
        )
    }

    override fun onDisable() {
        DialogManager.shutdown()
        logger.info("NorthCityDialog disabled cleanly.")
    }
}
