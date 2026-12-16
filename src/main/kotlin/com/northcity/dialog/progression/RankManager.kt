package com.northcity.dialog.progression

import com.northcity.dialog.phone.NotificationKind
import com.northcity.dialog.phone.PhoneNotificationManager
import com.northcity.dialog.util.SafeStorage
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.title.Title
import org.bukkit.Bukkit
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.io.File
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class StreetRank(
    val id: String,
    val displayName: String,
    val requiredXp: Int,
    val color: TextColor,
    val unlocksSummary: String
) {
    STREET_RAT_1("street_rat_1", "Street Rat I", 0, TextColor.color(0x94A3B8), "Starter Gear, OG Kush, Dan's Hardware & Gas-Mart"),
    STREET_RAT_2("street_rat_2", "Street Rat II", 200, TextColor.color(0x94A3B8), "Benji Coleman (Dealer)"),
    STREET_RAT_3("street_rat_3", "Street Rat III", 450, TextColor.color(0x94A3B8), "Jar (5x), PGR & Speed Grow"),
    STREET_RAT_4("street_rat_4", "Street Rat IV", 750, TextColor.color(0x94A3B8), "Sour Diesel Seed, Long-Life Soil & Fertilizer"),
    STREET_RAT_5("street_rat_5", "Street Rat V", 1100, TextColor.color(0xCBD5E1), "Electric Plant Trimmers & Pot Sprinkler"),

    HOODLUM_1("hoodlum_1", "Hoodlum I", 1500, TextColor.color(0x4ADE80), "Mixing Station, Low-Quality Pseudo & Molly Presley"),
    HOODLUM_2("hoodlum_2", "Hoodlum II", 2000, TextColor.color(0x4ADE80), "Green Crack Seed & Soil Pourer"),
    HOODLUM_3("hoodlum_3", "Hoodlum III", 2600, TextColor.color(0x4ADE80), "Extra Long-Life Soil & Air Pot"),
    HOODLUM_4("hoodlum_4", "Hoodlum IV", 3300, TextColor.color(0x4ADE80), "Granddaddy Purple Seed"),
    HOODLUM_5("hoodlum_5", "Hoodlum V", 4100, TextColor.color(0x4ADE80), "Packaging Station Mk II & Laundromat Access"),

    HUSTLER_1("hustler_1", "Hustler I", 5000, TextColor.color(0x58C4F6), "Chemistry Station, Lab Oven & Brad Crosby"),
    HUSTLER_2("hustler_2", "Hustler II", 6200, TextColor.color(0x58C4F6), "Revolver & Post Office Laundering"),
    HUSTLER_3("hustler_3", "Hustler III", 7600, TextColor.color(0x58C4F6), "Standard Pseudo & Brick Press"),
    HUSTLER_4("hustler_4", "Hustler IV", 9200, TextColor.color(0x58C4F6), "Lightweight & Cruiser Skateboards"),
    HUSTLER_5("hustler_5", "Hustler V", 11000, TextColor.color(0x58C4F6), "Mixing Station Mk II"),

    BAGMAN_1("bagman_1", "Bagman I", 13200, TextColor.color(0xC87DFF), "Jane Lucero (Dealer) & Car Wash Laundering"),
    BAGMAN_2("bagman_2", "Bagman II", 15800, TextColor.color(0xC87DFF), "M1911 Pistol & Tactical Vest"),
    BAGMAN_3("bagman_3", "Bagman III", 18800, TextColor.color(0xC87DFF), "Big Sprinkler (3x3 Auto-Watering)"),
    BAGMAN_4("bagman_4", "Bagman IV", 22200, TextColor.color(0xC87DFF), "Golden Skateboard"),
    BAGMAN_5("bagman_5", "Bagman V", 26000, TextColor.color(0xC87DFF), "High-Quality Pseudo"),

    ENFORCER_1("enforcer_1", "Enforcer I", 31000, TextColor.color(0xFB923C), "Coca Seed, Cauldron & Salvador Moreno"),
    ENFORCER_2("enforcer_2", "Enforcer II", 37000, TextColor.color(0xFB923C), "Taco Ticklers Laundering Empire"),
    ENFORCER_3("enforcer_3", "Enforcer III", 44000, TextColor.color(0xFB923C), "High-Tier Street Respect"),

    BARON_1("baron_1", "Baron I", 54000, TextColor.color(0xFCC860), "North City Syndicate Status"),
    BARON_2("baron_2", "Baron II", 68000, TextColor.color(0xFCC860), "Luxury Elite Network"),

    KINGPIN("kingpin", "Kingpin", 85000, TextColor.color(0xFACC15), "Maximum Rank — Ruler of North City!");

    fun next(): StreetRank? = entries.getOrNull(ordinal + 1)

    companion object {
        fun forXp(xp: Int): StreetRank {
            var best = STREET_RAT_1
            for (r in entries) {
                if (xp >= r.requiredXp) best = r else break
            }
            return best
        }

        fun parse(raw: String?): StreetRank? {
            if (raw.isNullOrBlank()) return null
            val norm = raw.trim().lowercase().replace(" ", "_").replace("-", "_")
            return entries.firstOrNull {
                it.id == norm ||
                    it.name.equals(norm, ignoreCase = true) ||
                    it.displayName.equals(raw.trim(), ignoreCase = true)
            }
        }
    }
}

