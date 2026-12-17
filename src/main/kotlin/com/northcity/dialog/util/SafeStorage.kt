package com.northcity.dialog.util

import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Display
import org.bukkit.entity.Entity
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import java.io.File
import java.io.StringReader
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

object SafeStorage {
    private val fileLocks = ConcurrentHashMap<String, Any>()
    private var pluginRef: Plugin? = null

    @Volatile
    private var shuttingDown: Boolean = false

    lateinit var managedDisplayKey: NamespacedKey
        private set

    fun init(plugin: Plugin) {
        this.pluginRef = plugin
        this.shuttingDown = false
        this.managedDisplayKey = NamespacedKey(plugin, "nc_managed_display")
    }

    fun markShuttingDown() {
        shuttingDown = true
    }

    fun tagManagedDisplay(entity: Entity) {
        if (!::managedDisplayKey.isInitialized) return
        entity.isPersistent = false
        entity.persistentDataContainer.set(managedDisplayKey, PersistentDataType.BYTE, 1.toByte())
    }

    fun sweepOrphanedDisplays(): Int {
        if (!::managedDisplayKey.isInitialized) return 0
        var removed = 0
        for (world in Bukkit.getWorlds()) {
            for (entity in world.getEntitiesByClass(Display::class.java)) {
                if (entity.persistentDataContainer.has(managedDisplayKey, PersistentDataType.BYTE)) {
                    entity.remove()
                    removed++
                }
            }
        }
        return removed
    }

    fun storeKeyFor(file: File): String =
        file.name.removeSuffix(".yml").lowercase().replace(Regex("[^a-z0-9_-]"), "_")

    /**
     * Unified loader: reads from SQLite/MySQL first when DatabaseManager is connected.
     * If the DB does not have this store yet and a legacy YAML file exists on disk,
     * automatically migrates the YAML file into the database on first load!
     */
    fun loadYaml(file: File, customStoreKey: String? = null): YamlConfiguration {
        val key = customStoreKey ?: storeKeyFor(file)
        if (DatabaseManager.isConnected()) {
            val raw = DatabaseManager.readStoreSync(key)
            if (raw != null) {
                return runCatching { YamlConfiguration.loadConfiguration(StringReader(raw)) }
                    .getOrElse { YamlConfiguration() }
            }
            if (file.exists()) {
                val legacy = YamlConfiguration.loadConfiguration(file)
                val dumped = runCatching { legacy.saveToString() }.getOrNull()
                if (!dumped.isNullOrBlank()) {
                    DatabaseManager.writeStoreSync(key, dumped)
                    pluginRef?.logger?.info("[Database] Migrated legacy '${file.name}' into ${DatabaseManager.engineLabel()} (key='$key').")
                }
                return legacy
            }
            return YamlConfiguration()
        }
        return if (file.exists()) YamlConfiguration.loadConfiguration(file) else YamlConfiguration()
    }

    /**
     * Unified saver: writes asynchronously to SQLite/MySQL when connected (zero disk YAML churn!),
     * or atomically to YAML file when in YAML mode or DB disconnected.
     */
    fun saveYamlAsync(file: File, yaml: YamlConfiguration, customStoreKey: String? = null) {
        val serialized = runCatching { yaml.saveToString() }.getOrNull() ?: return
        val key = customStoreKey ?: storeKeyFor(file)

        if (DatabaseManager.isConnected()) {
            DatabaseManager.writeStoreAsync(key, serialized)
            return
        }

        val plugin = pluginRef
        if (shuttingDown || plugin == null || !plugin.isEnabled) {
            writeAtomic(file, serialized)
            return
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, Runnable {
            writeAtomic(file, serialized)
        })
    }

    /**
     * Forces migration of all existing player/world YAML data files in plugin.dataFolder into the connected DB.
     */
    fun migrateAllLegacyYamls(dataFolder: File): Int {
        if (!DatabaseManager.isConnected()) return 0
        val dataFiles = listOf(
            "player_objectives.yml",
            "player_products.yml",
            "phone_notifications.yml",
            "player_customers.yml",
            "player_orders.yml",
            "player_dealers.yml",
            "supplier_trust.yml",
            "stash_drops.yml",
            "npc_trust.yml",
            "farming_pots.yml",
            "farming_automation.yml",
            "property_machines.yml",
            "plant_furniture.yml",
            "aerial_recovery.yml",
            "dialog_stash_recovery.yml",
            "player_ranks.yml",
            "player_bank.yml",
            "atms.yml",
            "supplier_pay_stashes.yml",
            "supplier_debts.yml",
            "supplier_pay_slots.yml",
            "fancy_npcs_links.yml",
            "player_inv_locks.yml",
            "phone_inv_backup.yml",
            "player_dealer_unlocks.yml",
            "player_times.yml"
        )
        var migrated = 0
        for (name in dataFiles) {
            val f = File(dataFolder, name)
            if (!f.exists()) continue
            val key = storeKeyFor(f)
            val yaml = YamlConfiguration.loadConfiguration(f)
            val dumped = runCatching { yaml.saveToString() }.getOrNull() ?: continue
            if (DatabaseManager.writeStoreSync(key, dumped)) {
                migrated++
            }
        }
        return migrated
    }

    private fun writeAtomic(file: File, content: String) {
        val lock = fileLocks.computeIfAbsent(file.absolutePath) { Any() }
        synchronized(lock) {
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(content, Charsets.UTF_8)
                try {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: Exception) {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
    }
}
