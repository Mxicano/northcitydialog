package com.northcity.dialog.farming

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.inventory.ItemFlag
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.ItemMeta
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

// Official Schedule 1 Star Colors (Trash=Red, Poor=Green, Standard=Light Blue, Premium=Purple, Heavenly=Gold)
enum class ProductRarity(
    val id: String,
    val displayName: String,
    val color: TextColor,
    val valueMultiplier: Double
) {
    TRASH("trash", "Trash", TextColor.color(0xEF4444), 0.6),
    POOR("poor", "Poor", TextColor.color(0x4ADE80), 0.8),
    STANDARD("standard", "Standard", TextColor.color(0x58C4F6), 1.0),
    PREMIUM("premium", "Premium", TextColor.color(0xC87DFF), 1.4),
    HEAVENLY("heavenly", "Heavenly", TextColor.color(0xFACC15), 2.0);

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
    LONG_LIFE("soil_long_life", "Long-Life Soil", 2, 30.0, 1306, TextColor.color(0x58C4F6)),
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
    SPEED_GROW("speed_grow", "Speed Grow", 30.0, 1309, TextColor.color(0x58C4F6));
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
    MACHINE_CHEMISTRY("machine_chemistry"),
    MACHINE_LAB_OVEN("machine_lab_oven"),
    MACHINE_CAULDRON("machine_cauldron"),
    MACHINE_BRICK_PRESS("machine_brick_press"),
    BRICK("brick"),
    MIXER_CUKE("mixer_cuke"),
    MIXER_ENERGY_DRINK("mixer_energy_drink"),
    COCA_LEAF("coca_leaf"),
    CRYSTAL_SHARD("crystal_shard"),
    POWDER_ROCK("powder_rock")
}

object FarmingItems {
    val BODY_COLOR: TextColor = TextColor.color(0xEAECEF)
    val SUB_COLOR: TextColor = TextColor.color(0xA6ABB6)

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

    fun applySchedule1Tooltip(
        meta: ItemMeta,
        title: String,
        subtitleText: String,
        subtitleColor: TextColor,
        description: String,
        footer: String? = null
    ) {
        meta.displayName(
            Component.text(title, NamedTextColor.WHITE, TextDecoration.BOLD)
                .decoration(TextDecoration.ITALIC, false)
        )
        val lore = mutableListOf<Component>()
        lore.add(Component.text(subtitleText, subtitleColor).decoration(TextDecoration.ITALIC, false))
        for (line in wrapTooltipText(description, 34)) {
            lore.add(Component.text(line, BODY_COLOR).decoration(TextDecoration.ITALIC, false))
        }
        if (!footer.isNullOrBlank()) {
            lore.add(Component.text(footer, SUB_COLOR).decoration(TextDecoration.ITALIC, false))
        }
        meta.lore(lore)
        meta.addItemFlags(
            ItemFlag.HIDE_ATTRIBUTES,
            ItemFlag.HIDE_ADDITIONAL_TOOLTIP,
            ItemFlag.HIDE_UNBREAKABLE
        )
    }

    fun wrapTooltipText(text: String, maxChars: Int = 34): List<String> {
        val result = mutableListOf<String>()
        for (paragraph in text.split("\n")) {
            val words = paragraph.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) continue
            val current = StringBuilder()
            for (word in words) {
                if (current.isEmpty()) {
                    current.append(word)
                } else if (current.length + 1 + word.length <= maxChars) {
                    current.append(' ').append(word)
                } else {
                    result.add(current.toString())
                    current.clear()
                    current.append(word)
                }
            }
            if (current.isNotEmpty()) result.add(current.toString())
        }
        return result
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

    fun isPackagedProduct(stack: ItemStack?): Boolean {
        val k = getKind(stack)
        if (k == CustomItemKind.BRICK) return true
        return (k == CustomItemKind.BAGGIE || k == CustomItemKind.JAR) && getStrain(stack) != null
    }