data class PlayerRankProfile(
    var xp: Int = 0,
    var introCompleted: Boolean = false,
    var introInProgress: Boolean = false,
    val pendingUnlockRanks: MutableList<String> = mutableListOf()
)

object RankManager {
    private val profiles = ConcurrentHashMap<UUID, PlayerRankProfile>()
    private lateinit var saveFile: File
    private val CINEMATIC_TITLE_FONT = Key.key("luxtw", "cinematic_title")
    private val CINEMATIC_SUB_FONT = Key.key("luxtw", "cinematic_sub")

    fun load(plugin: Plugin) {
        saveFile = File(plugin.dataFolder, "player_ranks.yml")
        profiles.clear()
        val yaml = SafeStorage.loadYaml(saveFile)
        val root = yaml.getConfigurationSection("players") ?: return
        for (uidStr in root.getKeys(false)) {
            val uuid = runCatching { UUID.fromString(uidStr) }.getOrNull() ?: continue
            val s = root.getConfigurationSection(uidStr) ?: continue
            val p = PlayerRankProfile(
                xp = s.getInt("xp", 0).coerceAtLeast(0),
                introCompleted = s.getBoolean("intro-done", false),
                introInProgress = s.getBoolean("intro-in-progress", false)
            )
            p.pendingUnlockRanks.addAll(s.getStringList("pending-unlocks"))
            profiles[uuid] = p
        }
    }

    fun save() {
        if (!::saveFile.isInitialized) return
        val yaml = YamlConfiguration()
        for ((uuid, p) in profiles) {
            yaml.set("players.$uuid.xp", p.xp)
            yaml.set("players.$uuid.intro-done", p.introCompleted)
            yaml.set("players.$uuid.intro-in-progress", p.introInProgress)
            yaml.set("players.$uuid.pending-unlocks", p.pendingUnlockRanks.toList())
        }
        SafeStorage.saveYamlAsync(saveFile, yaml)
    }

    private fun getOrCreate(uuid: UUID): PlayerRankProfile =
        profiles.computeIfAbsent(uuid) { PlayerRankProfile() }

    fun getXp(uuid: UUID): Int = getOrCreate(uuid).xp

    fun getRank(uuid: UUID): StreetRank = StreetRank.forXp(getXp(uuid))

    fun getNextRank(uuid: UUID): StreetRank? = getRank(uuid).next()

    fun getXpToNext(uuid: UUID): Int {
        val next = getNextRank(uuid) ?: return 0
        return (next.requiredXp - getXp(uuid)).coerceAtLeast(0)
    }

    fun getProgressPercent(uuid: UUID): Int {
        val cur = getRank(uuid)
        val next = cur.next() ?: return 100
        val span = (next.requiredXp - cur.requiredXp).coerceAtLeast(1)
        val gained = (getXp(uuid) - cur.requiredXp).coerceAtLeast(0)
        return ((gained * 100) / span).coerceIn(0, 100)
    }

    fun meetsRank(uuid: UUID, required: StreetRank?): Boolean {
        if (required == null) return true
        return getRank(uuid).ordinal >= required.ordinal
    }

    fun meetsRank(uuid: UUID, requiredId: String?): Boolean {
        val req = StreetRank.parse(requiredId) ?: return true
        return meetsRank(uuid, req)
    }

