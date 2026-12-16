package com.northcity.dialog.farming

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin

enum class StrainType(
    val id: String,
    val displayName: String,
    val color: TextColor,
    val seedCmd: Int,
    val budCmd: Int,
    val bagCmd: Int,
    val jarCmd: Int,
    val stageCmdBase: Int,
    val growSeconds: Int,
    val baseYieldMin: Int,
    val baseYieldMax: Int,
    val seedPrice: Double,
    val baseStreetValue: Double,
    val baseEffect: String,
    val addictivenessPct: Int
) {
    OG_KUSH(
        id = "og_kush",
        displayName = "OG Kush",
        color = TextColor.color(0x7CD676),
        seedCmd = 1001, budCmd = 1101, bagCmd = 1201, jarCmd = 1212, stageCmdBase = 1601,
        growSeconds = 90, baseYieldMin = 5, baseYieldMax = 8,
        seedPrice = 30.0, baseStreetValue = 38.0, baseEffect = "Calming", addictivenessPct = 0
    ),
    SOUR_DIESEL(
        id = "sour_diesel",
        displayName = "Sour Diesel",
        color = TextColor.color(0xD0F26C),
        seedCmd = 1002, budCmd = 1102, bagCmd = 1202, jarCmd = 1213, stageCmdBase = 1611,
        growSeconds = 110, baseYieldMin = 5, baseYieldMax = 8,
        seedPrice = 35.0, baseStreetValue = 40.0, baseEffect = "Refreshing", addictivenessPct = 10
    ),
    GREEN_CRACK(
        id = "green_crack",
        displayName = "Green Crack",
        color = TextColor.color(0xFFA848),
        seedCmd = 1003, budCmd = 1103, bagCmd = 1203, jarCmd = 1214, stageCmdBase = 1621,
        growSeconds = 125, baseYieldMin = 6, baseYieldMax = 9,
        seedPrice = 40.0, baseStreetValue = 43.0, baseEffect = "Energizing", addictivenessPct = 34
    ),
    GRANDDADDY_PURPLE(
        id = "granddaddy_purple",
        displayName = "Granddaddy Purple",
        color = TextColor.color(0xC692FA),
        seedCmd = 1004, budCmd = 1104, bagCmd = 1204, jarCmd = 1215, stageCmdBase = 1631,
        growSeconds = 145, baseYieldMin = 6, baseYieldMax = 9,
        seedPrice = 45.0, baseStreetValue = 44.0, baseEffect = "Sedating", addictivenessPct = 0
    );

    fun cmdForStage(stage: Int): Int = stageCmdBase + (stage.coerceIn(1, 5) - 1)

    companion object {
        fun parse(raw: String?): StrainType? {
            if (raw.isNullOrBlank()) return null
            val norm = raw.trim().lowercase().replace("-", "_")
            return entries.firstOrNull { it.id == norm || it.name.equals(norm, ignoreCase = true) }
        }
    }
}

enum class ProductRarity(
    val id: String,
    val displayName: String,
    val arabicTag: String,
    val color: TextColor,
    val valueMultiplier: Double
) {
    TRASH("trash", "Trash", "ضعيف", TextColor.color(0x94A3B8), 0.6),
    POOR("poor", "Poor", "منخفض", TextColor.color(0xF87171), 0.8),
    STANDARD("standard", "Standard", "عادي", TextColor.color(0x4ADE80), 1.0),
    PREMIUM("premium", "Premium", "فاخر", TextColor.color(0x38BDF8), 1.4),
    HEAVENLY("heavenly", "Heavenly", "فخم", TextColor.color(0xFACC15), 2.0);

    fun shift(steps: Int): ProductRarity {
        val nextOrd = (ordinal + steps).coerceIn(0, entries.lastIndex)
        return entries[nextOrd]
    }

    fun upgrade(steps: Int = 1): ProductRarity = shift(steps)

    companion object {
        fun parse(raw: String?): ProductRarity {
            if (raw.isNullOrBlank()) return STANDARD
            val norm = raw.trim().lowercase()
            return entries.firstOrNull { it.id == norm || it.name.equals(norm, ignoreCase = true) } ?: STANDARD
        }
    }
}

