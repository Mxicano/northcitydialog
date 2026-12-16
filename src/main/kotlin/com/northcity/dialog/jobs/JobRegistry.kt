package com.northcity.dialog.jobs

import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.steal.PocketLootItem
import com.northcity.dialog.steal.StealDifficulty
import org.bukkit.Material
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.Plugin
import java.io.File
import java.util.Random
import java.util.concurrent.ConcurrentHashMap

data class WhitelistLootEntry(
    val id: String,
    val displayName: String,
    val material: Material,
    val difficulty: StealDifficulty,
    val weight: Int = 10,
    val amount: Int = 1,
    val cashValue: Double = 0.0,
    val customModelData: Int? = null,
    val lore: List<String> = emptyList(),
    val giveCommand: String = ""
) {
    fun toPocketLoot(): PocketLootItem = PocketLootItem(
        displayName = displayName,
        material = material,
        difficulty = difficulty,
        cashValue = cashValue,
        amount = amount,
        customModelData = customModelData,
        customLore = lore,
        pluginGiveCommand = giveCommand
    )
}

data class NpcJobDefinition(
    val id: String,
    val displayName: String,
    val onlyPoliceGear: Boolean,
    val minItems: Int,
    val maxItems: Int,
    val lootWhitelist: List<WhitelistLootEntry>
)

object JobRegistry {
    private val jobs = ConcurrentHashMap<String, NpcJobDefinition>()

    fun load(plugin: Plugin) {
        val file = File(plugin.dataFolder, "jobs.yml")
        if (!file.exists()) {
            file.parentFile?.mkdirs()
            file.writeText(DEFAULT_JOBS_YML, Charsets.UTF_8)
        }

        jobs.clear()
        val yaml = YamlConfiguration.loadConfiguration(file)
        val root = yaml.getConfigurationSection("jobs") ?: return

        for (jobId in root.getKeys(false)) {
            val sec = root.getConfigurationSection(jobId) ?: continue
            val displayName = sec.getString("display-name") ?: jobId
            val onlyPolice = sec.getBoolean("only-police-gear", jobId.equals("cop", ignoreCase = true))
            val minItems = sec.getInt("min-items", 2).coerceIn(0, 5)
            val maxItems = sec.getInt("max-items", 4).coerceIn(minItems, 5)

            val entries = mutableListOf<WhitelistLootEntry>()
            val wlSec = sec.getConfigurationSection("loot-whitelist")
            if (wlSec != null) {
                for (itemKey in wlSec.getKeys(false)) {
                    val itemSec = wlSec.getConfigurationSection(itemKey) ?: continue
                    val matName = itemSec.getString("material") ?: "PAPER"
                    val mat = Material.matchMaterial(matName) ?: Material.PAPER
                    val diffStr = itemSec.getString("difficulty") ?: "COMMON"
                    val diff = StealDifficulty.entries.firstOrNull { it.name.equals(diffStr, ignoreCase = true) }
                        ?: StealDifficulty.COMMON
                    val cmdVal = if (itemSec.contains("custom-model-data")) itemSec.getInt("custom-model-data") else null
                    entries.add(
                        WhitelistLootEntry(
                            id = itemKey.lowercase(),
                            displayName = itemSec.getString("name") ?: itemKey,
                            material = mat,
                            difficulty = diff,
                            weight = itemSec.getInt("weight", 10).coerceAtLeast(1),
                            amount = itemSec.getInt("amount", 1).coerceIn(1, 64),
                            cashValue = itemSec.getDouble("cash-value", 0.0).coerceAtLeast(0.0),
                            customModelData = cmdVal,
                            lore = itemSec.getStringList("lore"),
                            giveCommand = itemSec.getString("give-command") ?: ""
                        )
                    )
                }
            }

            jobs[jobId.lowercase()] = NpcJobDefinition(
                id = jobId.lowercase(),
                displayName = displayName,
                onlyPoliceGear = onlyPolice,
                minItems = minItems,
                maxItems = maxItems,
                lootWhitelist = entries
            )
        }
    }

