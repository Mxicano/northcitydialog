package com.northcity.dialog.gameplay

import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.economy.BankManager
import com.northcity.dialog.npc.NpcLifeManager
import com.northcity.dialog.phone.AerialMapManager
import com.northcity.dialog.phone.CustomerOrderManager
import com.northcity.dialog.phone.PhoneManager
import com.northcity.dialog.phone.PhoneNotificationManager
import com.northcity.dialog.phone.ProductCatalogManager
import com.northcity.dialog.phone.SupplierManager
import com.northcity.dialog.police.PoliceWantedManager
import com.northcity.dialog.progression.RankManager
import com.northcity.dialog.property.PropertyManager
import com.northcity.dialog.quest.ObjectiveManager
import com.northcity.dialog.sales.DealerManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.MoneyEffectManager
import com.northcity.dialog.steal.StealManager
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin

object PlayerResetManager {
    /**
     * Full Brand-New Player Wipe across EVERY North City subsystem!
     * Resets Rank/XP, Cash, Bank, Laundering, Properties, Dealers, Customers, Orders,
     * Supplier Trust/Drops, Products/Mixes, Notifications, Quests, NPC Trust, Inventory & Wanted state,
     * then optionally fires Typewriter's `first_join_intro` command!
     */
    fun wipePlayerToBrandNew(plugin: Plugin, target: Player, triggerIntro: Boolean = true) {
        val uuid = target.uniqueId

        // 1. Cancel any active UI / Aerial Map / Dialogue / Stealing / Riding / Police Wanted
        if (AerialMapManager.isInAerialMap(uuid)) AerialMapManager.exitAerialMap(target, confirmWaypoint = false)
        AerialMapManager.clearRoute(target, notify = false)
        SkateboardManager.dismount(target, silent = true)
        DialogManager.end(uuid, clearVisuals = true)
        PoliceWantedManager.clearWanted(target, silent = true)
        com.northcity.dialog.phone.PhoneInventoryHider.discardStash(uuid)
        target.closeInventory()

        // 2. Wipe Vault Cash back to configured starting cash (default $0)
        if (MoneyHook.isVaultConnected()) {
            val curCash = MoneyHook.resolveNumericBalance(target, DialogConfig.moneyHud.cashPlaceholder, true)
            if (curCash > 0.01) {
                MoneyHook.withdraw(target, curCash)
            }
            val startCash = DialogConfig.economy.startingCashOnReset
            if (startCash > 0.0) {
                MoneyHook.deposit(target, startCash)
            }
        }

        // 3. Wipe ALL Database / Plugin Player Profiles
        BankManager.resetPlayer(uuid)
        RankManager.resetPlayer(uuid)
        DealerManager.resetPlayer(uuid)
        com.northcity.dialog.phone.NpcNetworkManager.resetPlayer(uuid)
        CustomerOrderManager.resetPlayer(uuid)
        SupplierManager.resetPlayer(uuid)
        ProductCatalogManager.resetPlayer(uuid)
        PhoneNotificationManager.resetPlayer(uuid)
        ObjectiveManager.clearQuest(target)
        NpcLifeManager.resetPlayerTrust(uuid)
        PropertyManager.resetPlayer(target)
        InventoryLockManager.resetPlayer(uuid)
        com.northcity.dialog.phone.PlayerTimeManager.resetPlayer(uuid)

        // 4. Clear inventory & armor, heal vitals, give fresh locked Slot-9 Smartphone
        target.inventory.clear()
        target.inventory.armorContents = arrayOfNulls(4)
        target.inventory.setItemInOffHand(null)
        target.activePotionEffects.forEach { target.removePotionEffect(it.type) }
        target.health = 20.0
        target.foodLevel = 20
        target.saturation = 20f
        if (DialogConfig.phone.enabled && DialogConfig.phone.giveOnJoin) {
            PhoneManager.givePhone(target)
        }
        InventoryLockManager.enforce(target)

        // 5. Teleport back to main city spawn
        val mainWorld = Bukkit.getWorlds().firstOrNull { !it.name.equals(DialogConfig.properties.worldName, ignoreCase = true) }
            ?: Bukkit.getWorlds().first()
        target.teleport(mainWorld.spawnLocation)

        MoneyEffectManager.seedPlayer(target)
        DialogManager.refreshPlayerNow(target)

        target.sendMessage(
            Component.text("[North City] ", TextColor.color(0xFCC860), TextDecoration.BOLD)
                .append(Component.text("Your profile has been completely reset to a fresh start!", TextColor.color(0xEAECEF)).decoration(TextDecoration.BOLD, false))
        )

        // 6. Trigger Typewriter `first_join_intro` (configurable in config.yml -> economy.on-reset-commands)
        if (triggerIntro) {
            Bukkit.getScheduler().runTaskLater(plugin, Runnable {
                if (!target.isOnline) return@Runnable
                for (rawCmd in DialogConfig.economy.onResetCommands) {
                    val cmd = rawCmd.trim().removePrefix("/")
                        .replace("%player_name%", target.name)
                        .replace("%player_uuid%", target.uniqueId.toString())
                    if (cmd.isNotEmpty()) {
                        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd)
                    }
                }
            }, 10L)
        }
    }
}