    /**
     * Master Schedule 1 Item -> Required StreetRank mapping (Synced with Schedule 1 Wiki!).
     * Enforced automatically across Shops, Phone Suppliers, Face-to-Face Suppliers & Dealers.
     */
    private val ITEM_RANK_REQUIREMENTS: Map<String, StreetRank> = mapOf(
        // Street Rat I (Starter — implicit default, listed key items for clarity)
        "og_kush_seed" to StreetRank.STREET_RAT_1,
        "plastic_pot" to StreetRank.STREET_RAT_1,
        "grow_tent" to StreetRank.STREET_RAT_1,
        "soil" to StreetRank.STREET_RAT_1,
        "watering_can" to StreetRank.STREET_RAT_1,
        "plant_trimmers" to StreetRank.STREET_RAT_1,
        "baggie" to StreetRank.STREET_RAT_1,
        "packaging_station" to StreetRank.STREET_RAT_1,
        "cuke" to StreetRank.STREET_RAT_1,
        "banana" to StreetRank.STREET_RAT_1,
        "paracetamol" to StreetRank.STREET_RAT_1,
        "donut" to StreetRank.STREET_RAT_1,
        "cheap_skateboard" to StreetRank.STREET_RAT_1,
        "baseball_bat" to StreetRank.STREET_RAT_1,

        // Street Rat II
        "moisture_preserving_pot" to StreetRank.STREET_RAT_2,
        "viagra" to StreetRank.STREET_RAT_2,
        "mouthwash" to StreetRank.STREET_RAT_2,
        "skateboard" to StreetRank.STREET_RAT_2,

        // Street Rat III
        "jar" to StreetRank.STREET_RAT_3,
        "pgr" to StreetRank.STREET_RAT_3,
        "speed_grow" to StreetRank.STREET_RAT_3,
        "flu_medicine" to StreetRank.STREET_RAT_3,
        "gasoline" to StreetRank.STREET_RAT_3,
        "drying_rack" to StreetRank.STREET_RAT_3,
        "halogen_grow_light" to StreetRank.STREET_RAT_3,
        "suspension_rack" to StreetRank.STREET_RAT_3,
        "frying_pan" to StreetRank.STREET_RAT_3,

        // Street Rat IV
        "sour_diesel_seed" to StreetRank.STREET_RAT_4,
        "long_life_soil" to StreetRank.STREET_RAT_4,
        "fertilizer" to StreetRank.STREET_RAT_4,
        "energy_drink" to StreetRank.STREET_RAT_4,
        "motor_oil" to StreetRank.STREET_RAT_4,

        // Street Rat V
        "electric_plant_trimmers" to StreetRank.STREET_RAT_5,
        "pot_sprinkler" to StreetRank.STREET_RAT_5,
        "mega_bean" to StreetRank.STREET_RAT_5,
        "chili" to StreetRank.STREET_RAT_5,
        "led_grow_light" to StreetRank.STREET_RAT_5,
        "machete" to StreetRank.STREET_RAT_5,

        // Hoodlum I - V
        "mixing_station" to StreetRank.HOODLUM_1,
        "low_quality_pseudo" to StreetRank.HOODLUM_1,
        "battery" to StreetRank.HOODLUM_1,
        "iodine" to StreetRank.HOODLUM_1,
        "green_crack_seed" to StreetRank.HOODLUM_2,
        "soil_pourer" to StreetRank.HOODLUM_2,
        "addy" to StreetRank.HOODLUM_2,
        "horse_semen" to StreetRank.HOODLUM_2,
        "extra_long_life_soil" to StreetRank.HOODLUM_3,
        "air_pot" to StreetRank.HOODLUM_3,
        "full_spectrum_grow_light" to StreetRank.HOODLUM_3,
        "granddaddy_purple_seed" to StreetRank.HOODLUM_4,
        "packaging_station_mk2" to StreetRank.HOODLUM_5,

        // Hustler I - V
        "chemistry_station" to StreetRank.HUSTLER_1,
        "lab_oven" to StreetRank.HUSTLER_1,
        "acid" to StreetRank.HUSTLER_1,
        "phosphorus" to StreetRank.HUSTLER_1,
        "revolver" to StreetRank.HUSTLER_2,
        "revolver_cylinder" to StreetRank.HUSTLER_2,
        "pseudo" to StreetRank.HUSTLER_3,
        "brick_press" to StreetRank.HUSTLER_3,
        "lightweight_skateboard" to StreetRank.HUSTLER_4,
        "cruiser" to StreetRank.HUSTLER_4,
        "mixing_station_mk2" to StreetRank.HUSTLER_5,

        // Bagman I - V
        "m1911" to StreetRank.BAGMAN_2,
        "m1911_magazine" to StreetRank.BAGMAN_2,
        "tactical_vest" to StreetRank.BAGMAN_2,
        "big_sprinkler" to StreetRank.BAGMAN_3,
        "golden_skateboard" to StreetRank.BAGMAN_4,
        "high_quality_pseudo" to StreetRank.BAGMAN_5,

        // Enforcer I
        "coca_seed" to StreetRank.ENFORCER_1,
        "cauldron" to StreetRank.ENFORCER_1
    )

    fun requiredRankForItem(catalogId: String?): StreetRank {
        if (catalogId.isNullOrBlank()) return StreetRank.STREET_RAT_1
        return ITEM_RANK_REQUIREMENTS[catalogId.trim().lowercase()] ?: StreetRank.STREET_RAT_1
    }

    fun itemsUnlockedAt(rank: StreetRank): List<String> =
        ITEM_RANK_REQUIREMENTS.entries.filter { it.value == rank }.map { it.key }