    fun get(jobId: String?): NpcJobDefinition? =
        if (jobId.isNullOrBlank()) null else jobs[jobId.lowercase()]

    fun allIds(): List<String> = jobs.keys.sorted()

    fun count(): Int = jobs.size

    fun generatePocketSlots(jobId: String, isCopDisarmed: Boolean, rng: Random): Array<PocketLootItem?> {
        val slots = arrayOfNulls<PocketLootItem>(5)
        val job = get(jobId) ?: get("citizen")

        if (job != null && job.onlyPoliceGear) {
            val gear = DialogConfig.police.gearHook
            val order = (0..4).shuffled(rng)
            var idx = 0
            if (!isCopDisarmed) {
                slots[order[idx++]] = PocketLootItem(
                    displayName = gear.pistolDisplayName,
                    material = Material.CROSSBOW,
                    difficulty = StealDifficulty.EPIC,
                    isPolicePistol = true,
                    customModelData = 1701,
                    pluginGiveCommand = gear.pistolGiveCommand
                )
            }
            slots[order[idx]] = PocketLootItem(
                displayName = gear.ammoDisplayName,
                material = Material.IRON_NUGGET,
                difficulty = StealDifficulty.RARE,
                isPoliceAmmo = true,
                customModelData = 1702,
                pluginGiveCommand = gear.ammoGiveCommand
            )
            return slots
        }

        val whitelist = job?.lootWhitelist ?: emptyList()
        if (whitelist.isEmpty()) return slots

        val minI = job!!.minItems
        val maxI = job.maxItems.coerceAtLeast(minI)
        val count = if (minI == maxI) minI else minI + rng.nextInt(maxI - minI + 1)
        val totalWeight = whitelist.sumOf { it.weight }.coerceAtLeast(1)
        val chosenSlots = (0..4).shuffled(rng).take(count)

        for (slotIdx in chosenSlots) {
            var roll = rng.nextInt(totalWeight)
            var picked = whitelist.first()
            for (entry in whitelist) {
                roll -= entry.weight
                if (roll < 0) {
                    picked = entry
                    break
                }
            }
            slots[slotIdx] = picked.toPocketLoot()
        }
        return slots
    }