    fun calculatePackagedUnitValue(stack: ItemStack?): Double {
        val kind = getKind(stack) ?: return 0.0
        val rarity = getRarity(stack)
        val mixedMult = if (isMixed(stack)) 1.5 else 1.0
        if (kind == CustomItemKind.BRICK) {
            val strain = getStrain(stack)
            val base = strain?.baseStreetValue ?: 110.0
            return kotlin.math.round(base * 20.0 * rarity.valueMultiplier * 1.55 * mixedMult)
        }
        val strain = getStrain(stack) ?: return 0.0
        return when (kind) {
            CustomItemKind.BAGGIE -> kotlin.math.round(strain.baseStreetValue * rarity.valueMultiplier * 1.35 * mixedMult)
            CustomItemKind.JAR -> kotlin.math.round(strain.baseStreetValue * 5.0 * rarity.valueMultiplier * 1.45 * mixedMult)
            else -> 0.0
        }
    }

    fun calculatePackagedUnitValue(
        isJar: Boolean,
        strain: StrainType,
        rarity: ProductRarity,
        mixed: Boolean
    ): Double {
        val mixedMult = if (mixed) 1.5 else 1.0
        return if (isJar) {
            kotlin.math.round(strain.baseStreetValue * 5.0 * rarity.valueMultiplier * 1.45 * mixedMult)
        } else {
            kotlin.math.round(strain.baseStreetValue * rarity.valueMultiplier * 1.35 * mixedMult)
        }
    }

