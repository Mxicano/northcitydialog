package com.northcity.dialog.catalog

import com.northcity.dialog.farming.AdditiveType
import com.northcity.dialog.farming.CustomItemKind
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.farming.ProductRarity
import com.northcity.dialog.farming.SoilType
import com.northcity.dialog.farming.StrainType
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin

enum class Schedule1Category(
    val id: String,
    val displayName: String,
    val color: TextColor,
    val iconMaterial: Material,
    val iconCmd: Int
) {
    SEEDS_PRODUCTS("products", "Seeds & Products", TextColor.color(0x7CD676), Material.GREEN_DYE, 1101),
    AGRICULTURE("agriculture", "Agriculture & Pots", TextColor.color(0xA3E635), Material.BONE_MEAL, 1302),
    MIXERS("mixers", "Gas-Mart Mixers", TextColor.color(0xFF5E5E), Material.POTION, 1703),
    MACHINES("machines", "Machines & Automation", TextColor.color(0x58B8C2), Material.CRAFTING_TABLE, 1401),
    WEAPONS_TOOLS("weapons", "Weapons & Tools", TextColor.color(0x56B4FF), Material.CROSSBOW, 1701),
    SKATEBOARDS("skateboards", "Shred Shack Boards", TextColor.color(0xFACC15), Material.PAPER, 3049),
    FURNITURE_STORAGE("furniture", "Furniture & Valuables", TextColor.color(0xFCC860), Material.PAPER, 3067),
    CLOTHING_MISC("clothing", "Clothing & Accessories", TextColor.color(0xC692FA), Material.PAPER, 3101);

    companion object {
        fun parse(raw: String?): Schedule1Category? {
            if (raw.isNullOrBlank()) return null
            val norm = raw.trim().lowercase()
            return entries.firstOrNull { it.id == norm || it.name.equals(norm, ignoreCase = true) }
        }
    }
}

data class CatalogItemDef(
    val id: String,
    val displayName: String,
    val category: Schedule1Category,
    val price: Double,
    val material: Material,
    val customModelData: Int,
    val functionalKey: String?,
    val description: String,
    val mixerEffect: String?
)

object Schedule1Catalog {
    lateinit var catalogIdKey: NamespacedKey
        private set
    lateinit var mixerEffectKey: NamespacedKey
        private set

