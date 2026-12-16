package com.northcity.dialog.util

import com.northcity.dialog.farming.FarmingAutomationManager
import com.northcity.dialog.farming.FarmingManager
import com.northcity.dialog.furniture.PlantFurnitureManager
import com.northcity.dialog.machine.MachineManager
import com.northcity.dialog.phone.PhoneManager
import com.northcity.dialog.phone.SupplierManager
import org.bukkit.Bukkit
import org.bukkit.block.Block
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBurnEvent
import org.bukkit.event.block.BlockExplodeEvent
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.block.BlockPistonRetractEvent
import org.bukkit.event.entity.EntityExplodeEvent
import org.bukkit.event.inventory.PrepareItemCraftEvent
import org.bukkit.plugin.Plugin

object WorldProtectionListener : Listener {
    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        Bukkit.getPluginManager().registerEvents(this, plugin)
    }

    fun shutdown() {
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    private fun isProtectedCustomBlock(block: Block): Boolean {
        val w = block.world.name
        val x = block.x
        val y = block.y
        val z = block.z
        if (FarmingManager.getPotAt(w, x, y, z) != null) return true
        if (MachineManager.hasMachineAt(w, x, y, z)) return true
        if (FarmingAutomationManager.hasUnitAt(w, x, y, z)) return true
        if (PlantFurnitureManager.hasPlantAt(w, x, y, z)) return true
        if (SupplierManager.isStashAt(w, x, y, z)) return true
        if (com.northcity.dialog.phone.SupplierPaymentStashManager.isPayStashAt(w, x, y, z)) return true
        if (com.northcity.dialog.economy.BankManager.isAtmAt(w, x, y, z)) return true
        return false
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onEntityExplode(event: EntityExplodeEvent) {
        event.blockList().removeIf { isProtectedCustomBlock(it) }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onBlockExplode(event: BlockExplodeEvent) {
        event.blockList().removeIf { isProtectedCustomBlock(it) }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onPistonExtend(event: BlockPistonExtendEvent) {
        if (event.blocks.any { isProtectedCustomBlock(it) }) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onPistonRetract(event: BlockPistonRetractEvent) {
        if (event.blocks.any { isProtectedCustomBlock(it) }) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onBlockBurn(event: BlockBurnEvent) {
        if (isProtectedCustomBlock(event.block)) {
            event.isCancelled = true
        }
    }

    /**
     * Prevents players from accidentally crafting away their Smartphone or custom Schedule 1 items!
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    fun onCraftPrepare(event: PrepareItemCraftEvent) {
        val matrix = event.inventory.matrix
        for (item in matrix) {
            if (item == null) continue
            if (PhoneManager.isPhoneItem(item) ||
                com.northcity.dialog.farming.FarmingItems.getKind(item) != null ||
                item.itemMeta?.persistentDataContainer?.has(
                    com.northcity.dialog.catalog.Schedule1Catalog.catalogIdKey,
                    org.bukkit.persistence.PersistentDataType.STRING
                ) == true
            ) {
                event.inventory.result = null
                return
            }
        }
    }
}