    private val PAPER_CMD_MODELS: Map<Int, String> = mapOf(
        1201 to "bag_og_kush",
        1202 to "bag_sour_diesel",
        1203 to "bag_green_crack",
        1204 to "bag_granddaddy_purple",
        1210 to "baggie_empty",
        3001 to "s1/cocainebase",
        3002 to "s1/babyblue",
        3003 to "s1/bikercrank",
        3004 to "s1/glass",
        3005 to "s1/liquidmeth",
        3006 to "s1/liquidbabyblue",
        3007 to "s1/liquidbikercrank",
        3008 to "s1/liquidglass",
        3009 to "s1/lowqualitypseudo",
        3010 to "s1/pseudo",
        3011 to "s1/highqualitypseudo",
        3012 to "s1/acid",
        3013 to "s1/phosphorus",
        3014 to "s1/moisturepreservingpot",
        3015 to "s1/airpot",
        3016 to "s1/halogengrowlight",
        3017 to "s1/ledgrowlight",
        3018 to "s1/fullspectrumgrowlight",
        3019 to "s1/suspensionrack",
        3020 to "s1/banana",
        3021 to "s1/paracetamol",
        3022 to "s1/donut",
        3023 to "s1/viagra",
        3024 to "s1/mouthwash",
        3025 to "s1/flumedicine",
        3026 to "s1/gasoline",
        3027 to "s1/motoroil",
        3028 to "s1/megabean",
        3029 to "s1/chili",
        3030 to "s1/battery",
        3031 to "s1/iodine",
        3032 to "s1/addy",
        3033 to "s1/horsesemen",
        3034 to "s1/packagingstationmk2",
        3035 to "s1/mixingstationmk2",
        3036 to "s1/brickpress",
        3037 to "s1/chemistrystation",
        3038 to "s1/laboven",
        3039 to "s1/cauldron",
        3040 to "s1/flashlight",
        3041 to "s1/managementclipboard",
        3042 to "s1/trashbag",
        3043 to "s1/trashgrabber",
        3044 to "s1/saucepan",
        3045 to "s1/cheapskateboard",
        3046 to "s1/skateboard",
        3047 to "s1/lightweightskateboard",
        3048 to "s1/cruiser",
        3049 to "s1/goldenskateboard",
        3050 to "s1/bed",
        3051 to "s1/coffeetable",
        3052 to "s1/woodsquaretable",
        3053 to "s1/metalsquaretable",
        3054 to "s1/floorlamp",
        3055 to "s1/tv",
        3056 to "s1/displaycabinet",
        3057 to "s1/grandfatherclock",
        3058 to "s1/safe",
        3059 to "s1/filingcabinet",
        3060 to "s1/smallstoragerack",
        3061 to "s1/mediumstoragerack",
        3062 to "s1/largestoragerack",
        3063 to "s1/smalltrashcan",
        3064 to "s1/trashcan",
        3065 to "s1/dumpster",
        3066 to "s1/cash",
        3067 to "s1/goldbar",
        3068 to "s1/brutdugloop",
        3069 to "s1/chateaulapeepee",
        3070 to "s1/oldmanjimmys",
        3071 to "s1/apron",
        3072 to "s1/belt",
        3073 to "s1/blazer",
        3074 to "s1/buckethat",
        3075 to "s1/buttonup",
        3076 to "s1/cap",
        3077 to "s1/cargopants",
        3078 to "s1/chefhat",
        3079 to "s1/collarjacket",
        3080 to "s1/combatboots",
        3081 to "s1/cowboyhat",
        3082 to "s1/dressshoes",
        3083 to "s1/fingerlessgloves",
        3084 to "s1/flannelshirt",
        3085 to "s1/flatcap",
        3086 to "s1/flats",
        3087 to "s1/gloves",
        3088 to "s1/jeans",
        3089 to "s1/jorts",
        3090 to "s1/legendsunglasses",
        3091 to "s1/longskirt",
        3092 to "s1/overalls",
        3093 to "s1/porkpiehat",
        3094 to "s1/rectangleframeglasses",
        3095 to "s1/rolledbuttonup",
        3096 to "s1/sandals",
        3097 to "s1/skirt",
        3098 to "s1/smallroundglasses",
        3099 to "s1/sneakers",
        3100 to "s1/speeddealershades",
        3101 to "s1/tacticalvest",
        3102 to "s1/tshirt",
        3103 to "s1/vest",
        3104 to "s1/vneck",
        3201 to "app_map",
        3202 to "app_dealers",
        3203 to "app_messages",
        3204 to "app_products",
        3205 to "app_suppliers",
        3206 to "app_clock",
        3207 to "app_bank",
        3208 to "app_rank",
        3210 to "ui_blank",
        3211 to "ui_btn_back",
        3212 to "ui_btn_close",
        3213 to "ui_btn_decline",
        3214 to "ui_btn_accept",
        3215 to "ui_btn_minus",
        3216 to "ui_btn_plus",
        3218 to "ui_locked_slot",
        3220 to "head_dr_nadia",
        3221 to "head_nurse_omar",
        3222 to "head_mech_victor",
        3223 to "head_chef_mateo",
        3224 to "head_barista_chloe",
        3225 to "head_banker_arthur",
        3226 to "head_lawyer_sofia",
        3227 to "head_courier_devon",
        3228 to "head_janitor_hank",
        3229 to "head_dj_zara",
        3230 to "head_pawn_sal",
        3231 to "head_foreman_elena",
        3232 to "head_cop_dante",
        3233 to "head_cop_claire",
        3234 to "head_cop_raymond",
        3235 to "head_albert",
        3236 to "head_shirley",
        3237 to "head_salvador",
        3238 to "head_benji",
        3239 to "head_molly",
        3240 to "head_brad",
        3241 to "head_jane",
        3242 to "head_system",
        3243 to "app_network"
    )

    @Suppress("DEPRECATION")
    fun applyPaperModel(meta: org.bukkit.inventory.meta.ItemMeta, cmd: Int) {
        meta.setCustomModelData(cmd)
        val rel = PAPER_CMD_MODELS[cmd] ?: return
        meta.setItemModel(NamespacedKey("luxtw", rel))
    }

    @Suppress("DEPRECATION")
    private fun applyCmd(stack: ItemStack, cmd: Int) {
        stack.editMeta { m ->
            if (stack.type == Material.PAPER) {
                applyPaperModel(m, cmd)
            } else {
                m.setCustomModelData(cmd)
            }
        }
    }