    val ALL_ITEMS: List<CatalogItemDef> = listOf(
        CatalogItemDef("og_kush_seed", "OG Kush Seed", Schedule1Category.SEEDS_PRODUCTS, 30.0, Material.WHEAT_SEEDS, 1001, "seed:og_kush", "Calming strain seed (Albert Hoover)", null),
        CatalogItemDef("sour_diesel_seed", "Sour Diesel Seed", Schedule1Category.SEEDS_PRODUCTS, 35.0, Material.WHEAT_SEEDS, 1002, "seed:sour_diesel", "Refreshing strain seed (Albert Hoover)", null),
        CatalogItemDef("green_crack_seed", "Green Crack Seed", Schedule1Category.SEEDS_PRODUCTS, 40.0, Material.WHEAT_SEEDS, 1003, "seed:green_crack", "Energizing strain seed (Albert Hoover)", null),
        CatalogItemDef("granddaddy_purple_seed", "Granddaddy Purple Seed", Schedule1Category.SEEDS_PRODUCTS, 45.0, Material.WHEAT_SEEDS, 1004, "seed:granddaddy_purple", "Sedating strain seed (Albert Hoover)", null),
        CatalogItemDef("coca_seed", "Coca Seed", Schedule1Category.SEEDS_PRODUCTS, 150.0, Material.WHEAT_SEEDS, 1005, null, "High-tier botanical seed (Salvador Moreno)", null),
        CatalogItemDef("og_kush", "OG Kush Bud", Schedule1Category.SEEDS_PRODUCTS, 38.0, Material.GREEN_DYE, 1101, "bud:og_kush", "Harvested OG Kush bud (Effect: Calming)", null),
        CatalogItemDef("sour_diesel", "Sour Diesel Bud", Schedule1Category.SEEDS_PRODUCTS, 40.0, Material.GREEN_DYE, 1102, "bud:sour_diesel", "Harvested Sour Diesel bud (Effect: Refreshing)", null),
        CatalogItemDef("green_crack", "Green Crack Bud", Schedule1Category.SEEDS_PRODUCTS, 43.0, Material.GREEN_DYE, 1103, "bud:green_crack", "Harvested Green Crack bud (Effect: Energizing)", null),
        CatalogItemDef("granddaddy_purple", "Granddaddy Purple Bud", Schedule1Category.SEEDS_PRODUCTS, 44.0, Material.GREEN_DYE, 1104, "bud:granddaddy_purple", "Harvested Granddaddy Purple bud (Effect: Sedating)", null),
        CatalogItemDef("coca_leaf", "Coca Leaf", Schedule1Category.SEEDS_PRODUCTS, 45.0, Material.KELP, 1705, "coca_leaf", "Raw harvested coca leaf", null),
        CatalogItemDef("cocaine_base", "Coca Paste Base", Schedule1Category.SEEDS_PRODUCTS, 95.0, Material.PAPER, 3001, null, "Unfinished refined base for Lab Oven", null),
        CatalogItemDef("cocaine", "Refined Powder", Schedule1Category.SEEDS_PRODUCTS, 150.0, Material.SUGAR, 1707, "powder_rock", "High-grade refined powder product", null),
        CatalogItemDef("meth", "Crystal Product", Schedule1Category.SEEDS_PRODUCTS, 70.0, Material.AMETHYST_SHARD, 1706, "crystal_shard", "Standard refined crystal product", null),
        CatalogItemDef("baby_blue", "Baby Blue Crystal", Schedule1Category.SEEDS_PRODUCTS, 90.0, Material.PAPER, 3002, null, "High-purity blue crystal batch", null),
        CatalogItemDef("biker_crank", "Biker Crank", Schedule1Category.SEEDS_PRODUCTS, 65.0, Material.PAPER, 3003, null, "Street-grade amber crystal batch", null),
        CatalogItemDef("glass", "Glass Crystal", Schedule1Category.SEEDS_PRODUCTS, 85.0, Material.PAPER, 3004, null, "Clear refined crystal batch", null),
        CatalogItemDef("liquid_meth", "Liquid Crystal Mix", Schedule1Category.SEEDS_PRODUCTS, 55.0, Material.PAPER, 3005, null, "Uncured liquid batch for Lab Oven", null),
        CatalogItemDef("liquid_baby_blue", "Liquid Baby Blue", Schedule1Category.SEEDS_PRODUCTS, 75.0, Material.PAPER, 3006, null, "Uncured blue liquid batch for Lab Oven", null),
        CatalogItemDef("liquid_biker_crank", "Liquid Biker Crank", Schedule1Category.SEEDS_PRODUCTS, 50.0, Material.PAPER, 3007, null, "Uncured amber liquid batch for Lab Oven", null),
        CatalogItemDef("liquid_glass", "Liquid Glass", Schedule1Category.SEEDS_PRODUCTS, 70.0, Material.PAPER, 3008, null, "Uncured clear liquid batch for Lab Oven", null),
        CatalogItemDef("low_quality_pseudo", "Low-Quality Pseudo", Schedule1Category.SEEDS_PRODUCTS, 60.0, Material.PAPER, 3009, null, "Low-quality pseudoephedrine in tablet form. A common precursor for lab synthesis.", null),
        CatalogItemDef("pseudo", "Pseudo", Schedule1Category.SEEDS_PRODUCTS, 80.0, Material.PAPER, 3010, null, "Standard-quality pseudoephedrine in tablet form. A common precursor for lab synthesis.", null),
        CatalogItemDef("high_quality_pseudo", "High-Quality Pseudo", Schedule1Category.SEEDS_PRODUCTS, 110.0, Material.PAPER, 3011, null, "High-quality pseudoephedrine in tablet form. A refined precursor for lab synthesis.", null),
        CatalogItemDef("acid", "Acid", Schedule1Category.SEEDS_PRODUCTS, 40.0, Material.PAPER, 3012, null, "Lab chemistry reagent (Oscar's Store)", null),
        CatalogItemDef("phosphorus", "Phosphorus", Schedule1Category.SEEDS_PRODUCTS, 40.0, Material.PAPER, 3013, null, "Lab chemistry reagent (Oscar's Store)", null),
        CatalogItemDef("plastic_pot", "Plastic Grow Pot", Schedule1Category.AGRICULTURE, 20.0, Material.FLOWER_POT, 1301, "grow_pot", "Placeable 3D Grow Pot for planting seeds", null),
        CatalogItemDef("moisture_preserving_pot", "Moisture-Preserving Pot", Schedule1Category.AGRICULTURE, 50.0, Material.PAPER, 3014, null, "Holds moisture longer between waterings", null),
        CatalogItemDef("air_pot", "Air Pot", Schedule1Category.AGRICULTURE, 120.0, Material.PAPER, 3015, null, "Aerated grow pot that speeds plant growth", null),
        CatalogItemDef("grow_tent", "Grow Tent", Schedule1Category.AGRICULTURE, 100.0, Material.FLOWER_POT, 1312, "grow_tent", "3D Grow Tent with built-in LED (+35% speed)", null),
        CatalogItemDef("soil", "Soil", Schedule1Category.AGRICULTURE, 10.0, Material.BONE_MEAL, 1302, "soil_basic", "Basic potting soil (1 harvest use)", null),
        CatalogItemDef("long_life_soil", "Long-Life Soil", Schedule1Category.AGRICULTURE, 30.0, Material.BONE_MEAL, 1306, "soil_long_life", "Long-lasting soil (2 harvest uses)", null),
        CatalogItemDef("extra_long_life_soil", "Extra Long-Life Soil", Schedule1Category.AGRICULTURE, 60.0, Material.BONE_MEAL, 1307, "soil_extra_long_life", "Extra long-lasting soil (3 harvest uses)", null),
        CatalogItemDef("fertilizer", "Fertilizer", Schedule1Category.AGRICULTURE, 30.0, Material.BONE_MEAL, 1303, "fertilizer", "Increases harvested Bud quality (+1 Tier)", null),
        CatalogItemDef("pgr", "PGR", Schedule1Category.AGRICULTURE, 30.0, Material.BONE_MEAL, 1308, "pgr", "Boosts yield (+4 Buds) at cost of -1 Quality", null),
        CatalogItemDef("speed_grow", "Speed Grow", Schedule1Category.AGRICULTURE, 30.0, Material.BONE_MEAL, 1309, "speed_grow", "Instantly +50% growth at cost of -1 Quality", null),
        CatalogItemDef("watering_can", "Watering Can", Schedule1Category.AGRICULTURE, 15.0, Material.BUCKET, 1304, "watering_can", "3D Watering Can for hydrating Grow Pots", null),
        CatalogItemDef("plant_trimmers", "Plant Trimmers", Schedule1Category.AGRICULTURE, 10.0, Material.SHEARS, 1305, "harvest_cutter", "Required in Main Hand to clip mature Buds", null),
        CatalogItemDef("electric_plant_trimmers", "Electric Plant Trimmers", Schedule1Category.AGRICULTURE, 50.0, Material.SHEARS, 1310, "electric_trimmers", "AoE motorized trimmers (clips nearby plants)", null),
        CatalogItemDef("baggie", "Baggie", Schedule1Category.AGRICULTURE, 1.0, Material.PAPER, 1210, "baggie_empty", "Plastic baggie holding 1x unit of product", null),
        CatalogItemDef("jar", "Jar", Schedule1Category.AGRICULTURE, 3.0, Material.GLASS_BOTTLE, 1211, "jar_empty", "Clear glass mason jar holding 5x units", null),
        CatalogItemDef("halogen_grow_light", "Halogen Grow Light", Schedule1Category.AGRICULTURE, 40.0, Material.PAPER, 3016, null, "Basic overhead grow lamp", null),
        CatalogItemDef("led_grow_light", "LED Grow Light", Schedule1Category.AGRICULTURE, 80.0, Material.PAPER, 3017, null, "Efficient LED overhead grow light", null),
        CatalogItemDef("full_spectrum_grow_light", "Full-Spectrum Grow Light", Schedule1Category.AGRICULTURE, 200.0, Material.PAPER, 3018, null, "Top-tier full-spectrum grow lamp", null),
        CatalogItemDef("suspension_rack", "Suspension Rack", Schedule1Category.AGRICULTURE, 40.0, Material.PAPER, 3019, null, "Overhead rack for hanging grow lights", null),
        CatalogItemDef("cuke", "Cuke", Schedule1Category.MIXERS, 2.0, Material.POTION, 1703, "cuke", "Gas-Mart Mixer | Effect: Energizing", "Energizing"),
        CatalogItemDef("banana", "Banana", Schedule1Category.MIXERS, 2.0, Material.PAPER, 3020, null, "Gas-Mart Mixer | Effect: Gingeritis", "Gingeritis"),
        CatalogItemDef("paracetamol", "Paracetamol", Schedule1Category.MIXERS, 3.0, Material.PAPER, 3021, null, "Gas-Mart Mixer | Effect: Sneaky", "Sneaky"),
        CatalogItemDef("donut", "Donut", Schedule1Category.MIXERS, 3.0, Material.PAPER, 3022, null, "Gas-Mart Mixer | Effect: Calorie-Dense", "Calorie-Dense"),
        CatalogItemDef("viagra", "Viagor", Schedule1Category.MIXERS, 4.0, Material.PAPER, 3023, null, "Gas-Mart Mixer | Effect: Tropic Thunder", "Tropic Thunder"),
        CatalogItemDef("mouthwash", "Mouth Wash", Schedule1Category.MIXERS, 4.0, Material.PAPER, 3024, null, "Gas-Mart Mixer | Effect: Balding", "Balding"),
        CatalogItemDef("flu_medicine", "Flu Medicine", Schedule1Category.MIXERS, 5.0, Material.PAPER, 3025, null, "Gas-Mart Mixer | Effect: Sedating", "Sedating"),
        CatalogItemDef("gasoline", "Gasoline", Schedule1Category.MIXERS, 5.0, Material.PAPER, 3026, null, "Gas-Mart Mixer | Effect: Toxic", "Toxic"),
        CatalogItemDef("energy_drink", "Energy Drink", Schedule1Category.MIXERS, 6.0, Material.POTION, 1704, "energy_drink", "Gas-Mart Mixer | Effect: Athletic", "Athletic"),
        CatalogItemDef("motor_oil", "Motor Oil", Schedule1Category.MIXERS, 6.0, Material.PAPER, 3027, null, "Gas-Mart Mixer | Effect: Slippery", "Slippery"),
        CatalogItemDef("mega_bean", "Mega Bean", Schedule1Category.MIXERS, 7.0, Material.PAPER, 3028, null, "Gas-Mart Mixer | Effect: Foggy", "Foggy"),
        CatalogItemDef("chili", "Chili", Schedule1Category.MIXERS, 7.0, Material.PAPER, 3029, null, "Gas-Mart Mixer | Effect: Spicy", "Spicy"),
        CatalogItemDef("battery", "Battery", Schedule1Category.MIXERS, 8.0, Material.PAPER, 3030, null, "Gas-Mart Mixer | Effect: Bright-Eyed", "Bright-Eyed"),
        CatalogItemDef("iodine", "Iodine", Schedule1Category.MIXERS, 8.0, Material.PAPER, 3031, null, "Gas-Mart Mixer | Effect: Jennerising", "Jennerising"),
        CatalogItemDef("addy", "Addy", Schedule1Category.MIXERS, 9.0, Material.PAPER, 3032, null, "Gas-Mart Mixer | Effect: Thought-Provoking", "Thought-Provoking"),
        CatalogItemDef("horse_semen", "Horse Semen", Schedule1Category.MIXERS, 9.0, Material.PAPER, 3033, null, "Gas-Mart Mixer | Effect: Long Faced", "Long Faced"),
        CatalogItemDef("packaging_station", "Packaging Station", Schedule1Category.MACHINES, 100.0, Material.CRAFTING_TABLE, 1401, "machine_packaging", "Packs Buds into Baggies (1x) or Jars (5x)", null),
        CatalogItemDef("packaging_station_mk2", "Packaging Station Mk II", Schedule1Category.MACHINES, 750.0, Material.PAPER, 3034, null, "Upgraded high-speed rotary packaging unit", null),
        CatalogItemDef("mixing_station", "Mixing Station", Schedule1Category.MACHINES, 500.0, Material.BREWING_STAND, 1402, "machine_mixing", "Mixes Buds with Gas-Mart ingredients (+50%)", null),
        CatalogItemDef("mixing_station_mk2", "Mixing Station Mk II", Schedule1Category.MACHINES, 2000.0, Material.PAPER, 3035, null, "Automated high-capacity mixing station", null),
        CatalogItemDef("drying_rack", "Drying Rack", Schedule1Category.MACHINES, 250.0, Material.CAMPFIRE, 1403, "machine_drying", "Cures raw Buds to upgrade Quality (+1 Tier)", null),
        CatalogItemDef("pot_sprinkler", "Pot Sprinkler", Schedule1Category.MACHINES, 200.0, Material.DISPENSER, 1404, "pot_sprinkler", "Auto-waters 4 adjacent Grow Pots & Tents", null),
        CatalogItemDef("big_sprinkler", "Big Sprinkler", Schedule1Category.MACHINES, 1000.0, Material.DISPENSER, 1405, "big_sprinkler", "Auto-waters all 8 surrounding pots (3x3)", null),
        CatalogItemDef("soil_pourer", "Soil Pourer", Schedule1Category.MACHINES, 300.0, Material.HOPPER, 1406, "soil_pourer", "Auto-refills adjacent empty Grow Pots", null),
        CatalogItemDef("brick_press", "Brick Press", Schedule1Category.MACHINES, 800.0, Material.STONECUTTER, 1409, "machine_brick_press", "Compresses 20x product units into a Brick", null),
        CatalogItemDef("chemistry_station", "Chemistry Station", Schedule1Category.MACHINES, 1000.0, Material.BREWING_STAND, 1410, "machine_chemistry", "Synthesizes liquid precursors (Oscar's Store)", null),
        CatalogItemDef("lab_oven", "Lab Oven", Schedule1Category.MACHINES, 1000.0, Material.BLAST_FURNACE, 1407, "machine_lab_oven", "Bakes liquid batches into solid crystals", null),
        CatalogItemDef("cauldron", "Cauldron", Schedule1Category.MACHINES, 3000.0, Material.CAULDRON, 1408, "machine_cauldron", "Processes coca leaves into refined base", null),
        CatalogItemDef("m1911", "M1911", Schedule1Category.WEAPONS_TOOLS, 2500.0, Material.CROSSBOW, 1701, null, "Standard Police & Street semi-auto pistol", null),
        CatalogItemDef("m1911_magazine", "M1911 Magazine", Schedule1Category.WEAPONS_TOOLS, 20.0, Material.IRON_NUGGET, 1702, null, "7-round magazine for M1911 pistol", null),
        CatalogItemDef("revolver", "Revolver", Schedule1Category.WEAPONS_TOOLS, 1000.0, Material.CROSSBOW, 1708, null, "Six-shot heavy revolver (Stan's Shop)", null),
        CatalogItemDef("revolver_cylinder", "Revolver Cylinder", Schedule1Category.WEAPONS_TOOLS, 10.0, Material.IRON_NUGGET, 1709, null, "6-round speedloader cylinder for Revolver", null),
        CatalogItemDef("baseball_bat", "Baseball Bat", Schedule1Category.WEAPONS_TOOLS, 50.0, Material.WOODEN_SWORD, 1710, null, "Heavy melee bat (Stan's Shop)", null),
        CatalogItemDef("frying_pan", "Frying Pan", Schedule1Category.WEAPONS_TOOLS, 100.0, Material.STONE_SWORD, 1711, null, "Cast-iron frying pan melee weapon", null),
        CatalogItemDef("machete", "Machete", Schedule1Category.WEAPONS_TOOLS, 250.0, Material.IRON_SWORD, 1712, null, "Sharp steel machete (Stan's Shop)", null),
        CatalogItemDef("flashlight", "Flashlight", Schedule1Category.WEAPONS_TOOLS, 15.0, Material.PAPER, 3040, null, "Handheld flashlight for dark alleys & sewers", null),
        CatalogItemDef("management_clipboard", "Management Clipboard", Schedule1Category.WEAPONS_TOOLS, 0.0, Material.PAPER, 3041, null, "Assigns property stations, beds & workers", null),
        CatalogItemDef("trash_bag", "Trash Bag", Schedule1Category.WEAPONS_TOOLS, 1.0, Material.PAPER, 3042, null, "Collects loose trash or empties trash cans", null),
        CatalogItemDef("trash_grabber", "Trash Grabber", Schedule1Category.WEAPONS_TOOLS, 20.0, Material.PAPER, 3043, null, "Long-reach tool for picking up street trash", null),
        CatalogItemDef("saucepan", "Saucepan", Schedule1Category.WEAPONS_TOOLS, 40.0, Material.PAPER, 3044, null, "Heavy metal kitchen saucepan", null),
        CatalogItemDef("cheap_skateboard", "Cheap Skateboard", Schedule1Category.SKATEBOARDS, 75.0, Material.PAPER, 3045, null, "Entry-level street skateboard (Shred Shack)", null),
        CatalogItemDef("skateboard", "Skateboard", Schedule1Category.SKATEBOARDS, 250.0, Material.PAPER, 3046, null, "Standard street skateboard (Shred Shack)", null),
        CatalogItemDef("lightweight_skateboard", "Lightweight Skateboard", Schedule1Category.SKATEBOARDS, 500.0, Material.PAPER, 3047, null, "Fast, agile lightweight board (Shred Shack)", null),
        CatalogItemDef("cruiser", "Cruiser", Schedule1Category.SKATEBOARDS, 500.0, Material.PAPER, 3048, null, "Smooth long-distance cruiser (Shred Shack)", null),
        CatalogItemDef("golden_skateboard", "Golden Skateboard", Schedule1Category.SKATEBOARDS, 1500.0, Material.PAPER, 3049, null, "Top-speed luxury golden board (Shred Shack)", null),
        CatalogItemDef("bed", "Bed", Schedule1Category.FURNITURE_STORAGE, 150.0, Material.PAPER, 3050, null, "Single bed to rest or assign workers", null),
        CatalogItemDef("coffee_table", "Coffee Table", Schedule1Category.FURNITURE_STORAGE, 120.0, Material.PAPER, 3051, null, "Wooden coffee table for properties", null),
        CatalogItemDef("wooden_square_table", "Wooden Square Table", Schedule1Category.FURNITURE_STORAGE, 50.0, Material.PAPER, 3052, null, "1x1 wooden utility table", null),
        CatalogItemDef("metal_square_table", "Metal Square Table", Schedule1Category.FURNITURE_STORAGE, 60.0, Material.PAPER, 3053, null, "1x1 industrial metal table", null),
        CatalogItemDef("floor_lamp", "Floor Lamp", Schedule1Category.FURNITURE_STORAGE, 25.0, Material.PAPER, 3054, null, "Standing indoor floor lamp", null),
        CatalogItemDef("tv", "TV", Schedule1Category.FURNITURE_STORAGE, 300.0, Material.PAPER, 3055, null, "Television & cabinet with console", null),
        CatalogItemDef("display_cabinet", "Display Cabinet", Schedule1Category.FURNITURE_STORAGE, 250.0, Material.PAPER, 3056, null, "Wooden showcase cabinet", null),
        CatalogItemDef("grandfather_clock", "Grandfather Clock", Schedule1Category.FURNITURE_STORAGE, 1200.0, Material.PAPER, 3057, null, "Antique luxury wooden clock (Bleuball's)", null),
        CatalogItemDef("safe", "Safe", Schedule1Category.FURNITURE_STORAGE, 1500.0, Material.PAPER, 3058, null, "Heavy-duty steel cash & valuables safe", null),
        CatalogItemDef("filing_cabinet", "Filing Cabinet", Schedule1Category.FURNITURE_STORAGE, 80.0, Material.PAPER, 3059, null, "Metal office storage cabinet", null),
        CatalogItemDef("small_storage_rack", "Small Storage Rack", Schedule1Category.FURNITURE_STORAGE, 30.0, Material.PAPER, 3060, null, "4-slot property storage shelf", null),
        CatalogItemDef("medium_storage_rack", "Medium Storage Rack", Schedule1Category.FURNITURE_STORAGE, 45.0, Material.PAPER, 3061, null, "6-slot property storage shelf", null),
        CatalogItemDef("large_storage_rack", "Large Storage Rack", Schedule1Category.FURNITURE_STORAGE, 60.0, Material.PAPER, 3062, null, "8-slot property storage shelf", null),
        CatalogItemDef("small_trash_can", "Small Trash Can", Schedule1Category.FURNITURE_STORAGE, 15.0, Material.PAPER, 3063, null, "Compact indoor waste bin", null),
        CatalogItemDef("trash_can", "Trash Can", Schedule1Category.FURNITURE_STORAGE, 25.0, Material.PAPER, 3064, null, "Standard metal waste bin", null),
        CatalogItemDef("dumpster", "Dumpster", Schedule1Category.FURNITURE_STORAGE, 200.0, Material.PAPER, 3065, null, "Large outdoor commercial dumpster", null),
        CatalogItemDef("cash_bundle", "Cash Bundle", Schedule1Category.FURNITURE_STORAGE, 100.0, Material.PAPER, 3066, null, "Physical stack of North City bills", null),
        CatalogItemDef("gold_bar", "Gold Bar", Schedule1Category.FURNITURE_STORAGE, 10000.0, Material.PAPER, 3067, null, "Solid luxury bullion bar (Bleuball's)", null),
        CatalogItemDef("brut_du_gloop", "Brut du Gloop", Schedule1Category.FURNITURE_STORAGE, 500.0, Material.PAPER, 3068, null, "Luxury sparkling bottle (Bleuball's)", null),
        CatalogItemDef("chateau_la_peepee", "Chateau La Peepee", Schedule1Category.FURNITURE_STORAGE, 1000.0, Material.PAPER, 3069, null, "Vintage collector bottle (Bleuball's)", null),
        CatalogItemDef("old_man_jimmys", "Old Man Jimmy's", Schedule1Category.FURNITURE_STORAGE, 100.0, Material.PAPER, 3070, null, "Aged street whiskey bottle", null),
        CatalogItemDef("apron", "Apron", Schedule1Category.CLOTHING_MISC, 30.0, Material.PAPER, 3071, null, "Work apron outfit piece", null),
        CatalogItemDef("belt", "Belt", Schedule1Category.CLOTHING_MISC, 25.0, Material.PAPER, 3072, null, "Classic leather waist belt", null),
        CatalogItemDef("blazer", "Blazer", Schedule1Category.CLOTHING_MISC, 120.0, Material.PAPER, 3073, null, "Tailored formal blazer", null),
        CatalogItemDef("bucket_hat", "Bucket Hat", Schedule1Category.CLOTHING_MISC, 35.0, Material.PAPER, 3074, null, "Casual street bucket hat", null),
        CatalogItemDef("button_up", "Button-Up Shirt", Schedule1Category.CLOTHING_MISC, 45.0, Material.PAPER, 3075, null, "Clean collared button-up shirt", null),
        CatalogItemDef("cap", "Cap", Schedule1Category.CLOTHING_MISC, 25.0, Material.PAPER, 3076, null, "Classic baseball cap", null),
        CatalogItemDef("cargo_pants", "Cargo Pants", Schedule1Category.CLOTHING_MISC, 50.0, Material.PAPER, 3077, null, "Multi-pocket utility pants", null),
        CatalogItemDef("chef_hat", "Chef Hat", Schedule1Category.CLOTHING_MISC, 40.0, Material.PAPER, 3078, null, "Tall white chef toque", null),
        CatalogItemDef("collar_jacket", "Collar Jacket", Schedule1Category.CLOTHING_MISC, 85.0, Material.PAPER, 3079, null, "Heavy collared street jacket", null),
        CatalogItemDef("combat_boots", "Combat Boots", Schedule1Category.CLOTHING_MISC, 75.0, Material.PAPER, 3080, null, "Reinforced lace-up boots", null),
        CatalogItemDef("cowboy_hat", "Cowboy Hat", Schedule1Category.CLOTHING_MISC, 60.0, Material.PAPER, 3081, null, "Wide-brim cowboy hat", null),
        CatalogItemDef("dress_shoes", "Dress Shoes", Schedule1Category.CLOTHING_MISC, 80.0, Material.PAPER, 3082, null, "Polished formal dress shoes", null),
        CatalogItemDef("fingerless_gloves", "Fingerless Gloves", Schedule1Category.CLOTHING_MISC, 25.0, Material.PAPER, 3083, null, "Street fingerless gloves", null),
        CatalogItemDef("flannel_shirt", "Flannel Shirt", Schedule1Category.CLOTHING_MISC, 40.0, Material.PAPER, 3084, null, "Plaid long-sleeve flannel", null),
        CatalogItemDef("flat_cap", "Flat Cap", Schedule1Category.CLOTHING_MISC, 35.0, Material.PAPER, 3085, null, "Classic woven flat cap", null),
        CatalogItemDef("flats", "Flats", Schedule1Category.CLOTHING_MISC, 35.0, Material.PAPER, 3086, null, "Lightweight casual flats", null),
        CatalogItemDef("gloves", "Gloves", Schedule1Category.CLOTHING_MISC, 20.0, Material.PAPER, 3087, null, "Full-finger work gloves", null),
        CatalogItemDef("jeans", "Jeans", Schedule1Category.CLOTHING_MISC, 45.0, Material.PAPER, 3088, null, "Classic denim jeans", null),
        CatalogItemDef("jorts", "Jorts", Schedule1Category.CLOTHING_MISC, 30.0, Material.PAPER, 3089, null, "Casual denim shorts", null),
        CatalogItemDef("legend_sunglasses", "Legend Sunglasses", Schedule1Category.CLOTHING_MISC, 150.0, Material.PAPER, 3090, null, "Iconic shaded aviator glasses", null),
        CatalogItemDef("long_skirt", "Long Skirt", Schedule1Category.CLOTHING_MISC, 45.0, Material.PAPER, 3091, null, "Full-length skirt", null),
        CatalogItemDef("overalls", "Overalls", Schedule1Category.CLOTHING_MISC, 55.0, Material.PAPER, 3092, null, "Durable workwear overalls", null),
        CatalogItemDef("porkpie_hat", "Porkpie Hat", Schedule1Category.CLOTHING_MISC, 65.0, Material.PAPER, 3093, null, "Classic dark porkpie hat", null),
        CatalogItemDef("rectangle_frame_glasses", "Rectangle Frame Glasses", Schedule1Category.CLOTHING_MISC, 40.0, Material.PAPER, 3094, null, "Sleek rectangular eyewear", null),
        CatalogItemDef("rolled_button_up", "Rolled Button-Up", Schedule1Category.CLOTHING_MISC, 45.0, Material.PAPER, 3095, null, "Rolled-sleeve button-up shirt", null),
        CatalogItemDef("sandals", "Sandals", Schedule1Category.CLOTHING_MISC, 20.0, Material.PAPER, 3096, null, "Open-toe casual sandals", null),
        CatalogItemDef("skirt", "Skirt", Schedule1Category.CLOTHING_MISC, 35.0, Material.PAPER, 3097, null, "Standard casual skirt", null),
        CatalogItemDef("small_round_glasses", "Small Round Glasses", Schedule1Category.CLOTHING_MISC, 45.0, Material.PAPER, 3098, null, "Vintage round frame glasses", null),
        CatalogItemDef("sneakers", "Sneakers", Schedule1Category.CLOTHING_MISC, 55.0, Material.PAPER, 3099, null, "Everyday street sneakers", null),
        CatalogItemDef("speed_dealer_shades", "Speed Dealer Shades", Schedule1Category.CLOTHING_MISC, 75.0, Material.PAPER, 3100, null, "Wrap-around sport shades", null),
        CatalogItemDef("tactical_vest", "Tactical Vest", Schedule1Category.CLOTHING_MISC, 250.0, Material.PAPER, 3101, null, "Reinforced tactical street vest", null),
        CatalogItemDef("t_shirt", "T-Shirt", Schedule1Category.CLOTHING_MISC, 20.0, Material.PAPER, 3102, null, "Plain cotton t-shirt", null),
        CatalogItemDef("vest", "Vest", Schedule1Category.CLOTHING_MISC, 50.0, Material.PAPER, 3103, null, "Tailored formal vest", null),
        CatalogItemDef("v_neck", "V-Neck", Schedule1Category.CLOTHING_MISC, 25.0, Material.PAPER, 3104, null, "Casual v-neck shirt", null),
    )

