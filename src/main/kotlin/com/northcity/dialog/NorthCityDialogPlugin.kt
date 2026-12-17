package com.northcity.dialog

import com.northcity.dialog.admin.AdminSetupCommand
import com.northcity.dialog.admin.AdminSetupMenuManager
import com.northcity.dialog.catalog.CatalogMenuManager
import com.northcity.dialog.command.NorthCityCommand
import com.northcity.dialog.compat.FancyNpcsHook
import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.compat.NorthCityPapiExpansion
import com.northcity.dialog.compat.WorldGuardHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.dialogue.DialogueRegistry
import com.northcity.dialog.farming.FarmingAutomationManager
import com.northcity.dialog.economy.BankManager
import com.northcity.dialog.farming.FarmingManager
import com.northcity.dialog.gameplay.ConsumableEffectsManager
import com.northcity.dialog.gameplay.IntroManager
import com.northcity.dialog.gameplay.InventoryLockManager
import com.northcity.dialog.gameplay.SkateboardManager
import com.northcity.dialog.progression.RankManager
import com.northcity.dialog.progression.RankUnlockMenuManager
import com.northcity.dialog.furniture.PlantFurnitureManager
import com.northcity.dialog.jobs.JobRegistry
import com.northcity.dialog.machine.MachineManager
import com.northcity.dialog.npc.NpcAmbientAiManager
import com.northcity.dialog.npc.NpcLifeManager
import com.northcity.dialog.phone.AerialMapManager
import com.northcity.dialog.phone.CustomerOrderManager
import com.northcity.dialog.phone.MapAppManager
import com.northcity.dialog.phone.MapShortcutCommand
import com.northcity.dialog.phone.PhoneInventoryHider
import com.northcity.dialog.phone.PhoneManager
import com.northcity.dialog.phone.NpcNetworkManager
import com.northcity.dialog.phone.PhoneNotificationManager
import com.northcity.dialog.phone.PlayerTimeManager
import com.northcity.dialog.phone.PhoneShortcutCommand
import com.northcity.dialog.phone.ProductCatalogManager
import com.northcity.dialog.phone.SupplierManager
import com.northcity.dialog.phone.SupplierPaymentStashManager
import com.northcity.dialog.police.PoliceWantedManager
import com.northcity.dialog.property.PropertyManager
import com.northcity.dialog.quest.ObjectiveManager
import com.northcity.dialog.sales.DealerManager
import com.northcity.dialog.sales.StreetSaleManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.shop.ShopManager
import com.northcity.dialog.steal.StealManager
import com.northcity.dialog.vitals.DamageVignetteManager
import com.northcity.dialog.util.DatabaseManager
import com.northcity.dialog.util.SafeStorage
import com.northcity.dialog.util.WorldProtectionListener
import com.northcity.dialog.vitals.StaminaManager
import org.bukkit.plugin.java.JavaPlugin

class NorthCityDialogPlugin : JavaPlugin() {

    override fun onEnable() {
        SafeStorage.init(this)
        val swept = SafeStorage.sweepOrphanedDisplays()
        if (swept > 0) logger.info("Cleaned up $swept orphaned North City display entities.")
        DialogConfig.load(this)
        DatabaseManager.init(this)
        JobRegistry.load(this)
        DialogueRegistry.loadAll(this)
        ObjectiveManager.load(this)
        RankManager.load(this)
        ProductCatalogManager.load(this)
        PhoneNotificationManager.load(this)
        NpcNetworkManager.load(this)
        MoneyHook.refreshHooks()
        WorldGuardHook.refresh()

        FancyNpcsHook.register(this)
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
        ShopManager.register(this)
        StreetSaleManager.register(this)
        DealerManager.register(this)
        SupplierManager.register(this)
        SupplierPaymentStashManager.register(this)
        CustomerOrderManager.register(this)
        MapAppManager.register(this)
        PlayerTimeManager.register(this)
        PhoneInventoryHider.register(this)
        PhoneManager.register(this)
        AerialMapManager.register(this)
        NpcAmbientAiManager.register(this)
        BankManager.register(this)
        SkateboardManager.register(this)
        ConsumableEffectsManager.register(this)
        InventoryLockManager.register(this)
        IntroManager.register(this)
        RankUnlockMenuManager.register(this)
        AdminSetupMenuManager.register(this)
        WorldProtectionListener.register(this)
        ObjectiveManager.startRegionWatcher(this)

        val papiRegistered = NorthCityPapiExpansion.tryRegister(this)

        val cmd = NorthCityCommand(this)
        getCommand("ncdialog")?.let { pluginCmd ->
            pluginCmd.setExecutor(cmd)
            pluginCmd.tabCompleter = cmd
        }
        getCommand("ncadmin")?.setExecutor(AdminSetupCommand())
        getCommand("phone")?.setExecutor(PhoneShortcutCommand())
        getCommand("map")?.setExecutor(MapShortcutCommand())

        logger.info(
            "NorthCityDialog v5.2.0 enabled! Shops: ${ShopManager.shopCount()} | Dealers: ${DealerManager.dealerCount()} (5-slot) | " +
                "Stashes: ${SupplierManager.stashCount()} | Meetups: ${SupplierManager.meetupSpotCount()} | " +
                "DB: ${DatabaseManager.engineLabel()} | Vault: ${MoneyHook.isVaultConnected()} | FancyNpcs: ${FancyNpcsHook.isAvailable()} (hook=${FancyNpcsHook.isEventHooked()}) | WorldGuard: ${WorldGuardHook.isAvailable()} | PAPI: $papiRegistered"
        )
    }

    override fun onDisable() {
        SafeStorage.markShuttingDown()
        FancyNpcsHook.shutdown()
        WorldProtectionListener.shutdown()
        AdminSetupMenuManager.shutdown()
        RankUnlockMenuManager.shutdown()
        InventoryLockManager.shutdown()
        IntroManager.shutdown()
        ConsumableEffectsManager.shutdown()
        SkateboardManager.shutdown()
        BankManager.shutdown()
        RankManager.save()
        NpcAmbientAiManager.shutdown()
        AerialMapManager.shutdown()
        PhoneInventoryHider.shutdown()
        PlayerTimeManager.shutdown()
        PhoneManager.shutdown()
        MapAppManager.shutdown()
        CustomerOrderManager.shutdown()
        SupplierPaymentStashManager.shutdown()
        SupplierManager.shutdown()
        DealerManager.shutdown()
        StreetSaleManager.shutdown()
        ShopManager.shutdown()
        CatalogMenuManager.shutdown()
        PlantFurnitureManager.shutdown()
        MachineManager.shutdown()
        FarmingAutomationManager.shutdown()
        FarmingManager.shutdown()
        ObjectiveManager.shutdown()
        NpcNetworkManager.save()
        PhoneNotificationManager.save()
        ProductCatalogManager.save()
        PropertyManager.shutdown()
        NpcLifeManager.shutdown()
        StealManager.shutdown()
        PoliceWantedManager.shutdown()
        StaminaManager.shutdown()
        DamageVignetteManager.shutdown()
        DialogManager.shutdown()
        DatabaseManager.shutdown()
        logger.info("NorthCityDialog disabled cleanly.")
    }
}
