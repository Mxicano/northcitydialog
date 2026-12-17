package com.northcity.dialog.phone

import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.economy.BankMenuHolder
import com.northcity.dialog.gameplay.InventoryLockManager
import com.northcity.dialog.util.SafeStorage
import org.bukkit.Bukkit
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityPickupItemEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private data class StashedPlayerInventory(
    val storage: Array<ItemStack?>,
    val offHand: ItemStack?
)

object PhoneInventoryHider : Listener {
    private val stashed = ConcurrentHashMap<UUID, StashedPlayerInventory>()
    private val pendingRestoreGuard = ConcurrentHashMap.newKeySet<UUID>()

    private lateinit var plugin: Plugin
    private lateinit var backupFile: File

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.backupFile = File(plugin.dataFolder, "phone_inv_backup.yml")
        Bukkit.getPluginManager().registerEvents(this, plugin)
    }

    fun shutdown() {
        for (uuid in stashed.keys.toList()) {
            Bukkit.getPlayer(uuid)?.let { restoreNow(it) }
        }
        stashed.clear()
        pendingRestoreGuard.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun isHidden(uuid: UUID): Boolean = stashed.containsKey(uuid)

    fun isPhoneScreenHolder(holder: InventoryHolder?): Boolean {
        if (holder == null) return false
        if (holder is PhoneMenuHolder) return true
        if (holder is MapMenuHolder) return true
        if (holder is BankMenuHolder && holder.mode == "BANK_APP") return true
        return false
    }

    fun hideForPhone(player: Player) {
        if (!DialogConfig.economy.hideInventoryInPhone) return
        val uuid = player.uniqueId
        pendingRestoreGuard.remove(uuid)
        if (stashed.containsKey(uuid)) return

        val inv = player.inventory
        val storageCopy = inv.storageContents.map { it?.clone() }.toTypedArray()
        val offHandCopy = inv.itemInOffHand.takeIf { !it.type.isAir }?.clone()

        stashed[uuid] = StashedPlayerInventory(storageCopy, offHandCopy)
        saveBackupAsync()

        inv.storageContents = arrayOfNulls(36)
        inv.setItemInOffHand(null)
        player.updateInventory()
    }

    fun restoreNow(player: Player) {
        val uuid = player.uniqueId
        pendingRestoreGuard.remove(uuid)
        val saved = stashed.remove(uuid) ?: return

        val inv = player.inventory
        val extras = mutableListOf<ItemStack>()
        for (item in inv.storageContents) {
            if (item != null && !item.type.isAir && !InventoryLockManager.isLockedSlotItem(item)) {
                extras.add(item.clone())
            }
        }

        inv.storageContents = saved.storage.map { it?.clone() }.toTypedArray()
        inv.setItemInOffHand(saved.offHand?.clone())
        for (extra in extras) {
            giveIntoHotbarOrDrop(player, extra)
        }
        player.updateInventory()
        saveBackupAsync()

        InventoryLockManager.enforce(player)
    }

    fun giveItemSafely(player: Player, stack: ItemStack) {
        val uuid = player.uniqueId
        val saved = stashed[uuid]
        if (saved == null) {
            giveIntoHotbarOrDrop(player, stack)
            return
        }
        val rem = addIntoStashedArray(player, saved.storage, stack.clone())
        saveBackupAsync()
        if (rem != null && !rem.type.isAir && rem.amount > 0) {
            player.world.dropItemNaturally(player.location, rem)
        }
    }

    private fun addIntoStashedArray(player: Player, arr: Array<ItemStack?>, toAdd: ItemStack): ItemStack? {
        val unlockedLimit = if (InventoryLockManager.shouldEnforceLock(player)) {
            9 + InventoryLockManager.getUnlockedExtraSlots(player.uniqueId)
        } else 36

        var remaining = toAdd.amount
        val maxStack = toAdd.maxStackSize
        for (i in 0 until unlockedLimit.coerceAtMost(arr.size)) {
            if (i == PhoneManager.PHONE_SLOT) continue
            val existing = arr[i] ?: continue
            if (existing.type.isAir || InventoryLockManager.isLockedSlotItem(existing)) continue
            if (existing.isSimilar(toAdd) && existing.amount < maxStack) {
                val add = minOf(remaining, maxStack - existing.amount)
                existing.amount += add
                remaining -= add
                if (remaining <= 0) return null
            }
        }
        for (i in 0 until unlockedLimit.coerceAtMost(arr.size)) {
            if (i == PhoneManager.PHONE_SLOT) continue
            val existing = arr[i]
            if (existing == null || existing.type.isAir) {
                val place = minOf(remaining, maxStack)
                arr[i] = toAdd.clone().apply { amount = place }
                remaining -= place
                if (remaining <= 0) return null
            }
        }
        return toAdd.clone().apply { amount = remaining }
    }

    private fun giveIntoHotbarOrDrop(player: Player, stack: ItemStack) {
        val leftovers = player.inventory.addItem(stack)
        for (extra in leftovers.values) {
            player.world.dropItemNaturally(player.location, extra)
        }
    }

    fun discardStash(uuid: UUID) {
        pendingRestoreGuard.remove(uuid)
        if (stashed.remove(uuid) != null) {
            saveBackupAsync()
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onInventoryClose(event: InventoryCloseEvent) {
        val player = event.player as? Player ?: return
        val uuid = player.uniqueId
        if (!stashed.containsKey(uuid)) return
        if (!isPhoneScreenHolder(event.inventory.holder)) return

        if (!pendingRestoreGuard.add(uuid)) return
        Bukkit.getScheduler().runTask(plugin, Runnable {
            pendingRestoreGuard.remove(uuid)
            if (!player.isOnline) return@Runnable
            if (!stashed.containsKey(uuid)) return@Runnable
            if (!isPhoneScreenHolder(player.openInventory.topInventory.holder)) {
                restoreNow(player)
            }
        })
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onPickupWhileHidden(event: EntityPickupItemEvent) {
        val p = event.entity as? Player ?: return
        if (isHidden(p.uniqueId)) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onDeathWhileHidden(event: PlayerDeathEvent) {
        val player = event.entity
        if (!isHidden(player.uniqueId)) return
        val saved = stashed.remove(player.uniqueId) ?: return
        saveBackupAsync()
        if (event.keepInventory) {
            player.inventory.storageContents = saved.storage.map { it?.clone() }.toTypedArray()
            player.inventory.setItemInOffHand(saved.offHand?.clone())
        } else {
            for (item in saved.storage) {
                if (item == null || item.type.isAir) continue
                if (PhoneManager.isPhoneItem(item) || InventoryLockManager.isLockedSlotItem(item)) continue
                event.drops.add(item.clone())
            }
            saved.offHand?.let { oh ->
                if (!oh.type.isAir && !PhoneManager.isPhoneItem(oh) && !InventoryLockManager.isLockedSlotItem(oh)) {
                    event.drops.add(oh.clone())
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onQuit(event: PlayerQuitEvent) {
        restoreNow(event.player)
    }

    @EventHandler(priority = EventPriority.LOW)
    fun onJoinCrashRecovery(event: PlayerJoinEvent) {
        val player = event.player
        val uidStr = player.uniqueId.toString()
        if (!::backupFile.isInitialized) return
        val yaml = SafeStorage.loadYaml(backupFile)
        val sec = yaml.getConfigurationSection("stashes.$uidStr") ?: return

        val recovered = arrayOfNulls<ItemStack>(36)
        var anyItem = false
        for (i in 0 until 36) {
            val st = sec.getItemStack("slot_$i")
            if (st != null && !st.type.isAir) {
                recovered[i] = st
                anyItem = true
            }
        }
        val oh = sec.getItemStack("offhand")
        if (anyItem || (oh != null && !oh.type.isAir)) {
            player.inventory.storageContents = recovered
            player.inventory.setItemInOffHand(oh)
            player.updateInventory()
            plugin.logger.info("[PhoneInventoryHider] Recovered stashed inventory for ${player.name} after crash.")
        }
        yaml.set("stashes.$uidStr", null)
        SafeStorage.saveYamlAsync(backupFile, yaml)
    }

    private fun saveBackupAsync() {
        if (!::backupFile.isInitialized) return
        val yaml = YamlConfiguration()
        for ((uuid, st) in stashed) {
            val base = "stashes.$uuid"
            for (i in st.storage.indices) {
                st.storage[i]?.let { yaml.set("$base.slot_$i", it) }
            }
            st.offHand?.let { yaml.set("$base.offhand", it) }
        }
        SafeStorage.saveYamlAsync(backupFile, yaml)
    }
}