    fun hasPendingUnlockPopups(uuid: UUID): Boolean =
        getOrCreate(uuid).pendingUnlockRanks.isNotEmpty()

    fun popPendingUnlockRanks(uuid: UUID): List<StreetRank> {
        val prof = getOrCreate(uuid)
        if (prof.pendingUnlockRanks.isEmpty()) return emptyList()
        val parsed = prof.pendingUnlockRanks.mapNotNull { StreetRank.parse(it) }.distinct().sortedBy { it.ordinal }
        prof.pendingUnlockRanks.clear()
        save()
        return parsed
    }

    fun canPlayerUseItem(player: Player, catalogId: String?, explicitRank: StreetRank? = null): Boolean {
        if (!com.northcity.dialog.config.DialogConfig.economy.enforceItemRanks) return true
        val req = explicitRank ?: requiredRankForItem(catalogId)
        return meetsRank(player.uniqueId, req)
    }

    fun isIntroCompleted(uuid: UUID): Boolean = getOrCreate(uuid).introCompleted

    fun isIntroInProgress(uuid: UUID): Boolean = getOrCreate(uuid).introInProgress

    fun setIntroInProgress(uuid: UUID, inProgress: Boolean) {
        getOrCreate(uuid).introInProgress = inProgress
        save()
    }

    fun setIntroCompleted(uuid: UUID, completed: Boolean) {
        val prof = getOrCreate(uuid)
        prof.introCompleted = completed
        if (completed) prof.introInProgress = false
        save()
    }

    fun setXp(player: Player, newXp: Int) {
        val prof = getOrCreate(player.uniqueId)
        val oldRank = StreetRank.forXp(prof.xp)
        prof.xp = newXp.coerceAtLeast(0)
        val newRank = StreetRank.forXp(prof.xp)
        save()
        if (newRank.ordinal > oldRank.ordinal) {
            queueRankUnlocks(prof, oldRank, newRank)
            save()
            announceRankUp(player, newRank)
            RankUnlockMenuManager.onNewRanksQueued(player)
        }
    }

    fun setRank(player: Player, rank: StreetRank) {
        setXp(player, rank.requiredXp)
    }

    fun addXp(player: Player, amount: Int, reason: String = "") {
        if (amount <= 0) return
        val prof = getOrCreate(player.uniqueId)
        val oldRank = StreetRank.forXp(prof.xp)
        prof.xp += amount
        val newRank = StreetRank.forXp(prof.xp)
        if (newRank.ordinal > oldRank.ordinal) {
            queueRankUnlocks(prof, oldRank, newRank)
        }
        save()

        val reasonTxt = if (reason.isNotBlank()) " ($reason)" else ""
        player.sendMessage(
            Component.text("[+$amount XP] ", TextColor.color(0xFCC860), TextDecoration.BOLD)
                .append(Component.text("${newRank.displayName}$reasonTxt", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
        )

        if (newRank.ordinal > oldRank.ordinal) {
            announceRankUp(player, newRank)
            RankUnlockMenuManager.onNewRanksQueued(player)
        }
    }

    private fun queueRankUnlocks(prof: PlayerRankProfile, oldRank: StreetRank, newRank: StreetRank) {
        for (ord in (oldRank.ordinal + 1)..newRank.ordinal) {
            val r = StreetRank.entries.getOrNull(ord) ?: continue
            if (r.id !in prof.pendingUnlockRanks) {
                prof.pendingUnlockRanks.add(r.id)
            }
        }
    }

    fun resetPlayer(uuid: UUID) {
        profiles[uuid] = PlayerRankProfile(xp = 0, introCompleted = false, introInProgress = false)
        save()
    }

    private fun announceRankUp(player: Player, rank: StreetRank) {
        runCatching {
            val s = Sound.sound(Key.key("luxtw:rank.up"), Sound.Source.MASTER, 0.85f, 1.0f)
            player.playSound(s, Sound.Emitter.self())
        }
        player.showTitle(
            Title.title(
                Component.text("RANK UP: ${rank.displayName.uppercase()}", rank.color).font(CINEMATIC_TITLE_FONT),
                Component.text("Unlocked: ${rank.unlocksSummary}", NamedTextColor.WHITE).font(CINEMATIC_SUB_FONT),
                Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(3200), Duration.ofMillis(600))
            )
        )
        PhoneNotificationManager.pushNotification(
            playerUuid = player.uniqueId,
            kind = NotificationKind.INFO,
            sender = "North City Rep",
            title = "Promoted to ${rank.displayName}!",
            body = "New unlocks: ${rank.unlocksSummary}."
        )
    }

    fun allRankIds(): List<String> = StreetRank.entries.map { it.id }
}