enum class SoilType(
    val id: String,
    val displayName: String,
    val maxUses: Int,
    val price: Double,
    val cmd: Int,
    val color: TextColor
) {
    BASIC("soil_basic", "Soil", 1, 10.0, 1302, TextColor.color(0xA3E635)),
    LONG_LIFE("soil_long_life", "Long-Life Soil", 2, 30.0, 1306, TextColor.color(0x38BDF8)),
    EXTRA_LONG_LIFE("soil_extra_long_life", "Extra Long-Life Soil", 3, 60.0, 1307, TextColor.color(0xFACC15));

    companion object {
        fun parse(raw: String?): SoilType? {
            if (raw.isNullOrBlank()) return null
            val norm = raw.trim().lowercase()
            return entries.firstOrNull { it.id == norm || it.name.equals(norm, ignoreCase = true) }
        }
    }
}

enum class AdditiveType(
    val id: String,
    val displayName: String,
    val price: Double,
    val cmd: Int,
    val color: TextColor
) {
    FERTILIZER("fertilizer", "Fertilizer", 30.0, 1303, TextColor.color(0x4ADE80)),
    PGR("pgr", "PGR", 30.0, 1308, TextColor.color(0xF472B6)),
    SPEED_GROW("speed_grow", "Speed Grow", 30.0, 1309, TextColor.color(0x38BDF8));
}

enum class CustomItemKind(val id: String) {
    GROW_POT("grow_pot"),
    GROW_TENT("grow_tent"),
    SOIL_BASIC("soil_basic"),
    SOIL_LONG_LIFE("soil_long_life"),
    SOIL_EXTRA_LONG_LIFE("soil_extra_long_life"),
    ADDITIVE_FERTILIZER("fertilizer"),
    ADDITIVE_PGR("pgr"),
    ADDITIVE_SPEED_GROW("speed_grow"),
    WATERING_CAN("watering_can"),
    HARVEST_CUTTER("harvest_cutter"),
    ELECTRIC_TRIMMERS("electric_trimmers"),
    SEED("seed"),
    BUD("bud"),
    BAGGIE_EMPTY("baggie_empty"),
    BAGGIE("baggie"),
    JAR_EMPTY("jar_empty"),
    JAR("jar"),
    POT_SPRINKLER("pot_sprinkler"),
    BIG_SPRINKLER("big_sprinkler"),
    SOIL_POURER("soil_pourer"),
    MACHINE_PACKAGING("machine_packaging"),
    MACHINE_MIXING("machine_mixing"),
    MACHINE_DRYING("machine_drying"),
    MIXER_CUKE("mixer_cuke"),
    MIXER_ENERGY_DRINK("mixer_energy_drink"),
    COCA_LEAF("coca_leaf"),
    CRYSTAL_SHARD("crystal_shard"),
    POWDER_ROCK("powder_rock")
}

object FarmingItems {
    lateinit var itemKindKey: NamespacedKey
        private set
    lateinit var strainKey: NamespacedKey
        private set
    lateinit var rarityKey: NamespacedKey
        private set
    lateinit var mixedKey: NamespacedKey
        private set

    fun init(plugin: Plugin) {
        itemKindKey = NamespacedKey(plugin, "nc_item_kind")
        strainKey = NamespacedKey(plugin, "nc_strain")
        rarityKey = NamespacedKey(plugin, "nc_rarity")
        mixedKey = NamespacedKey(plugin, "nc_mixed")
    }

    fun getKind(stack: ItemStack?): CustomItemKind? {
        if (stack == null || stack.type == Material.AIR) return null
        val raw = stack.itemMeta?.persistentDataContainer?.get(itemKindKey, PersistentDataType.STRING) ?: return null
        if (raw == "soil_premium") return CustomItemKind.ADDITIVE_FERTILIZER
        return CustomItemKind.entries.firstOrNull { it.id == raw }
    }

