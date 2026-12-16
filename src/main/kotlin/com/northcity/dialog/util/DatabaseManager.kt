package com.northcity.dialog.util

import com.northcity.dialog.config.DialogConfig
import org.bukkit.plugin.Plugin
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object DatabaseManager {
    private var pluginRef: Plugin? = null
    private var connection: Connection? = null
    private var writerExecutor: ExecutorService? = null

    @Volatile
    private var activeType: String = "yaml"

    @Volatile
    private var tableName: String = "nc_data_store"

    @Volatile
    private var shuttingDown: Boolean = false

    fun isConnected(): Boolean {
        val c = connection ?: return false
        return runCatching { !c.isClosed }.getOrDefault(false)
    }

    fun engineLabel(): String = when (activeType) {
        "sqlite" -> "SQLite (WAL)"
        "mysql" -> "MySQL / MariaDB"
        else -> "YAML Fallback"
    }

    fun init(plugin: Plugin) {
        this.pluginRef = plugin
        this.shuttingDown = false
        val cfg = DialogConfig.database
        val prefix = cfg.tablePrefix.ifBlank { "nc_" }
        this.tableName = "${prefix}data_store"

        if (cfg.type == "yaml") {
            activeType = "yaml"
            plugin.logger.info("[Database] Configured to use YAML storage mode.")
            return
        }

        val ok = when (cfg.type) {
            "mysql", "mariadb" -> connectMySql(plugin, cfg.host, cfg.port, cfg.database, cfg.username, cfg.password, cfg.useSsl)
            else -> connectSqlite(plugin, File(plugin.dataFolder, cfg.sqliteFile))
        }

        if (ok) {
            writerExecutor = Executors.newSingleThreadExecutor { r ->
                Thread(r, "NorthCity-DB-Writer").apply { isDaemon = true }
            }
            ensureSchema()
            plugin.logger.info("[Database] Connected cleanly using ${engineLabel()} (table: $tableName).")
        } else {
            activeType = "yaml"
            plugin.logger.warning("[Database] Could not initialize ${cfg.type} driver; falling back to atomic YAML storage.")
        }
    }

    private fun connectSqlite(plugin: Plugin, dbFile: File): Boolean {
        return runCatching {
            Class.forName("org.sqlite.JDBC")
            dbFile.parentFile?.mkdirs()
            val conn = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
            conn.createStatement().use { st ->
                st.execute("PRAGMA journal_mode=WAL;")
                st.execute("PRAGMA synchronous=NORMAL;")
                st.execute("PRAGMA temp_store=MEMORY;")
                st.execute("PRAGMA busy_timeout=5000;")
            }
            connection = conn
            activeType = "sqlite"
            true
        }.onFailure { ex ->
            plugin.logger.warning("[Database] SQLite init failed: ${ex.message}")
        }.getOrDefault(false)
    }

    private fun connectMySql(
        plugin: Plugin,
        host: String,
        port: Int,
        db: String,
        user: String,
        pass: String,
        useSsl: Boolean
    ): Boolean {
        return runCatching {
            runCatching { Class.forName("com.mysql.cj.jdbc.Driver") }
                .onFailure { Class.forName("com.mysql.jdbc.Driver") }
            val url = "jdbc:mysql://$host:$port/$db?useSSL=$useSsl&autoReconnect=true&useUnicode=true&characterEncoding=utf8"
            connection = DriverManager.getConnection(url, user, pass)
            activeType = "mysql"
            true
        }.onFailure { ex ->
            plugin.logger.warning("[Database] MySQL init failed: ${ex.message}")
        }.getOrDefault(false)
    }

    @Synchronized
    private fun ensureConnection(): Connection? {
        val c = connection
        if (c != null && runCatching { !c.isClosed && (activeType == "sqlite" || c.isValid(2)) }.getOrDefault(false)) {
            return c
        }
        val p = pluginRef ?: return null
        val cfg = DialogConfig.database
        if (activeType == "mysql") {
            if (connectMySql(p, cfg.host, cfg.port, cfg.database, cfg.username, cfg.password, cfg.useSsl)) {
                return connection
            }
        } else if (activeType == "sqlite") {
            if (connectSqlite(p, File(p.dataFolder, cfg.sqliteFile))) {
                return connection
            }
        }
        return null
    }

    @Synchronized
    private fun ensureSchema() {
        val conn = ensureConnection() ?: return
        val sql = if (activeType == "mysql") {
            "CREATE TABLE IF NOT EXISTS $tableName (" +
                "store_key VARCHAR(96) NOT NULL PRIMARY KEY, " +
                "payload LONGTEXT NOT NULL, " +
                "updated_at BIGINT NOT NULL" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;"
        } else {
            "CREATE TABLE IF NOT EXISTS $tableName (" +
                "store_key TEXT NOT NULL PRIMARY KEY, " +
                "payload TEXT NOT NULL, " +
                "updated_at INTEGER NOT NULL" +
                ");"
        }
        runCatching {
            conn.createStatement().use { it.execute(sql) }
        }
    }

    @Synchronized
    fun readStoreSync(storeKey: String): String? {
        if (!isConnected()) return null
        val conn = ensureConnection() ?: return null
        return runCatching {
            conn.prepareStatement("SELECT payload FROM $tableName WHERE store_key = ?").use { ps ->
                ps.setString(1, storeKey)
                ps.executeQuery().use { rs ->
                    if (rs.next()) rs.getString(1) else null
                }
            }
        }.getOrNull()
    }

    @Synchronized
    fun writeStoreSync(storeKey: String, payload: String): Boolean {
        val conn = ensureConnection() ?: return false
        val sql = if (activeType == "mysql") {
            "INSERT INTO $tableName (store_key, payload, updated_at) VALUES (?, ?, ?) " +
                "ON DUPLICATE KEY UPDATE payload = VALUES(payload), updated_at = VALUES(updated_at)"
        } else {
            "INSERT INTO $tableName (store_key, payload, updated_at) VALUES (?, ?, ?) " +
                "ON CONFLICT(store_key) DO UPDATE SET payload = excluded.payload, updated_at = excluded.updated_at"
        }
        return runCatching {
            conn.prepareStatement(sql).use { ps ->
                ps.setString(1, storeKey)
                ps.setString(2, payload)
                ps.setLong(3, System.currentTimeMillis())
                ps.executeUpdate()
            }
            true
        }.getOrDefault(false)
    }

    fun writeStoreAsync(storeKey: String, payload: String) {
        if (!isConnected()) return
        val exec = writerExecutor
        if (shuttingDown || exec == null || exec.isShutdown) {
            writeStoreSync(storeKey, payload)
            return
        }
        exec.execute {
            writeStoreSync(storeKey, payload)
        }
    }

    @Synchronized
    fun storeCount(): Int {
        if (!isConnected()) return 0
        val conn = ensureConnection() ?: return 0
        return runCatching {
            conn.createStatement().use { st ->
                st.executeQuery("SELECT COUNT(*) FROM $tableName").use { rs ->
                    if (rs.next()) rs.getInt(1) else 0
                }
            }
        }.getOrDefault(0)
    }

    @Synchronized
    fun listStoreKeys(): List<String> {
        if (!isConnected()) return emptyList()
        val conn = ensureConnection() ?: return emptyList()
        return runCatching {
            val out = mutableListOf<String>()
            conn.createStatement().use { st ->
                st.executeQuery("SELECT store_key FROM $tableName ORDER BY store_key ASC").use { rs ->
                    while (rs.next()) out.add(rs.getString(1))
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    fun shutdown() {
        shuttingDown = true
        writerExecutor?.let { exec ->
            exec.shutdown()
            runCatching { exec.awaitTermination(5, TimeUnit.SECONDS) }
        }
        writerExecutor = null
        synchronized(this) {
            runCatching { connection?.close() }
            connection = null
        }
    }
}