    private val BY_ID: Map<String, CatalogItemDef> = ALL_ITEMS.associateBy { it.id.lowercase() }

    fun init(plugin: Plugin) {
        catalogIdKey = NamespacedKey(plugin, "nc_catalog_id")
        mixerEffectKey = NamespacedKey(plugin, "nc_mixer_effect")
    }

    fun count(): Int = ALL_ITEMS.size

    fun allIds(): List<String> = ALL_ITEMS.map { it.id }

    fun get(id: String?): CatalogItemDef? =
        if (id.isNullOrBlank()) null else BY_ID[id.trim().lowercase()]

    fun byCategory(category: Schedule1Category): List<CatalogItemDef> =
        ALL_ITEMS.filter { it.category == category }

    fun getMixerEffect(stack: ItemStack?): String? {
        if (stack == null || stack.type == Material.AIR) return null
        val pdc = stack.itemMeta?.persistentDataContainer ?: return null
        pdc.get(mixerEffectKey, PersistentDataType.STRING)?.let { return it }
        return when (FarmingItems.getKind(stack)) {
            CustomItemKind.MIXER_CUKE -> "Energizing"
            CustomItemKind.MIXER_ENERGY_DRINK -> "Athletic"
            else -> null
        }
    }

    fun isMixer(stack: ItemStack?): Boolean = getMixerEffect(stack) != null