    fun getSoilType(stack: ItemStack?): SoilType? = when (getKind(stack)) {
        CustomItemKind.SOIL_BASIC -> SoilType.BASIC
        CustomItemKind.SOIL_LONG_LIFE -> SoilType.LONG_LIFE
        CustomItemKind.SOIL_EXTRA_LONG_LIFE -> SoilType.EXTRA_LONG_LIFE
        else -> null
    }

    fun getAdditiveType(stack: ItemStack?): AdditiveType? = when (getKind(stack)) {
        CustomItemKind.ADDITIVE_FERTILIZER -> AdditiveType.FERTILIZER
        CustomItemKind.ADDITIVE_PGR -> AdditiveType.PGR
        CustomItemKind.ADDITIVE_SPEED_GROW -> AdditiveType.SPEED_GROW
        else -> null
    }

    fun getStrain(stack: ItemStack?): StrainType? {
        val raw = stack?.itemMeta?.persistentDataContainer?.get(strainKey, PersistentDataType.STRING) ?: return null
        return StrainType.parse(raw)
    }

    fun getRarity(stack: ItemStack?): ProductRarity {
        val raw = stack?.itemMeta?.persistentDataContainer?.get(rarityKey, PersistentDataType.STRING)
        return ProductRarity.parse(raw)
    }

    fun isMixed(stack: ItemStack?): Boolean =
        stack?.itemMeta?.persistentDataContainer?.get(mixedKey, PersistentDataType.BYTE) == 1.toByte()

    @Suppress("DEPRECATION")
    private fun applyCmd(stack: ItemStack, cmd: Int) {
        stack.editMeta { it.setCustomModelData(cmd) }
    }