    fun createGrowPot(amount: Int = 1): ItemStack = ItemStack(Material.FLOWER_POT, amount).apply {
        applyCmd(this, 1301)
        editMeta { m ->
            applySchedule1Tooltip(
                meta = m,
                title = "Grow Pot",
                subtitleText = "Agriculture",
                subtitleColor = TextColor.color(0x58C4F6),
                description = "A sturdy 3D grow pot. Add soil first, plant a seed, water it, and trim when buds mature."
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.GROW_POT.id)
        }
    }

    fun createGrowTent(amount: Int = 1): ItemStack = ItemStack(Material.FLOWER_POT, amount).apply {
        applyCmd(this, 1312)
        editMeta { m ->
            applySchedule1Tooltip(
                meta = m,
                title = "Grow Tent",
                subtitleText = "Agriculture",
                subtitleColor = TextColor.color(0xC87DFF),
                description = "A small grow tent with built-in LED lighting and pot. Plants grow 35% faster with slightly smaller yield."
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
        val desc = when (type) {
            SoilType.BASIC -> "Basic potting soil to grow plants in. Lasts for 1 harvest before expiring."
            SoilType.LONG_LIFE -> "Long-lasting potting soil that can grow 2 plants before expiring."
            SoilType.EXTRA_LONG_LIFE -> "Extra long-lasting potting soil that can grow 3 plants before expiring."
        }
        editMeta { m ->
            applySchedule1Tooltip(m, type.displayName, "Agriculture", type.color, desc)
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, kind.id)
        }
    }

    fun createSoil(premium: Boolean, amount: Int = 1): ItemStack =
        if (premium) createAdditive(AdditiveType.FERTILIZER, amount) else createSoil(SoilType.BASIC, amount)

    fun createAdditive(type: AdditiveType, amount: Int = 1): ItemStack = ItemStack(Material.BONE_MEAL, amount).apply {
        applyCmd(this, type.cmd)
        val (kind, desc) = when (type) {
            AdditiveType.FERTILIZER -> CustomItemKind.ADDITIVE_FERTILIZER to
                "All-natural fertilizer which increases the quality of your plant by 1 tier."
            AdditiveType.PGR -> CustomItemKind.ADDITIVE_PGR to
                "Plant growth regulator that adds +4 buds yield at the cost of 1 quality tier."
            AdditiveType.SPEED_GROW -> CustomItemKind.ADDITIVE_SPEED_GROW to
                "Instantly boosts plant growth by 50%, at the cost of 1 quality tier."
        }
        editMeta { m ->
            applySchedule1Tooltip(m, type.displayName, "Agriculture", type.color, desc)
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, kind.id)
        }
    }

    fun createWateringCan(): ItemStack = ItemStack(Material.BUCKET, 1).apply {
        applyCmd(this, 1304)
        editMeta { m ->
            applySchedule1Tooltip(
                meta = m,
                title = "Watering Can",
                subtitleText = "Tool",
                subtitleColor = TextColor.color(0x58C4F6),
                description = "Holds water. Right-click a soiled grow pot before or after planting to hydrate it."
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.WATERING_CAN.id)
        }
    }