    private val DEFAULT_JOBS_YML = """
        # ==============================================================
        # North City NPC Jobs & Pocket Loot Whitelist (jobs.yml)
        # Assign a job in each NPC file (npcs/*.yml -> job: "doctor")
        # Supports Custom Items via custom-model-data, lore, or give-command!
        # Reload live via: /ncdialog reload
        # ==============================================================
        jobs:
          # Police Officer: ONLY Service Pistol + Pistol Magazine in their bag
          cop:
            display-name: "Police Officer"
            only-police-gear: true

          # General Citizen: Random items drawn strictly from this whitelist
          citizen:
            display-name: "Citizen"
            only-police-gear: false
            min-items: 2
            max-items: 4
            loot-whitelist:
              loose_change:
                name: "Loose Change ($25)"
                material: PAPER
                difficulty: COMMON
                cash-value: 25
                weight: 30
              crumpled_bills:
                name: "Crumpled Bills ($55)"
                material: PAPER
                difficulty: COMMON
                cash-value: 55
                weight: 22
              cash_stack:
                name: "Cash Stack ($110)"
                material: EMERALD
                difficulty: UNCOMMON
                cash-value: 110
                weight: 14
              energy_drink:
                name: "Energy Drink"
                material: POTION
                custom-model-data: 1704
                difficulty: COMMON
                weight: 14
                lore:
                  - "Mixer ingredient for Mixing Station"
              cuke_can:
                name: "Cuke"
                material: POTION
                custom-model-data: 1703
                difficulty: COMMON
                weight: 14
                lore:
                  - "Refreshing Cuke can (Gas-Mart Mixer)"
              burner_phone:
                name: "Burner Phone"
                material: IRON_INGOT
                difficulty: UNCOMMON
                weight: 10
              gold_watch:
                name: "Gold Watch"
                material: CLOCK
                difficulty: RARE
                weight: 6
              thick_wad:
                name: "Thick Cash Wad ($260)"
                material: GOLD_INGOT
                difficulty: EPIC
                cash-value: 260
                weight: 3

          # Hospital Doctor
          doctor:
            display-name: "Hospital Doctor"
            only-police-gear: false
            min-items: 2
            max-items: 3
            loot-whitelist:
              clinic_medkit:
                name: "Clinic Medkit"
                material: GOLDEN_APPLE
                difficulty: UNCOMMON
                weight: 30
              bandage_roll:
                name: "Sterile Bandage"
                material: WHITE_WOOL
                difficulty: COMMON
                weight: 30
              doctor_cash:
                name: "Shift Pay ($140)"
                material: EMERALD
                difficulty: RARE
                cash-value: 140
                weight: 20
              hospital_keycard:
                name: "Hospital Keycard"
                material: AMETHYST_SHARD
                difficulty: EPIC
                weight: 8
                lore:
                  - "North City Medical Staff Access"

          # Underground Sewer Technician
          technician:
            display-name: "Sewer Technician"
            only-police-gear: false
            min-items: 2
            max-items: 3
            loot-whitelist:
              sewer_key:
                name: "Sewer Service Key"
                material: TRIPWIRE_HOOK
                difficulty: RARE
                weight: 25
              pocket_lighter:
                name: "Pocket Lighter"
                material: FLINT_AND_STEEL
                difficulty: COMMON
                weight: 25
              tech_cash:
                name: "Utility Cash ($85)"
                material: PAPER
                difficulty: UNCOMMON
                cash-value: 85
                weight: 25
              og_seed_custom:
                name: "OG Kush Seed"
                material: WHEAT_SEEDS
                custom-model-data: 1001
                difficulty: RARE
                weight: 10
                give-command: "ncdialog farm give %player_name% seed_og_kush 1"

          # Street Supplier / Dealer
          dealer:
            display-name: "Street Supplier"
            only-police-gear: false
            min-items: 2
            max-items: 4
            loot-whitelist:
              dealer_cash:
                name: "Street Cash ($180)"
                material: EMERALD
                difficulty: RARE
                cash-value: 180
                weight: 30
              seed_og:
                name: "OG Kush Seed"
                material: WHEAT_SEEDS
                custom-model-data: 1001
                difficulty: UNCOMMON
                weight: 20
                give-command: "ncdialog farm give %player_name% seed_og_kush 1"
              seed_sd:
                name: "Sour Diesel Seed"
                material: WHEAT_SEEDS
                custom-model-data: 1002
                difficulty: RARE
                weight: 15
                give-command: "ncdialog farm give %player_name% seed_sour_diesel 1"
              seed_gdp:
                name: "Granddaddy Purple Seed"
                material: WHEAT_SEEDS
                custom-model-data: 1004
                difficulty: EPIC
                weight: 8
                give-command: "ncdialog farm give %player_name% seed_granddaddy_purple 1"

          # Homeless / Street Beggar: Asks nearby players for $1-$15; minimal pocket items
          homeless:
            display-name: "Homeless"
            only-police-gear: false
            min-items: 1
            max-items: 2
            loot-whitelist:
              spare_coins:
                name: "Spare Coins ($4)"
                material: PAPER
                difficulty: COMMON
                cash-value: 4
                weight: 40
              empty_bottle:
                name: "Empty Glass Bottle"
                material: GLASS_BOTTLE
                difficulty: COMMON
                weight: 30
              old_lighter:
                name: "Old Pocket Lighter"
                material: FLINT_AND_STEEL
                difficulty: COMMON
                weight: 20
              crumpled_bills:
                name: "Crumpled Dollar Bills ($12)"
                material: PAPER
                difficulty: UNCOMMON
                cash-value: 10
                weight: 10
    """.trimIndent() + "\n"
}
