package com.northcity.dialog.phone

import com.northcity.dialog.farming.StrainType
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object ProductCatalogManager {
    private val playerProducts = ConcurrentHashMap<UUID, LinkedHashMap<String, PlayerProductEntry>>()
    private lateinit var saveFile: File

    // Deterministic Schedule 1-style mix adjectives mapped by mixer effect!
    private val EFFECT_PREFIX = mapOf(
        "Energizing" to "Hyper",
        "Gingeritis" to "Ginger",
        "Sneaky" to "Shadow",
        "Calorie-Dense" to "Sweet",
        "Tropic Thunder" to "Tropic",
        "Balding" to "Chrome",
        "Sedating" to "Dream",
        "Toxic" to "Venom",
        "Athletic" to "Turbo",
        "Slippery" to "Slick",
        "Foggy" to "Haze",
        "Spicy" to "Blaze",
        "Bright-Eyed" to "Neon",
        "Jennerising" to "Glam",
        "Thought-Provoking" to "Zen",
        "Long Faced" to "Wild"
    )

    private val STRAIN_SUFFIX = mapOf(
        StrainType.OG_KUSH to "Kush",
        StrainType.SOUR_DIESEL to "Diesel",
        StrainType.GREEN_CRACK to "Crack",
        StrainType.GRANDDADDY_PURPLE to "Purp"
    )

    fun load(plugin: Plugin) {
        saveFile = File(plugin.dataFolder, "player_products.yml")
        playerProducts.clear()
        val yaml = com.northcity.dialog.util.SafeStorage.loadYaml(saveFile)
        val root = yaml.getConfigurationSection("players") ?: return
        for (uuidStr in root.getKeys(false)) {
            val uuid = runCatching { UUID.fromString(uuidStr) }.getOrNull() ?: continue
            val map = createDefaultMap()
            val pSec = root.getConfigurationSection(uuidStr) ?: continue
            for (safeKey in pSec.getKeys(false)) {
                val s = pSec.getConfigurationSection(safeKey) ?: continue
                val pid = s.getString("id") ?: continue
                val strain = StrainType.parse(s.getString("strain")) ?: continue
                val isMix = s.getBoolean("custom-mix", false)
                val listed = s.getBoolean("listed", false)
                if (!isMix && map.containsKey(pid)) {
                    map[pid]?.listed = listed
                } else if (isMix) {
                    map[pid] = PlayerProductEntry(
                        productId = pid,
                        displayName = s.getString("name") ?: pid,
                        baseStrain = strain,
                        isCustomMix = true,
                        mixerId = s.getString("mixer-id"),
                        mixerName = s.getString("mixer-name"),
                        mixerEffect = s.getString("mixer-effect"),
                        valueMultiplier = s.getDouble("value-mult", 1.5),
                        listed = listed
                    )
                }
            }
            playerProducts[uuid] = map
        }
    }

    fun save() {
        if (!::saveFile.isInitialized) return
        val yaml = YamlConfiguration()
        for ((uuid, map) in playerProducts) {
            for ((pid, entry) in map) {
                val safeKey = pid.replace(":", "__").replace(".", "_")
                val p = "players.$uuid.$safeKey"
                yaml.set("$p.id", entry.productId)
                yaml.set("$p.name", entry.displayName)
                yaml.set("$p.strain", entry.baseStrain.id)
                yaml.set("$p.custom-mix", entry.isCustomMix)
                yaml.set("$p.mixer-id", entry.mixerId)
                yaml.set("$p.mixer-name", entry.mixerName)
                yaml.set("$p.mixer-effect", entry.mixerEffect)
                yaml.set("$p.value-mult", entry.valueMultiplier)
                yaml.set("$p.listed", entry.listed)
            }
        }
        com.northcity.dialog.util.SafeStorage.saveYamlAsync(saveFile, yaml)
    }

    private fun createDefaultMap(): LinkedHashMap<String, PlayerProductEntry> {
        val map = LinkedHashMap<String, PlayerProductEntry>()
        for (st in StrainType.entries) {
            map[st.id] = PlayerProductEntry(
                productId = st.id,
                displayName = st.displayName,
                baseStrain = st,
                isCustomMix = false,
                valueMultiplier = 1.0,
                listed = false
            )
        }
        return map
    }

    fun resetPlayer(uuid: UUID) {
        playerProducts[uuid] = createDefaultMap()
        save()
    }

    fun getProducts(uuid: UUID): List<PlayerProductEntry> =
        playerProducts.computeIfAbsent(uuid) { createDefaultMap() }.values.toList()

    fun getListedProducts(uuid: UUID): List<PlayerProductEntry> =
        getProducts(uuid).filter { it.listed }

    fun toggleListed(uuid: UUID, productId: String): Boolean? {
        val map = playerProducts.computeIfAbsent(uuid) { createDefaultMap() }
        val entry = map[productId] ?: return null
        entry.listed = !entry.listed
        save()
        return entry.listed
    }

    fun generateMixName(strain: StrainType, mixerEffect: String?): String {
        val prefix = EFFECT_PREFIX[mixerEffect] ?: "Supreme"
        val suffix = STRAIN_SUFFIX[strain] ?: strain.displayName
        return "$prefix $suffix"
    }

    /**
     * Called automatically when a player collects a newly mixed batch from a Mixing Station!
     * Saves the recipe & unlocks the new product inside the player's Phone Products App.
     */
    fun discoverCustomMix(
        player: Player,
        strain: StrainType,
        mixerId: String,
        mixerName: String,
        mixerEffect: String
    ): PlayerProductEntry {
        val pid = "mix:${strain.id}:${mixerId.lowercase()}"
        val map = playerProducts.computeIfAbsent(player.uniqueId) { createDefaultMap() }
        val existing = map[pid]
        if (existing != null) return existing

        val mixName = generateMixName(strain, mixerEffect)
        val created = PlayerProductEntry(
            productId = pid,
            displayName = mixName,
            baseStrain = strain,
            isCustomMix = true,
            mixerId = mixerId.lowercase(),
            mixerName = mixerName,
            mixerEffect = mixerEffect,
            valueMultiplier = 1.5,
            listed = false
        )
        map[pid] = created
        save()

        PhoneNotificationManager.pushNotification(
            playerUuid = player.uniqueId,
            kind = NotificationKind.INFO,
            sender = "Products App",
            title = "New Mix Discovered: $mixName",
            body = "Recipe saved: ${strain.displayName} + $mixerName ($mixerEffect). Open Products App to list it for sale!"
        )
        return created
    }
}