    fun createHarvestCutter(): ItemStack = ItemStack(Material.SHEARS, 1).apply {
        applyCmd(this, 1305)
        editMeta { m ->
            applySchedule1Tooltip(
                meta = m,
                title = "Plant Trimmers",
                subtitleText = "Tool",
                subtitleColor = TextColor.color(0x4ADE80),
                description = "A pair of plant trimmers. Hold in your main hand to harvest mature buds."
            )
            m.isUnbreakable = true
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.HARVEST_CUTTER.id)
        }
    }

    fun createElectricTrimmers(): ItemStack = ItemStack(Material.SHEARS, 1).apply {
        applyCmd(this, 1310)
        editMeta { m ->
            applySchedule1Tooltip(
                meta = m,
                title = "Electric Plant Trimmers",
                subtitleText = "Tool",
                subtitleColor = TextColor.color(0x58C4F6),
                description = "Motorized plant trimmers. Harvests the clicked plant and all nearby mature plants at once."
            )
            m.isUnbreakable = true
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.ELECTRIC_TRIMMERS.id)
        }
    }

    fun createSeed(strain: StrainType, rarity: ProductRarity = ProductRarity.STANDARD, amount: Int = 1): ItemStack =
        ItemStack(Material.WHEAT_SEEDS, amount).apply {
            applyCmd(this, strain.seedCmd)
            editMeta { m ->
                applySchedule1Tooltip(
                    meta = m,
                    title = "${strain.displayName} Seed",
                    subtitleText = "★ ${rarity.displayName}",
                    subtitleColor = rarity.color,
                    description = "${strain.displayName} botanical seed with a ${strain.baseEffect.lowercase()} effect. Right-click a soiled pot to plant.",
                    footer = "Grow Time: ${strain.growSeconds}s | Addictiveness: ${strain.addictivenessPct}%"
                )
                m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.SEED.id)
                m.persistentDataContainer.set(strainKey, PersistentDataType.STRING, strain.id)
                m.persistentDataContainer.set(rarityKey, PersistentDataType.STRING, rarity.id)
            }
        }

    fun createBud(
        strain: StrainType,
        rarity: ProductRarity,
        amount: Int = 1,
        mixed: Boolean = false,
        customMixName: String? = null,
        customMixEffect: String? = null
    ): ItemStack =
        ItemStack(Material.GREEN_DYE, amount).apply {
            applyCmd(this, strain.budCmd)
            editMeta { m ->
                val estVal = (strain.baseStreetValue * rarity.valueMultiplier * (if (mixed) 1.5 else 1.0)).toInt()
                val title = when {
                    !customMixName.isNullOrBlank() -> customMixName
                    mixed -> "${strain.displayName} (Mixed)"
                    else -> strain.displayName
                }
                val effText = if (!customMixEffect.isNullOrBlank()) "${strain.baseEffect} + $customMixEffect" else strain.baseEffect
                applySchedule1Tooltip(
                    meta = m,
                    title = title,
                    subtitleText = "★ ${rarity.displayName}",
                    subtitleColor = rarity.color,
                    description = "${rarity.displayName}-quality $title bud. Pack at a Packaging Station into Baggies or 5x Jars.",
                    footer = "Effect: $effText | Est. Value: ~$${estVal}"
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
            applySchedule1Tooltip(
                meta = m,
                title = "Baggie",
                subtitleText = "Packaging",
                subtitleColor = TextColor.color(0x58C4F6),
                description = "A small plastic baggie. Holds 1x unit of any product."
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.BAGGIE_EMPTY.id)
        }
    }

    fun createEmptyJar(amount: Int = 1): ItemStack = ItemStack(Material.GLASS_BOTTLE, amount).apply {
        applyCmd(this, 1211)
        editMeta { m ->
            applySchedule1Tooltip(
                meta = m,
                title = "Jar",
                subtitleText = "Packaging",
                subtitleColor = TextColor.color(0x58C4F6),
                description = "A clear glass mason jar to keep bulk product in. Holds 5x units of any product."
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.JAR_EMPTY.id)
        }
    }

    fun createBaggie(strain: StrainType, rarity: ProductRarity, amount: Int = 1, mixed: Boolean = false): ItemStack =
        ItemStack(Material.PAPER, amount).apply {
            applyCmd(this, strain.bagCmd)
            editMeta { m ->
                val estVal = (strain.baseStreetValue * rarity.valueMultiplier * 1.35 * (if (mixed) 1.5 else 1.0)).toInt()
                val title = if (mixed) "${strain.displayName} Baggie (Mixed)" else "${strain.displayName} Baggie"
                applySchedule1Tooltip(
                    meta = m,
                    title = title,
                    subtitleText = "★ ${rarity.displayName}",
                    subtitleColor = rarity.color,
                    description = "Packaged 1x unit of ${rarity.displayName.lowercase()}-quality ${strain.displayName} ready for street sale.",
                    footer = "Effect: ${strain.baseEffect} | Street Value: ~$${estVal}"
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
                val estVal = (strain.baseStreetValue * 5.0 * rarity.valueMultiplier * 1.45 * (if (mixed) 1.5 else 1.0)).toInt()
                val title = if (mixed) "${strain.displayName} Jar (Mixed)" else "${strain.displayName} Jar"
                applySchedule1Tooltip(
                    meta = m,
                    title = title,
                    subtitleText = "★ ${rarity.displayName}",
                    subtitleColor = rarity.color,
                    description = "Sealed 5x bulk glass jar of ${rarity.displayName.lowercase()}-quality ${strain.displayName}.",
                    footer = "Effect: ${strain.baseEffect} | Street Value: ~$${estVal}"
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
            applySchedule1Tooltip(
                meta = m,
                title = "Pot Sprinkler",
                subtitleText = "Agriculture",
                subtitleColor = TextColor.color(0x58C4F6),
                description = "Automatically waters up to 4 adjacent grow pots or grow tents."
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.POT_SPRINKLER.id)
        }
    }

    fun createBigSprinkler(amount: Int = 1): ItemStack = ItemStack(Material.DISPENSER, amount).apply {
        applyCmd(this, 1405)
        editMeta { m ->
            applySchedule1Tooltip(
                meta = m,
                title = "Big Sprinkler",
                subtitleText = "Agriculture",
                subtitleColor = TextColor.color(0xFACC15),
                description = "Automatically waters up to 8 surrounding grow pots or tents in a 3x3 area."
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.BIG_SPRINKLER.id)
        }
    }

    fun createSoilPourer(amount: Int = 1): ItemStack = ItemStack(Material.HOPPER, amount).apply {
        applyCmd(this, 1406)
        editMeta { m ->
            applySchedule1Tooltip(
                meta = m,
                title = "Soil Pourer",
                subtitleText = "Agriculture",
                subtitleColor = TextColor.color(0x58C4F6),
                description = "Load with soil bags to automatically refill adjacent empty grow pots or grow tents."
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.SOIL_POURER.id)
        }
    }

    fun createMachineItem(kind: CustomItemKind, amount: Int = 1): ItemStack {
        val (mat, cmd, title, col, desc) = when (kind) {
            CustomItemKind.MACHINE_PACKAGING -> MachineSpec(
                Material.CRAFTING_TABLE, 1401, "Packaging Station", TextColor.color(0x58C4F6),
                "Provides a clean surface to pack buds into Baggies (1x) or Shift-Click for Jars (5x)."
            )
            CustomItemKind.MACHINE_MIXING -> MachineSpec(
                Material.BREWING_STAND, 1402, "Mixing Station", TextColor.color(0xC87DFF),
                "Mixes harvested buds with Gas-Mart ingredients to create higher-value batches (+50%)."
            )
            CustomItemKind.MACHINE_CHEMISTRY -> MachineSpec(
                Material.BREWING_STAND, 1410, "Chemistry Station", TextColor.color(0x58C4F6),
                "Combines Pseudo + Acid + Phosphorus into Liquid Crystal batches for the Lab Oven."
            )
            CustomItemKind.MACHINE_LAB_OVEN -> MachineSpec(
                Material.BLAST_FURNACE, 1407, "Lab Oven", TextColor.color(0xFB923C),
                "Bakes Liquid Crystal batches or Coca Paste Base into finished high-value product."
            )
            CustomItemKind.MACHINE_CAULDRON -> MachineSpec(
                Material.CAULDRON, 1408, "Cauldron", TextColor.color(0x7CD676),
                "Processes 4x Coca Leaves + 1x Gasoline into refined Coca Paste Base for the Lab Oven."
            )
            CustomItemKind.MACHINE_BRICK_PRESS -> MachineSpec(
                Material.STONECUTTER, 1409, "Brick Press", TextColor.color(0xFACC15),
                "Compresses 20x Buds, Crystal, or Refined Powder into a sealed high-value 20x Brick!"
            )
            else -> MachineSpec(
                Material.CAMPFIRE, 1403, "Drying Rack", TextColor.color(0xFACC15),
                "Cures raw buds over time inside your property to upgrade their quality by 1 tier."
            )
        }
        return ItemStack(mat, amount).apply {
            applyCmd(this, cmd)
            editMeta { m ->
                applySchedule1Tooltip(m, title, "Furniture", col, desc)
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
            applySchedule1Tooltip(
                meta = m,
                title = "Cuke",
                subtitleText = "Ingredient",
                subtitleColor = TextColor.color(0x58C4F6),
                description = "A refreshing can of Cuke that leaves you feeling energized. Mixing Station ingredient.",
                footer = "Effect: Energizing"
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.MIXER_CUKE.id)
        }
    }

    fun createEnergyDrink(amount: Int = 1): ItemStack = ItemStack(Material.POTION, amount).apply {
        applyCmd(this, 1704)
        editMeta { m ->
            applySchedule1Tooltip(
                meta = m,
                title = "Energy Drink",
                subtitleText = "Ingredient",
                subtitleColor = TextColor.color(0x58C4F6),
                description = "High-caffeine canned energy drink used as a Mixing Station ingredient.",
                footer = "Effect: Athletic"
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.MIXER_ENERGY_DRINK.id)
        }
    }

    fun createCocaLeaf(amount: Int = 1): ItemStack = ItemStack(Material.KELP, amount).apply {
        applyCmd(this, 1705)
        editMeta { m ->
            applySchedule1Tooltip(
                meta = m,
                title = "Coca Leaf",
                subtitleText = "★ Standard",
                subtitleColor = ProductRarity.STANDARD.color,
                description = "Freshly harvested botanical coca leaf used in advanced processing."
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.COCA_LEAF.id)
        }
    }

    fun createCrystalShard(amount: Int = 1): ItemStack = ItemStack(Material.AMETHYST_SHARD, amount).apply {
        applyCmd(this, 1706)
        editMeta { m ->
            applySchedule1Tooltip(
                meta = m,
                title = "Crystal Product",
                subtitleText = "★ Standard",
                subtitleColor = ProductRarity.STANDARD.color,
                description = "Standard-quality refined crystal batch produced through lab synthesis."
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.CRYSTAL_SHARD.id)
        }
    }

    fun createPowderRock(amount: Int = 1): ItemStack = ItemStack(Material.SUGAR, amount).apply {
        applyCmd(this, 1707)
        editMeta { m ->
            applySchedule1Tooltip(
                meta = m,
                title = "Refined Powder",
                subtitleText = "★ Standard",
                subtitleColor = ProductRarity.STANDARD.color,
                description = "Standard-quality refined powder processed from botanical coca leaves."
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.POWDER_ROCK.id)
        }
    }

    fun createBrick(
        strain: StrainType?,
        brickTitle: String,
        brickCmd: Int,
        rarity: ProductRarity,
        amount: Int = 1,
        mixed: Boolean = false
    ): ItemStack = ItemStack(Material.BRICK, amount).apply {
        applyCmd(this, brickCmd)
        val base = strain?.baseStreetValue ?: 110.0
        val estVal = kotlin.math.round(base * 20.0 * rarity.valueMultiplier * 1.55 * (if (mixed) 1.5 else 1.0)).toInt()
        editMeta { m ->
            applySchedule1Tooltip(
                meta = m,
                title = "$brickTitle Brick (20x)",
                subtitleText = "★ ${rarity.displayName}",
                subtitleColor = rarity.color,
                description = "Heavy 20x compressed wholesale brick of ${rarity.displayName.lowercase()}-quality $brickTitle. Sell in bulk or hand to Dealers!",
                footer = "Wholesale Street Value: ~$${estVal}"
            )
            m.persistentDataContainer.set(itemKindKey, PersistentDataType.STRING, CustomItemKind.BRICK.id)
            if (strain != null) m.persistentDataContainer.set(strainKey, PersistentDataType.STRING, strain.id)
            m.persistentDataContainer.set(rarityKey, PersistentDataType.STRING, rarity.id)
            if (mixed) m.persistentDataContainer.set(mixedKey, PersistentDataType.BYTE, 1.toByte())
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