    fun createGrowPot(amount: Int = 1): ItemStack = ItemStack(Material.FLOWER_POT, amount).apply {
        applyCmd(this, 1301)
        editMeta { m ->
            m.displayName(Component.text("Grow Pot", TextColor.color(0xFCC860), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(
                listOf(
                    Component.text("Place inside your property to grow strains.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("1. Add Soil -> 2. Plant Seed -> 3. Water -> 4. Trim Buds", TextColor.color(0x58B8C2)).decoration(TextDecoration.ITALIC, false)
                )
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.GROW_POT.id)
        }
    }

    fun createGrowTent(amount: Int = 1): ItemStack = ItemStack(Material.FLOWER_POT, amount).apply {
        applyCmd(this, 1312)
        editMeta { m ->
            m.displayName(Component.text("Grow Tent", TextColor.color(0xC692FA), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(
                listOf(
                    Component.text("Small grow tent with built-in LED lighting & pot.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("⚡ Plants grow 35% faster (-1 Bud yield)", TextColor.color(0xFCC860)).decoration(TextDecoration.ITALIC, false),
                    Component.text("Hardware Store Value: $100", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                )
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.GROW_TENT.id)
        }
    }

    fun createSoil(type: SoilType, amount: Int = 1): ItemStack = ItemStack(Material.BONE_MEAL, amount).apply {
        applyCmd(this, type.cmd)
        val kind = when (type) {
            SoilType.BASIC -> CustomItemKind.SOIL_BASIC
            SoilType.LONG_LIFE -> CustomItemKind.SOIL_LONG_LIFE
            SoilType.EXTRA_LONG_LIFE -> CustomItemKind.SOIL_EXTRA_LONG_LIFE
        }
        editMeta { m ->
            m.displayName(Component.text(type.displayName, type.color, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(
                listOf(
                    Component.text("Right-click an empty Grow Pot / Grow Tent to fill it.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("Durability: ${type.maxUses} plant harvest(s) before expiring", type.color).decoration(TextDecoration.ITALIC, false),
                    Component.text("Hardware Store Value: $${type.price.toInt()}", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                )
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, kind.id)
        }
    }

    fun createSoil(premium: Boolean, amount: Int = 1): ItemStack =
        if (premium) createAdditive(AdditiveType.FERTILIZER, amount) else createSoil(SoilType.BASIC, amount)

    fun createAdditive(type: AdditiveType, amount: Int = 1): ItemStack = ItemStack(Material.BONE_MEAL, amount).apply {
        applyCmd(this, type.cmd)
        val (kind, desc, effectLine) = when (type) {
            AdditiveType.FERTILIZER -> Triple(
                CustomItemKind.ADDITIVE_FERTILIZER,
                "All-natural fertilizer applied to a soiled pot.",
                "Effect: +1 Bud Quality Tier (e.g. Standard -> Premium)"
            )
            AdditiveType.PGR -> Triple(
                CustomItemKind.ADDITIVE_PGR,
                "Plant Growth Regulator applied to a soiled pot.",
                "Effect: +4 Extra Buds Yield | -1 Quality Tier"
            )
            AdditiveType.SPEED_GROW -> Triple(
                CustomItemKind.ADDITIVE_SPEED_GROW,
                "Chemical growth booster applied to a planted pot.",
                "Effect: Instantly +50% Growth | -1 Quality Tier"
            )
        }
        editMeta { m ->
            m.displayName(Component.text(type.displayName, type.color, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(
                listOf(
                    Component.text(desc, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text(effectLine, type.color).decoration(TextDecoration.ITALIC, false),
                    Component.text("Hardware Store Value: $${type.price.toInt()}", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                )
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, kind.id)
        }
    }

    fun createWateringCan(): ItemStack = ItemStack(Material.BUCKET, 1).apply {
        applyCmd(this, 1304)
        editMeta { m ->
            m.displayName(Component.text("Watering Can", TextColor.color(0x38BDF8), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(
                listOf(
                    Component.text("Right-click a soiled Grow Pot / Tent to water it.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("Can be used before OR after planting seeds!", TextColor.color(0x58B8C2)).decoration(TextDecoration.ITALIC, false)
                )
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.WATERING_CAN.id)
        }
    }

    fun createHarvestCutter(): ItemStack = ItemStack(Material.SHEARS, 1).apply {
        applyCmd(this, 1305)
        editMeta { m ->
            m.displayName(Component.text("Plant Trimmers", TextColor.color(0xFCC860), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(
                listOf(
                    Component.text("Hold in your MAIN HAND and right-click mature plants", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("to clip and harvest grown Buds!", TextColor.color(0x4ADE80)).decoration(TextDecoration.ITALIC, false),
                    Component.text("Hardware Store Value: $10", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                )
            )
            m.isUnbreakable = true
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.HARVEST_CUTTER.id)
        }
    }

    fun createElectricTrimmers(): ItemStack = ItemStack(Material.SHEARS, 1).apply {
        applyCmd(this, 1310)
        editMeta { m ->
            m.displayName(Component.text("Electric Plant Trimmers", TextColor.color(0x38BDF8), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(
                listOf(
                    Component.text("High-speed motorized shears for fast harvesting.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("⚡ Clips clicked plant + ALL mature plants within 2.5 blocks!", TextColor.color(0xFCC860)).decoration(TextDecoration.ITALIC, false),
                    Component.text("Hardware Store Value: $50", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                )
            )
            m.isUnbreakable = true
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.ELECTRIC_TRIMMERS.id)
        }
    }

    fun createSeed(strain: StrainType, rarity: ProductRarity = ProductRarity.STANDARD, amount: Int = 1): ItemStack =
        ItemStack(Material.WHEAT_SEEDS, amount).apply {
            applyCmd(this, strain.seedCmd)
            editMeta { m ->
                m.displayName(
                    Component.text("${strain.displayName} Seed ", strain.color, TextDecoration.BOLD)
                        .append(Component.text("[${rarity.displayName}]", rarity.color))
                        .decoration(TextDecoration.ITALIC, false)
                )
                m.lore(
                    listOf(
                        Component.text("Effect: ${strain.baseEffect} | Addictiveness: ${strain.addictivenessPct}%", TextColor.color(0x58B8C2)).decoration(TextDecoration.ITALIC, false),
                        Component.text("Quality: ${rarity.displayName} (${rarity.arabicTag}) | Grow: ${strain.growSeconds}s", rarity.color).decoration(TextDecoration.ITALIC, false),
                        Component.text("Seed Cost: $${strain.seedPrice.toInt()} | Suggested Sell: $${strain.baseStreetValue.toInt()}", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                        Component.text("Hold near a soiled Grow Pot -> Right-Click to plant", TextColor.color(0xFCC860)).decoration(TextDecoration.ITALIC, false)
                    )
                )
                m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.SEED.id)
                m.persistentDataContainer.set(strainKey, PersistentDataType.STRING, strain.id)
                m.persistentDataContainer.set(rarityKey, PersistentDataType.STRING, rarity.id)
            }
        }

    fun createBud(strain: StrainType, rarity: ProductRarity, amount: Int = 1, mixed: Boolean = false): ItemStack =
        ItemStack(Material.GREEN_DYE, amount).apply {
            applyCmd(this, strain.budCmd)
            editMeta { m ->
                val mixTag = if (mixed) " ★Mixed" else ""
                val estVal = (strain.baseStreetValue * rarity.valueMultiplier * (if (mixed) 1.5 else 1.0)).toInt()
                m.displayName(
                    Component.text("${strain.displayName} Bud$mixTag ", strain.color, TextDecoration.BOLD)
                        .append(Component.text("[${rarity.displayName}]", rarity.color))
                        .decoration(TextDecoration.ITALIC, false)
                )
                m.lore(
                    listOf(
                        Component.text("Effect: ${strain.baseEffect} | Rarity: ${rarity.displayName} (${rarity.arabicTag})", rarity.color).decoration(TextDecoration.ITALIC, false),
                        Component.text("Est. Value: ~$${estVal}/unit", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false),
                        Component.text("Pack into Baggies (1x) or Shift-Click for Jar (5x) at Packaging Station", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)
                    )
                )
                m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.BUD.id)
                m.persistentDataContainer.set(strainKey, PersistentDataType.STRING, strain.id)
                m.persistentDataContainer.set(rarityKey, PersistentDataType.STRING, rarity.id)
                if (mixed) m.persistentDataContainer.set(mixedKey, PersistentDataType.BYTE, 1.toByte())
            }
        }

    fun createEmptyBaggie(amount: Int = 1): ItemStack = ItemStack(Material.PAPER, amount).apply {
        applyCmd(this, 1210)
        editMeta { m ->
            m.displayName(Component.text("Baggie", TextColor.color(0xCBD5E1), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(
                listOf(
                    Component.text("A small plastic baggie. Holds 1x unit of product.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("Hardware Store Value: $1", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                )
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.BAGGIE_EMPTY.id)
        }
    }

    fun createEmptyJar(amount: Int = 1): ItemStack = ItemStack(Material.GLASS_BOTTLE, amount).apply {
        applyCmd(this, 1211)
        editMeta { m ->
            m.displayName(Component.text("Jar", TextColor.color(0x58B8C2), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(
                listOf(
                    Component.text("Clear glass mason jar. Holds 5x units of product.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("Hardware Store Value: $3", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                )
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.JAR_EMPTY.id)
        }
    }

    fun createBaggie(strain: StrainType, rarity: ProductRarity, amount: Int = 1, mixed: Boolean = false): ItemStack =
        ItemStack(Material.PAPER, amount).apply {
            applyCmd(this, strain.bagCmd)
            editMeta { m ->
                val mixTag = if (mixed) " ★Mixed" else ""
                val estVal = (strain.baseStreetValue * rarity.valueMultiplier * 1.35 * (if (mixed) 1.5 else 1.0)).toInt()
                m.displayName(
                    Component.text("${strain.displayName} Baggie$mixTag ", strain.color, TextDecoration.BOLD)
                        .append(Component.text("[${rarity.displayName}]", rarity.color))
                        .decoration(TextDecoration.ITALIC, false)
                )
                m.lore(
                    listOf(
                        Component.text("Packaged Product (1x Unit) | ${strain.baseEffect}", TextColor.color(0x58B8C2)).decoration(TextDecoration.ITALIC, false),
                        Component.text("Rarity: ${rarity.displayName} (${rarity.arabicTag})", rarity.color).decoration(TextDecoration.ITALIC, false),
                        Component.text("Street Value: ~$${estVal}", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                    )
                )
                m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.BAGGIE.id)
                m.persistentDataContainer.set(strainKey, PersistentDataType.STRING, strain.id)
                m.persistentDataContainer.set(rarityKey, PersistentDataType.STRING, rarity.id)
                if (mixed) m.persistentDataContainer.set(mixedKey, PersistentDataType.BYTE, 1.toByte())
            }
        }

    fun createJar(strain: StrainType, rarity: ProductRarity, amount: Int = 1, mixed: Boolean = false): ItemStack =
        ItemStack(Material.GLASS_BOTTLE, amount).apply {
            applyCmd(this, strain.jarCmd)
            editMeta { m ->
                val mixTag = if (mixed) " ★Mixed" else ""
                val estVal = (strain.baseStreetValue * 5.0 * rarity.valueMultiplier * 1.45 * (if (mixed) 1.5 else 1.0)).toInt()
                m.displayName(
                    Component.text("${strain.displayName} Jar (5x)$mixTag ", strain.color, TextDecoration.BOLD)
                        .append(Component.text("[${rarity.displayName}]", rarity.color))
                        .decoration(TextDecoration.ITALIC, false)
                )
                m.lore(
                    listOf(
                        Component.text("Bulk Sealed Jar (5x Units) | ${strain.baseEffect}", TextColor.color(0x58B8C2)).decoration(TextDecoration.ITALIC, false),
                        Component.text("Rarity: ${rarity.displayName} (${rarity.arabicTag})", rarity.color).decoration(TextDecoration.ITALIC, false),
                        Component.text("Street Value: ~$${estVal}", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                    )
                )
                m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.JAR.id)
                m.persistentDataContainer.set(strainKey, PersistentDataType.STRING, strain.id)
                m.persistentDataContainer.set(rarityKey, PersistentDataType.STRING, rarity.id)
                if (mixed) m.persistentDataContainer.set(mixedKey, PersistentDataType.BYTE, 1.toByte())
            }
        }

    fun createPotSprinkler(amount: Int = 1): ItemStack = ItemStack(Material.DISPENSER, amount).apply {
        applyCmd(this, 1404)
        editMeta { m ->
            m.displayName(Component.text("Pot Sprinkler", TextColor.color(0x38BDF8), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(
                listOf(
                    Component.text("Automatically waters adjacent (4-side) Grow Pots & Tents.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("Right-click to trigger immediately • Hardware Store: $200", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                )
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.POT_SPRINKLER.id)
        }
    }

    fun createBigSprinkler(amount: Int = 1): ItemStack = ItemStack(Material.DISPENSER, amount).apply {
        applyCmd(this, 1405)
        editMeta { m ->
            m.displayName(Component.text("Big Sprinkler", TextColor.color(0xFACC15), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(
                listOf(
                    Component.text("Automatically waters ALL 8 surrounding Grow Pots & Tents (3x3)!", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("Right-click to trigger immediately • Hardware Store: $1,000", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                )
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.BIG_SPRINKLER.id)
        }
    }

    fun createSoilPourer(amount: Int = 1): ItemStack = ItemStack(Material.HOPPER, amount).apply {
        applyCmd(this, 1406)
        editMeta { m ->
            m.displayName(Component.text("Soil Pourer", TextColor.color(0xFCC860), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(
                listOf(
                    Component.text("Right-click with Soil bags to load, then automatically refills", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("adjacent empty Grow Pots & Tents! • Hardware Store: $300", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                )
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.SOIL_POURER.id)
        }
    }

    fun createMachineItem(kind: CustomItemKind, amount: Int = 1): ItemStack {
        val (mat, cmd, title, col, desc) = when (kind) {
            CustomItemKind.MACHINE_PACKAGING -> MachineSpec(
                Material.CRAFTING_TABLE, 1401, "Packaging Station", TextColor.color(0x58B8C2),
                "Packs Buds into Baggies (1x) or Shift-Click for Jars (5x)!"
            )
            CustomItemKind.MACHINE_MIXING -> MachineSpec(
                Material.BREWING_STAND, 1402, "Mixing Station", TextColor.color(0xC692FA),
                "Mixes Buds with ingredients for +50% Street Value ($500)"
            )
            else -> MachineSpec(
                Material.CAMPFIRE, 1403, "Drying Rack", TextColor.color(0xFCC860),
                "Cures raw Buds over time to upgrade Rarity (+1 Tier!)"
            )
        }
        return ItemStack(mat, amount).apply {
            applyCmd(this, cmd)
            editMeta { m ->
                m.displayName(Component.text(title, col, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
                m.lore(
                    listOf(
                        Component.text(desc, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                        Component.text("Place inside your property • Works while offline!", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                    )
                )
                m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, kind.id)
            }
        }
    }

    fun createPlantDisplayStack(cmd: Int): ItemStack = ItemStack(Material.FERN, 1).apply {
        applyCmd(this, cmd)
    }

    fun createEmptyPotDisplayStack(): ItemStack = ItemStack(Material.FLOWER_POT, 1).apply {
        applyCmd(this, 1301)
    }

    fun createGrowTentDisplayStack(): ItemStack = ItemStack(Material.FLOWER_POT, 1).apply {
        applyCmd(this, 1312)
    }

    fun createSoilPotDisplayStack(watered: Boolean): ItemStack = ItemStack(Material.FERN, 1).apply {
        applyCmd(this, if (watered) 1511 else 1510)
    }

    fun createCuke(amount: Int = 1): ItemStack = ItemStack(Material.POTION, amount).apply {
        applyCmd(this, 1703)
        editMeta { m ->
            m.displayName(Component.text("Cuke", TextColor.color(0xFF5E5E), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(
                listOf(
                    Component.text("Gas-Mart Mixer Ingredient | Effect: Energizing", TextColor.color(0xFCC860)).decoration(TextDecoration.ITALIC, false),
                    Component.text("Use in Mixing Station to boost product value (+50%)", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("Gas-Mart Value: $2", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                )
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.MIXER_CUKE.id)
        }
    }

    fun createEnergyDrink(amount: Int = 1): ItemStack = ItemStack(Material.POTION, amount).apply {
        applyCmd(this, 1704)
        editMeta { m ->
            m.displayName(Component.text("Energy Drink", TextColor.color(0x38BDF8), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(
                listOf(
                    Component.text("Gas-Mart Mixer Ingredient | Effect: Athletic", TextColor.color(0x38BDF8)).decoration(TextDecoration.ITALIC, false),
                    Component.text("Use in Mixing Station to boost product value (+50%)", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("Gas-Mart Value: $6", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                )
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.MIXER_ENERGY_DRINK.id)
        }
    }

    fun createCocaLeaf(amount: Int = 1): ItemStack = ItemStack(Material.KELP, amount).apply {
        applyCmd(this, 1705)
        editMeta { m ->
            m.displayName(Component.text("Coca Leaf", TextColor.color(0x7CD676), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(listOf(Component.text("Raw Schedule 1 botanical leaf (Salvador Moreno tier)", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)))
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.COCA_LEAF.id)
        }
    }

    fun createCrystalShard(amount: Int = 1): ItemStack = ItemStack(Material.AMETHYST_SHARD, amount).apply {
        applyCmd(this, 1706)
        editMeta { m ->
            m.displayName(Component.text("Crystal Product", TextColor.color(0x93C5FD), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(listOf(Component.text("Schedule 1 advanced refined crystal (Shirley Watts tier)", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)))
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.CRYSTAL_SHARD.id)
        }
    }

    fun createPowderRock(amount: Int = 1): ItemStack = ItemStack(Material.SUGAR, amount).apply {
        applyCmd(this, 1707)
        editMeta { m ->
            m.displayName(Component.text("Refined Powder", TextColor.color(0xF8FAFC), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            m.lore(listOf(Component.text("Schedule 1 advanced refined product (Salvador Moreno tier)", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)))
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.POWDER_ROCK.id)
        }
    }

    private data class MachineSpec(
        val mat: Material,
        val cmd: Int,
        val title: String,
        val color: TextColor,
        val desc: String
    )
}
