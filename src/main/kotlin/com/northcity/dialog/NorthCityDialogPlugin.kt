package com.northcity.dialog

import com.northcity.dialog.catalog.CatalogMenuManager
import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.command.NorthCityCommand
import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.dialogue.DialogueRegistry
import com.northcity.dialog.farming.FarmingAutomationManager
import com.northcity.dialog.farming.FarmingManager
import com.northcity.dialog.furniture.PlantFurnitureManager
import com.northcity.dialog.jobs.JobRegistry
import com.northcity.dialog.machine.MachineManager
import com.northcity.dialog.npc.NpcLifeManager
import com.northcity.dialog.police.PoliceWantedManager
import com.northcity.dialog.property.PropertyManager
import com.northcity.dialog.quest.ObjectiveManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.steal.StealManager
import com.northcity.dialog.vitals.DamageVignetteManager
import com.northcity.dialog.vitals.StaminaManager
import org.bukkit.plugin.java.JavaPlugin

class NorthCityDialogPlugin : JavaPlugin() {

    override fun onEnable() {
        DialogConfig.load(this)
        JobRegistry.load(this)
        DialogueRegistry.loadAll(this)
        ObjectiveManager.load(this)
        MoneyHook.refreshHooks()

        DialogManager.register(this)
        DamageVignetteManager.register(this)
        StaminaManager.register(this)
        PoliceWantedManager.register(this)
        StealManager.register(this)
        NpcLifeManager.register(this)
        PropertyManager.register(this)
        FarmingManager.register(this)
        FarmingAutomationManager.register(this)
        MachineManager.register(this)
        PlantFurnitureManager.register(this)
        CatalogMenuManager.register(this)

        val cmd = NorthCityCommand(this)
        getCommand("ncdialog")?.let { pluginCmd ->
            pluginCmd.setExecutor(cmd)
            pluginCmd.tabCompleter = cmd
        }

        logger.info(
            "NorthCityDialog v2.9.0 enabled! Jobs: ${JobRegistry.count()} | NPCs: ${NpcLifeManager.count()} | " +
                "Properties: ${PropertyManager.propertyCount()} | Pots: ${FarmingManager.potCount()} | " +
                "Machines: ${MachineManager.machineCount()} | Vault: ${MoneyHook.isVaultConnected()}"
        )
    }

    override fun onDisable() {
        CatalogMenuManager.shutdown()
        PlantFurnitureManager.shutdown()
        MachineManager.shutdown()
        FarmingAutomationManager.shutdown()
        FarmingManager.shutdown()
        ObjectiveManager.save()
        PropertyManager.shutdown()
        NpcLifeManager.shutdown()
        StealManager.shutdown()
        PoliceWantedManager.shutdown()
        StaminaManager.shutdown()
        DamageVignetteManager.shutdown()
        DialogManager.shutdown()
        logger.info("NorthCityDialog disabled cleanly.")
    }
}