    @Suppress("DEPRECATION")
    fun createItem(id: String, amount: Int = 1): ItemStack? {
        val def = get(id) ?: return null
        val clampedAmt = amount.coerceIn(1, 64)

        // Delegate directly to functional FarmingItems creators so pots, seeds, additives, trimmers,
        // sprinklers, machines & baggies/jars work with 100% of their gameplay mechanics!
        val functional = when (def.functionalKey) {
            "seed:og_kush" -> FarmingItems.createSeed(StrainType.OG_KUSH, ProductRarity.STANDARD, clampedAmt)
            "seed:sour_diesel" -> FarmingItems.createSeed(StrainType.SOUR_DIESEL, ProductRarity.STANDARD, clampedAmt)
            "seed:green_crack" -> FarmingItems.createSeed(StrainType.GREEN_CRACK, ProductRarity.STANDARD, clampedAmt)
            "seed:granddaddy_purple" -> FarmingItems.createSeed(StrainType.GRANDDADDY_PURPLE, ProductRarity.STANDARD, clampedAmt)
            "bud:og_kush" -> FarmingItems.createBud(StrainType.OG_KUSH, ProductRarity.STANDARD, clampedAmt)
            "bud:sour_diesel" -> FarmingItems.createBud(StrainType.SOUR_DIESEL, ProductRarity.STANDARD, clampedAmt)
            "bud:green_crack" -> FarmingItems.createBud(StrainType.GREEN_CRACK, ProductRarity.STANDARD, clampedAmt)
            "bud:granddaddy_purple" -> FarmingItems.createBud(StrainType.GRANDDADDY_PURPLE, ProductRarity.STANDARD, clampedAmt)
            "coca_leaf" -> FarmingItems.createCocaLeaf(clampedAmt)
            "powder_rock" -> FarmingItems.createPowderRock(clampedAmt)
            "crystal_shard" -> FarmingItems.createCrystalShard(clampedAmt)
            "grow_pot" -> FarmingItems.createGrowPot(clampedAmt)
            "grow_tent" -> FarmingItems.createGrowTent(clampedAmt)
            "soil_basic" -> FarmingItems.createSoil(SoilType.BASIC, clampedAmt)
            "soil_long_life" -> FarmingItems.createSoil(SoilType.LONG_LIFE, clampedAmt)
            "soil_extra_long_life" -> FarmingItems.createSoil(SoilType.EXTRA_LONG_LIFE, clampedAmt)
            "fertilizer" -> FarmingItems.createAdditive(AdditiveType.FERTILIZER, clampedAmt)
            "pgr" -> FarmingItems.createAdditive(AdditiveType.PGR, clampedAmt)
            "speed_grow" -> FarmingItems.createAdditive(AdditiveType.SPEED_GROW, clampedAmt)
            "watering_can" -> FarmingItems.createWateringCan()
            "harvest_cutter" -> FarmingItems.createHarvestCutter()
            "electric_trimmers" -> FarmingItems.createElectricTrimmers()
            "baggie_empty" -> FarmingItems.createEmptyBaggie(clampedAmt)
            "jar_empty" -> FarmingItems.createEmptyJar(clampedAmt)
            "cuke" -> FarmingItems.createCuke(clampedAmt)
            "energy_drink" -> FarmingItems.createEnergyDrink(clampedAmt)
            "machine_packaging" -> FarmingItems.createMachineItem(CustomItemKind.MACHINE_PACKAGING, clampedAmt)
            "machine_mixing" -> FarmingItems.createMachineItem(CustomItemKind.MACHINE_MIXING, clampedAmt)
            "machine_drying" -> FarmingItems.createMachineItem(CustomItemKind.MACHINE_DRYING, clampedAmt)
            "machine_chemistry" -> FarmingItems.createMachineItem(CustomItemKind.MACHINE_CHEMISTRY, clampedAmt)
            "machine_lab_oven" -> FarmingItems.createMachineItem(CustomItemKind.MACHINE_LAB_OVEN, clampedAmt)
            "machine_cauldron" -> FarmingItems.createMachineItem(CustomItemKind.MACHINE_CAULDRON, clampedAmt)
            "machine_brick_press" -> FarmingItems.createMachineItem(CustomItemKind.MACHINE_BRICK_PRESS, clampedAmt)
            "pot_sprinkler" -> FarmingItems.createPotSprinkler(clampedAmt)
            "big_sprinkler" -> FarmingItems.createBigSprinkler(clampedAmt)
            "soil_pourer" -> FarmingItems.createSoilPourer(clampedAmt)
            else -> null
        }

        if (functional != null) {
            functional.editMeta { m ->
                m.persistentDataContainer.set(catalogIdKey, PersistentDataType.STRING, def.id)
                if (def.mixerEffect != null) {
                    m.persistentDataContainer.set(mixerEffectKey, PersistentDataType.STRING, def.mixerEffect)
                }
            }
            return functional
        }

        val maxStack = if (def.material.maxStackSize == 1) 1 else clampedAmt
        val (subText, subColor) = when (def.id) {
            "low_quality_pseudo" -> "★ Poor" to ProductRarity.POOR.color
            "pseudo" -> "★ Standard" to ProductRarity.STANDARD.color
            "high_quality_pseudo" -> "★ Premium" to ProductRarity.PREMIUM.color
            "baby_blue", "biker_crank", "glass", "cocaine_base", "liquid_meth",
            "liquid_baby_blue", "liquid_biker_crank", "liquid_glass", "coca_seed" -> "★ Standard" to ProductRarity.STANDARD.color
            else -> when (def.category) {
                Schedule1Category.MIXERS -> "Ingredient" to TextColor.color(0x58C4F6)
                Schedule1Category.WEAPONS_TOOLS -> "Tool / Weapon" to TextColor.color(0x58C4F6)
                Schedule1Category.MACHINES -> "Station" to TextColor.color(0x58C4F6)
                Schedule1Category.SKATEBOARDS -> "Vehicle" to TextColor.color(0xFACC15)
                Schedule1Category.FURNITURE_STORAGE -> "Furniture" to TextColor.color(0xA6ABB6)
                Schedule1Category.CLOTHING_MISC -> "Clothing" to TextColor.color(0xC87DFF)
                else -> def.category.displayName to TextColor.color(0x58C4F6)
            }
        }
        val footerText = when {
            def.mixerEffect != null -> "Effect: ${def.mixerEffect} | Value: \$${def.price.toInt()}"
            def.price > 0.0 -> "Value: \$${def.price.toInt()}"
            else -> null
        }

        return ItemStack(def.material, maxStack).apply {
            editMeta { m ->
                if (def.material == Material.PAPER) FarmingItems.applyPaperModel(m, def.customModelData) else m.setCustomModelData(def.customModelData)
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = def.displayName,
                    subtitleText = subText,
                    subtitleColor = subColor,
                    description = def.description,
                    footer = footerText
                )
                m.persistentDataContainer.set(catalogIdKey, PersistentDataType.STRING, def.id)
                if (def.mixerEffect != null) {
                    m.persistentDataContainer.set(mixerEffectKey, PersistentDataType.STRING, def.mixerEffect)
                }
            }
        }
    }
}
