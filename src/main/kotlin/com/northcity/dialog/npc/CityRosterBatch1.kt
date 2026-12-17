package com.northcity.dialog.npc

import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.Plugin
import java.io.File

object CityRosterBatch1 {
    const val REGION_1_ID = "rustside"
    const val REGION_1_NAME = "Rustside"

    val BUNDLED_SKIN_FILES: List<String> = listOf(
        "nc_cop_dante.png",
        "nc_cop_claire.png",
        "nc_cop_raymond.png",
        "nc_dr_nadia.png",
        "nc_nurse_omar.png",
        "nc_mech_victor.png",
        "nc_chef_mateo.png",
        "nc_barista_chloe.png",
        "nc_banker_arthur.png",
        "nc_lawyer_sofia.png",
        "nc_courier_devon.png",
        "nc_janitor_hank.png",
        "nc_dj_zara.png",
        "nc_pawn_sal.png",
        "nc_foreman_elena.png"
    )

    val POLICE_SKINS: List<String> = listOf(
        "nc_cop_dante.png",
        "nc_cop_claire.png",
        "nc_cop_raymond.png"
    )

    private val LEGACY_TEST_NPCS = listOf(
        "dr_lena.yml",
        "sewer_rico.yml",
        "officer_marcus.yml",
        "officer_kane.yml",
        "homeless_eddie.yml"
    )

    private val LEGACY_TEST_DIALOGUES = listOf(
        "marcus.yml",
        "sewer_tech.yml"
    )

    private val LEGACY_TEST_CUSTOMERS = listOf(
        "dr_lena", "kyle_cooley", "austin_steiner", "kathy_henderson",
        "jessi_waters", "beth_penn", "peter_file", "greg_figgle",
        "donna_martin", "ludwig_meyer", "dean_webster", "genghis_barn", "mrs_ming"
    )

    fun extractSkinsToFancyNpcs(plugin: Plugin, overwrite: Boolean = false): Int {
        val pluginsDir = plugin.dataFolder.parentFile ?: return 0
        val fancySkinsDir = File(pluginsDir, "FancyNpcs/skins")
        fancySkinsDir.mkdirs()
        var extracted = 0
        for (fileName in BUNDLED_SKIN_FILES) {
            val outFile = File(fancySkinsDir, fileName)
            if (outFile.exists() && !overwrite) continue
            runCatching {
                plugin.getResource("skins/$fileName")?.use { input ->
                    outFile.outputStream().use { output -> input.copyTo(output) }
                    extracted++
                }
            }
        }
        if (extracted > 0) {
            plugin.logger.info("[NorthCity] Extracted $extracted realistic NPC skin(s) to plugins/FancyNpcs/skins/!")
        }
        return extracted
    }

    /**
     * Installs Region 1 ("Rustside" — Poor Starter District, OG Kush Only):
     * - 10 Low-Budget Citizens ($65-$95)
     * - 2 Higher-Budget Citizens ($170-$185: Sal Moretti & Elena Rostova)
     * - 3 Police Officers patrolling Rustside 24 hours
     * - 15 Full Interactive Dialogues & 15 Local Skins
     */
    fun ensureBatch1Installed(plugin: Plugin, forceReinstall: Boolean = false) {
        extractSkinsToFancyNpcs(plugin, overwrite = forceReinstall)

        val flagFile = File(plugin.dataFolder, "roster_region1_rustside_v1.flag")
        val npcsDir = File(plugin.dataFolder, "npcs")
        val dlgDir = File(plugin.dataFolder, "dialogues")
        npcsDir.mkdirs()
        dlgDir.mkdirs()

        if (flagFile.exists() && !forceReinstall) {
            return
        }

        // 1. Delete legacy test NPC & dialogue YAML files
        var removedLegacy = 0
        for (oldNpc in LEGACY_TEST_NPCS) {
            val f = File(npcsDir, oldNpc)
            if (f.exists() && f.delete()) removedLegacy++
        }
        for (oldDlg in LEGACY_TEST_DIALOGUES) {
            val f = File(dlgDir, oldDlg)
            if (f.exists() && f.delete()) removedLegacy++
        }

        val stateFile = File(plugin.dataFolder, "npc_state.yml")
        if (stateFile.exists()) {
            val sy = YamlConfiguration.loadConfiguration(stateFile)
            for (legacyId in listOf("dr_lena", "sewer_rico", "officer_marcus", "officer_kane", "homeless_eddie")) {
                sy.set("states.$legacyId", null)
            }
            runCatching { sy.save(stateFile) }
        }

        // 2. Write all 15 Region 1 NPC profiles (3 Police + 12 Citizens)
        for ((id, yml) in NPC_YAMLS) {
            File(npcsDir, "$id.yml").writeText(yml, Charsets.UTF_8)
        }

        // 3. Write all 15 Interactive Dialogues
        for ((id, yml) in DIALOGUE_YAMLS) {
            File(dlgDir, "$id.yml").writeText(yml, Charsets.UTF_8)
        }

        // 4. Sync the 12 Rustside OG-Kush-Only Citizens into customers.yml (and purge legacy test customers)
        val custFile = File(plugin.dataFolder, "customers.yml")
        val cy = if (custFile.exists()) YamlConfiguration.loadConfiguration(custFile) else YamlConfiguration()
        for (oldCust in LEGACY_TEST_CUSTOMERS) {
            cy.set("customers.$oldCust", null)
        }
        for (c in BATCH1_CUSTOMER_ENTRIES) {
            val base = "customers.${c.id}"
            cy.set("$base.name", c.name)
            cy.set("$base.district", c.district)
            cy.set("$base.region-id", c.regionId)
            cy.set("$base.life-npc-id", c.id)
            cy.set("$base.skin", c.skin)
            cy.set("$base.living-status", c.livingStatus)
            cy.set("$base.max-budget", c.maxBudget)
            cy.set("$base.favorite-strain", c.favoriteStrain)
            cy.set("$base.allowed-strains", listOf("og_kush"))
            cy.set("$base.preferred-effects", c.preferredEffects)
        }
        runCatching { cy.save(custFile) }

        runCatching { flagFile.writeText("installed_v4.9.1_rustside_12citizens_3cops\n", Charsets.UTF_8) }
        plugin.logger.info("[NorthCity Roster] Installed Region 1 (Rustside): 10 Low-Budget + 2 Mid-Budget OG Kush Citizens + 3 Police Officers + 15 Dialogues & Skins! (Removed $removedLegacy legacy files)")
    }

    data class BatchCustomerMeta(
        val id: String,
        val name: String,
        val district: String,
        val regionId: String,
        val skin: String,
        val livingStatus: String,
        val maxBudget: Double,
        val favoriteStrain: String,
        val preferredEffects: List<String>
    )

    val BATCH1_CUSTOMER_ENTRIES: List<BatchCustomerMeta> = listOf(
        // 10 Low-Budget OG Kush Residents ($65 - $95)
        BatchCustomerMeta("dr_nadia", "Dr. Nadia Karim", REGION_1_NAME, REGION_1_ID, "nc_dr_nadia.png", "LOW", 95.0, "og_kush", listOf("Calming", "Refreshing")),
        BatchCustomerMeta("nurse_omar", "Nurse Omar Haddad", REGION_1_NAME, REGION_1_ID, "nc_nurse_omar.png", "LOW", 88.0, "og_kush", listOf("Calming", "Energizing")),
        BatchCustomerMeta("mech_victor", "Victor Russo", REGION_1_NAME, REGION_1_ID, "nc_mech_victor.png", "LOW", 90.0, "og_kush", listOf("Calming", "Athletic")),
        BatchCustomerMeta("chef_mateo", "Chef Mateo Cruz", REGION_1_NAME, REGION_1_ID, "nc_chef_mateo.png", "LOW", 92.0, "og_kush", listOf("Calming", "Calorie-Dense")),
        BatchCustomerMeta("barista_chloe", "Chloe Bennett", REGION_1_NAME, REGION_1_ID, "nc_barista_chloe.png", "LOW", 80.0, "og_kush", listOf("Calming", "Refreshing")),
        BatchCustomerMeta("banker_arthur", "Arthur Sterling", REGION_1_NAME, REGION_1_ID, "nc_banker_arthur.png", "LOW", 95.0, "og_kush", listOf("Calming", "Thought-Provoking")),
        BatchCustomerMeta("lawyer_sofia", "Sofia Al-Mansoor", REGION_1_NAME, REGION_1_ID, "nc_lawyer_sofia.png", "LOW", 94.0, "og_kush", listOf("Calming", "Bright-Eyed")),
        BatchCustomerMeta("courier_devon", "Devon Brooks", REGION_1_NAME, REGION_1_ID, "nc_courier_devon.png", "LOW", 72.0, "og_kush", listOf("Calming", "Sneaky")),
        BatchCustomerMeta("janitor_hank", "Hank Kowalski", REGION_1_NAME, REGION_1_ID, "nc_janitor_hank.png", "LOW", 65.0, "og_kush", listOf("Calming", "Foggy")),
        BatchCustomerMeta("dj_zara", "Zara Novak", REGION_1_NAME, REGION_1_ID, "nc_dj_zara.png", "LOW", 85.0, "og_kush", listOf("Calming", "Tropic Thunder")),
        // 2 Slightly Higher-Budget OG Kush Buyers ($170 - $185 — Buy 2-4x Units!)
        BatchCustomerMeta("pawn_sal", "Sal Moretti", REGION_1_NAME, REGION_1_ID, "nc_pawn_sal.png", "MIDDLE", 185.0, "og_kush", listOf("Calming", "Refreshing")),
        BatchCustomerMeta("foreman_elena", "Elena Rostova", REGION_1_NAME, REGION_1_ID, "nc_foreman_elena.png", "MIDDLE", 170.0, "og_kush", listOf("Calming", "Energizing"))
    )

    // ==========================================================
    // 15 Region-1 (Rustside) NPC Profiles: 3 Police + 12 Citizens
    // ==========================================================
    val NPC_YAMLS: LinkedHashMap<String, String> = linkedMapOf(
        // --- 3 POLICE OFFICERS (24H RUSTSIDE PATROL) ---
        "cop_dante" to """
            id: "cop_dante"
            name: "Sgt. Dante Morales"
            role: "COP"
            job: "cop"
            skin: "nc_cop_dante.png"
            story: "Morning shift sergeant patrolling Rustside main blocks and the motel strip."
            dialogue-id: "cop_dante"
            home-node: "police_hq"
            region-id: "rustside"
            personality:
              traits: [strict, observant, disciplined]
              speech-style: "formal"
              favorite-item: "coffee"
              hated-item: "contraband"
              nocturnal: false
            schedule:
              - time: "06:00"
                node: "main_street"
                action: "PATROL"
                activity: "rustside_morning_patrol"
              - time: "09:30"
                node: "north_hospital"
                action: "PATROL"
                activity: "clinic_watch"
              - time: "12:00"
                node: "town_square"
                action: "PATROL"
                activity: "midday_block_check"
              - time: "14:00"
                node: "police_hq"
                action: "ENTER_HOME"
                activity: "shift_handover"
        """.trimIndent() + "\n",

        "cop_claire" to """
            id: "cop_claire"
            name: "Officer Claire Vance"
            role: "COP"
            job: "cop"
            skin: "nc_cop_claire.png"
            story: "Afternoon and evening officer keeping Rustside corners and storefronts in check."
            dialogue-id: "cop_claire"
            home-node: "police_hq"
            region-id: "rustside"
            personality:
              traits: [alert, professional, fair]
              speech-style: "calm_firm"
              favorite-item: "donut"
              hated-item: "weapon"
              nocturnal: false
            schedule:
              - time: "06:00"
                node: "police_hq"
                action: "ENTER_HOME"
                activity: "off_duty_morning"
              - time: "14:00"
                node: "town_square"
                action: "PATROL"
                activity: "rustside_afternoon_patrol"
              - time: "17:30"
                node: "main_street"
                action: "PATROL"
                activity: "evening_rush_watch"
              - time: "22:00"
                node: "police_hq"
                action: "ENTER_HOME"
                activity: "end_of_watch"
        """.trimIndent() + "\n",

        "cop_raymond" to """
            id: "cop_raymond"
            name: "Lt. Raymond Shaw"
            role: "COP"
            job: "cop"
            skin: "nc_cop_raymond.png"
            story: "Veteran night lieutenant sweeping Rustside alleys after curfew."
            dialogue-id: "cop_raymond"
            home-node: "police_hq"
            region-id: "rustside"
            personality:
              traits: [tough, suspicious, night_owl]
              speech-style: "blunt"
              favorite-item: "energy_drink"
              hated-item: "contraband"
              nocturnal: true
            schedule:
              - time: "06:00"
                node: "police_hq"
                action: "ENTER_HOME"
                activity: "daytime_rest"
              - time: "22:00"
                node: "main_street"
                action: "PATROL"
                activity: "rustside_curfew_sweep"
              - time: "01:30"
                node: "sewer_north_exit"
                action: "PATROL"
                activity: "alley_patrol"
              - time: "04:00"
                node: "town_square"
                action: "PATROL"
                activity: "predawn_rounds"
        """.trimIndent() + "\n",

        // --- 10 LOW-BUDGET RUSTSIDE RESIDENTS ($65-$95, OG KUSH ONLY) ---
        "dr_nadia" to """
            id: "dr_nadia"
            name: "Dr. Nadia Karim"
            role: "CITIZEN"
            job: "doctor"
            skin: "nc_dr_nadia.png"
            story: "Underpaid community clinic doctor in Rustside trying to keep the neighborhood healthy."
            dialogue-id: "dr_nadia"
            home-node: "apt_nadia"
            region-id: "rustside"
            personality:
              traits: [empathetic, cautious, overworked]
              speech-style: "calm_professional"
              favorite-item: "coffee"
              hated-item: "weapon"
              knife-attack-chance: 0.12
              nocturnal: false
            schedule:
              - time: "06:30"
                node: "corner_cafe"
                action: "WALK_TO"
                activity: "morning_coffee"
              - time: "07:30"
                node: "north_hospital"
                action: "WALK_TO"
                activity: "rustside_clinic_shift"
              - time: "19:30"
                node: "apt_nadia"
                action: "ENTER_HOME"
                activity: "resting_home"
        """.trimIndent() + "\n",

        "nurse_omar" to """
            id: "nurse_omar"
            name: "Nurse Omar Haddad"
            role: "CITIZEN"
            job: "doctor"
            skin: "nc_nurse_omar.png"
            story: "Night clinic nurse in Rustside scraping by on long graveyard shifts."
            dialogue-id: "nurse_omar"
            home-node: "apt_omar"
            region-id: "rustside"
            personality:
              traits: [friendly, tired, observant]
              speech-style: "casual"
              favorite-item: "energy_drink"
              hated-item: "weapon"
              knife-attack-chance: 0.20
              nocturnal: true
            schedule:
              - time: "02:30"
                node: "apt_omar"
                action: "ENTER_HOME"
                activity: "sleeping_morning"
              - time: "13:30"
                node: "corner_cafe"
                action: "WALK_TO"
                activity: "pre_shift_snack"
              - time: "14:30"
                node: "north_hospital"
                action: "WALK_TO"
                activity: "night_clinic_shift"
        """.trimIndent() + "\n",

        "mech_victor" to """
            id: "mech_victor"
            name: "Victor Russo"
            role: "CITIZEN"
            job: "technician"
            skin: "nc_mech_victor.png"
            story: "Rustside backyard mechanic patching up old trucks on a tight budget."
            dialogue-id: "mech_victor"
            home-node: "docks_garage"
            region-id: "rustside"
            personality:
              traits: [gritty, loyal, streetwise]
              speech-style: "rough"
              favorite-item: "wrench"
              hated-item: "police_badge"
              knife-attack-chance: 0.65
              nocturnal: false
            schedule:
              - time: "08:00"
                node: "docks_garage"
                action: "WALK_TO"
                activity: "fixing_engines"
              - time: "15:00"
                node: "main_street"
                action: "WALK_TO"
                activity: "scrap_parts_run"
              - time: "21:00"
                node: "docks_garage"
                action: "ENTER_HOME"
                activity: "off_clock"
        """.trimIndent() + "\n",

        "chef_mateo" to """
            id: "chef_mateo"
            name: "Chef Mateo Cruz"
            role: "CITIZEN"
            job: "citizen"
            skin: "nc_chef_mateo.png"
            story: "Line cook at the Rustside corner diner flipping cheap late-night plates."
            dialogue-id: "chef_mateo"
            home-node: "downtown_bistro"
            region-id: "rustside"
            personality:
              traits: [warm, talkative, hardworking]
              speech-style: "energetic"
              favorite-item: "chili"
              hated-item: "trash"
              knife-attack-chance: 0.40
              nocturnal: false
            schedule:
              - time: "09:00"
                node: "town_square"
                action: "WALK_TO"
                activity: "buying_groceries"
              - time: "10:30"
                node: "downtown_bistro"
                action: "WALK_TO"
                activity: "diner_grill_shift"
              - time: "22:30"
                node: "downtown_bistro"
                action: "ENTER_HOME"
                activity: "diner_closed"
        """.trimIndent() + "\n",

        "barista_chloe" to """
            id: "barista_chloe"
            name: "Chloe Bennett"
            role: "CITIZEN"
            job: "citizen"
            skin: "nc_barista_chloe.png"
            story: "Part-time coffee counter clerk in Rustside working for minimum wage and tips."
            dialogue-id: "barista_chloe"
            home-node: "apt_chloe"
            region-id: "rustside"
            personality:
              traits: [cheerful, gossipy, cautious]
              speech-style: "friendly"
              favorite-item: "coffee"
              hated-item: "weapon"
              knife-attack-chance: 0.10
              nocturnal: false
            schedule:
              - time: "06:30"
                node: "corner_cafe"
                action: "WALK_TO"
                activity: "coffee_counter_shift"
              - time: "16:30"
                node: "town_square"
                action: "WALK_TO"
                activity: "walking_home"
              - time: "19:30"
                node: "apt_chloe"
                action: "ENTER_HOME"
                activity: "home_evening"
        """.trimIndent() + "\n",

        "banker_arthur" to """
            id: "banker_arthur"
            name: "Arthur Sterling"
            role: "CITIZEN"
            job: "citizen"
            skin: "nc_banker_arthur.png"
            story: "Retired bookkeeper living on a modest pension in a small Rustside flat."
            dialogue-id: "banker_arthur"
            home-node: "uptown_villa"
            region-id: "rustside"
            personality:
              traits: [frugal, quiet, discreet]
              speech-style: "formal"
              favorite-item: "newspaper"
              hated-item: "overpriced_goods"
              knife-attack-chance: 0.10
              nocturnal: false
            schedule:
              - time: "08:30"
                node: "main_street"
                action: "WALK_TO"
                activity: "morning_stroll"
              - time: "13:00"
                node: "corner_cafe"
                action: "WALK_TO"
                activity: "reading_paper"
              - time: "18:30"
                node: "uptown_villa"
                action: "ENTER_HOME"
                activity: "quiet_evening"
        """.trimIndent() + "\n",

        "lawyer_sofia" to """
            id: "lawyer_sofia"
            name: "Sofia Al-Mansoor"
            role: "CITIZEN"
            job: "citizen"
            skin: "nc_lawyer_sofia.png"
            story: "Rookie public defender renting a cramped storefront office in Rustside."
            dialogue-id: "lawyer_sofia"
            home-node: "downtown_office"
            region-id: "rustside"
            personality:
              traits: [sharp, ambitious, stressed]
              speech-style: "articulate"
              favorite-item: "coffee"
              hated-item: "carelessness"
              knife-attack-chance: 0.15
              nocturnal: false
            schedule:
              - time: "09:00"
                node: "downtown_office"
                action: "WALK_TO"
                activity: "legal_aid_cases"
              - time: "14:00"
                node: "town_square"
                action: "WALK_TO"
                activity: "case_walk"
              - time: "19:30"
                node: "downtown_office"
                action: "ENTER_HOME"
                activity: "off_duty"
        """.trimIndent() + "\n",

        "courier_devon" to """
            id: "courier_devon"
            name: "Devon Brooks"
            role: "CITIZEN"
            job: "citizen"
            skin: "nc_courier_devon.png"
            story: "Broke Rustside bike courier hustling small deliveries all afternoon."
            dialogue-id: "courier_devon"
            home-node: "westville_hub"
            region-id: "rustside"
            personality:
              traits: [energetic, streetwise, observant]
              speech-style: "slang"
              favorite-item: "skateboard"
              hated-item: "slow_traffic"
              knife-attack-chance: 0.35
              nocturnal: false
            schedule:
              - time: "07:30"
                node: "westville_hub"
                action: "WALK_TO"
                activity: "sorting_mail"
              - time: "11:00"
                node: "main_street"
                action: "WALK_TO"
                activity: "rustside_deliveries"
              - time: "16:00"
                node: "town_square"
                action: "WALK_TO"
                activity: "afternoon_run"
              - time: "21:00"
                node: "westville_hub"
                action: "ENTER_HOME"
                activity: "resting"
        """.trimIndent() + "\n",

        "janitor_hank" to """
            id: "janitor_hank"
            name: "Hank Kowalski"
            role: "CITIZEN"
            job: "technician"
            skin: "nc_janitor_hank.png"
            story: "Motel custodian in Rustside who counts every single dollar before spending."
            dialogue-id: "janitor_hank"
            home-node: "motel_office"
            region-id: "rustside"
            personality:
              traits: [grumpy, frugal, observant]
              speech-style: "blunt"
              favorite-item: "keys"
              hated-item: "vandals"
              knife-attack-chance: 0.30
              nocturnal: false
            schedule:
              - time: "05:30"
                node: "motel_office"
                action: "WALK_TO"
                activity: "sweeping_hallways"
              - time: "10:30"
                node: "corner_cafe"
                action: "WALK_TO"
                activity: "cheap_coffee"
              - time: "17:00"
                node: "motel_office"
                action: "ENTER_HOME"
                activity: "off_shift"
        """.trimIndent() + "\n",

        "dj_zara" to """
            id: "dj_zara"
            name: "Zara Novak"
            role: "CITIZEN"
            job: "citizen"
            skin: "nc_dj_zara.png"
            story: "Broke basement DJ spinning tracks at Rustside late-night hangouts."
            dialogue-id: "dj_zara"
            home-node: "suburbia_loft"
            region-id: "rustside"
            personality:
              traits: [creative, night_owl, bold]
              speech-style: "hip"
              favorite-item: "headphones"
              hated-item: "curfew"
              knife-attack-chance: 0.25
              nocturnal: true
            schedule:
              - time: "04:30"
                node: "suburbia_loft"
                action: "ENTER_HOME"
                activity: "sleeping_daytime"
              - time: "17:30"
                node: "town_square"
                action: "WALK_TO"
                activity: "sunset_hangout"
              - time: "21:30"
                node: "main_street"
                action: "WALK_TO"
                activity: "basement_set"
        """.trimIndent() + "\n",

        // --- 2 HIGHER-BUDGET RUSTSIDE OG KUSH BUYERS ($170-$185) ---
        "pawn_sal" to """
            id: "pawn_sal"
            name: "Sal Moretti"
            role: "CITIZEN"
            job: "citizen"
            skin: "nc_pawn_sal.png"
            story: "Owner of Rustside Pawn & Loan. Always keeps extra cash in his register and buys bigger OG Kush batches."
            dialogue-id: "pawn_sal"
            home-node: "main_street"
            region-id: "rustside"
            personality:
              traits: [shrewd, generous_for_quality, streetwise]
              speech-style: "confident"
              favorite-item: "gold_watch"
              hated-item: "low_quality"
              knife-attack-chance: 0.55
              nocturnal: false
            schedule:
              - time: "08:00"
                node: "main_street"
                action: "WALK_TO"
                activity: "running_pawnshop"
              - time: "14:00"
                node: "corner_cafe"
                action: "WALK_TO"
                activity: "counting_cash_lunch"
              - time: "16:00"
                node: "town_square"
                action: "WALK_TO"
                activity: "checking_rustside_deals"
              - time: "22:00"
                node: "main_street"
                action: "ENTER_HOME"
                activity: "locking_pawnshop"
        """.trimIndent() + "\n",

        "foreman_elena" to """
            id: "foreman_elena"
            name: "Elena Rostova"
            role: "CITIZEN"
            job: "technician"
            skin: "nc_foreman_elena.png"
            story: "Shift foreman at the Rustside freight yard. Earns overtime pay and regularly buys 2-4x OG Kush baggies."
            dialogue-id: "foreman_elena"
            home-node: "town_square"
            region-id: "rustside"
            personality:
              traits: [tough, fair, reliable]
              speech-style: "direct"
              favorite-item: "thermos"
              hated-item: "flaky_dealers"
              knife-attack-chance: 0.50
              nocturnal: false
            schedule:
              - time: "07:00"
                node: "town_square"
                action: "WALK_TO"
                activity: "crew_briefing"
              - time: "12:00"
                node: "main_street"
                action: "WALK_TO"
                activity: "freight_yard_check"
              - time: "17:30"
                node: "corner_cafe"
                action: "WALK_TO"
                activity: "after_work_coffee"
              - time: "21:30"
                node: "town_square"
                action: "ENTER_HOME"
                activity: "off_shift"
        """.trimIndent() + "\n"
    )

    // ==========================================================
    // 15 Region-1 (Rustside) Interactive Dialogues (All OG Kush Lore + Exit!)
    // ==========================================================
    val DIALOGUE_YAMLS: LinkedHashMap<String, String> = linkedMapOf(
        "cop_dante" to """
            speaker: "Sgt. Dante Morales"
            show-portrait: true
            name-color: "#56B4FF"
            freeze-mode: "POSITION"
            max-range: 4.5
            typing-ticks: 1
            start-page: "start"
            pages:
              start:
                text: "Morning, %player_name%. I run the early patrol across Rustside. Keep your pockets clean and stay off the alleys."
                answers:
                  1:
                    text: "Any trouble in Rustside lately?"
                    goto: "rustside_note"
                  2:
                    text: "Where's the clinic around here?"
                    goto: "clinic_dir"
                  3:
                    text: "Leave (Yes Sergeant)"
                    reply: "Move along safely. Don't make me write you up."
              rustside_note:
                text: "Word is someone's pushing cheap OG Kush near the motel. Catch anyone flashing contraband in daylight and it's straight under arrest."
                answers:
                  1:
                    text: "Leave (Understood)"
                    reply: "Good. Keep out of trouble."
              clinic_dir:
                text: "Just down the road — Dr. Nadia runs the Rustside clinic all morning. Use /map if you need street directions."
                answers:
                  1:
                    text: "Leave (Thanks)"
                    reply: "Stay sharp out there."
        """.trimIndent() + "\n",

        "cop_claire" to """
            speaker: "Officer Claire Vance"
            show-portrait: true
            name-color: "#56B4FF"
            freeze-mode: "POSITION"
            max-range: 4.5
            typing-ticks: 1
            start-page: "start"
            pages:
              start:
                text: "Good afternoon, %player_name%. Afternoon foot patrol in Rustside — keeping the storefronts and sidewalks safe."
                answers:
                  1:
                    text: "When does night curfew start?"
                    goto: "curfew"
                  2:
                    text: "Any tips for new residents?"
                    goto: "safety"
                  3:
                    text: "Leave (Have a good shift)"
                    reply: "You too, citizen. Stay on the right side of the law."
              curfew:
                text: "Lt. Shaw takes over Rustside at 10 PM. Anyone spotted making deals or holding illegal items gets chased on sight."
                answers:
                  1:
                    text: "Leave (Good to know)"
                    reply: "Keep it legal and we won't have any issues."
              safety:
                text: "Watch your pockets near the pawn shop and motel strip — pickpockets have been active lately."
                answers:
                  1:
                    text: "Leave (I'll be careful)"
                    reply: "Appreciated. Take care."
        """.trimIndent() + "\n",

        "cop_raymond" to """
            speaker: "Lt. Raymond Shaw"
            show-portrait: true
            name-color: "#56B4FF"
            freeze-mode: "POSITION"
            max-range: 4.5
            typing-ticks: 1
            start-page: "start"
            pages:
              start:
                text: "Late to be walking around Rustside, %player_name%. Night curfew is active — what's your business out here?"
                answers:
                  1:
                    text: "Just heading back to my motel room"
                    goto: "heading_home"
                  2:
                    text: "Are the alleys quiet tonight?"
                    goto: "alley_warn"
                  3:
                    text: "Leave (Moving along)"
                    reply: "Keep your hands visible where I can see them."
              heading_home:
                text: "Smart move. Stay on the lit main road and don't run if a patrol calls out to you."
                answers:
                  1:
                    text: "Leave (Goodnight Lieutenant)"
                    reply: "Move along."
              alley_warn:
                text: "Never quiet in Rustside after midnight. We've got units ready to converge if anyone starts dealing back there."
                answers:
                  1:
                    text: "Leave (I'll steer clear)"
                    reply: "See that you do."
        """.trimIndent() + "\n",

        "dr_nadia" to """
            speaker: "Dr. Nadia Karim"
            show-portrait: true
            name-color: "#4ADE80"
            freeze-mode: "POSITION"
            max-range: 4.5
            typing-ticks: 1
            start-page: "start"
            pages:
              start:
                text: "Hello %player_name%. Long shift at the Rustside free clinic — budget's tight, but we help everyone we can."
                answers:
                  1:
                    text: "How's life in Rustside?"
                    goto: "life"
                  2:
                    text: "What helps you unwind after work?"
                    goto: "unwind"
                  3:
                    text: "Leave (Take care Doctor)"
                    reply: "Stay healthy, %player_name%."
              life:
                text: "Folks here don't have much money, so everyone watches every dollar. If you're looking for bigger spenders, check Sal at the pawn shop."
                answers:
                  1:
                    text: "Leave (Good tip)"
                    reply: "Take care of yourself!"
              unwind:
                text: "Just a simple, affordable baggie of calming OG Kush after a 12-hour shift. Nothing pricey — I can't afford fancy strains."
                answers:
                  1:
                    text: "Leave (Noted)"
                    reply: "Appreciate the discretion."
        """.trimIndent() + "\n",

        "nurse_omar" to """
            speaker: "Nurse Omar Haddad"
            show-portrait: true
            name-color: "#58C4F6"
            freeze-mode: "POSITION"
            max-range: 4.5
            typing-ticks: 1
            start-page: "start"
            pages:
              start:
                text: "Yo %player_name%! Night clinic shift in Rustside never slows down. Everything good with you?"
                answers:
                  1:
                    text: "Tough working nights here?"
                    goto: "nights"
                  2:
                    text: "What do you usually buy?"
                    goto: "prefs"
                  3:
                    text: "Leave (Keep up the good work)"
                    reply: "Always! Try not to end up on my stretcher."
              nights:
                text: "Paycheck's small, rent's overdue, and Lt. Shaw patrols right outside our door after 10 PM."
                answers:
                  1:
                    text: "Leave (Hang in there)"
                    reply: "Will do, friend."
              prefs:
                text: "Only basic OG Kush — keeps me calm without draining my tiny paycheck. Bring a free sample if you're growing!"
                answers:
                  1:
                    text: "Leave (Got it)"
                    reply: "Catch you on my break!"
        """.trimIndent() + "\n",

        "mech_victor" to """
            speaker: "Victor Russo"
            show-portrait: true
            name-color: "#FB923C"
            freeze-mode: "POSITION"
            max-range: 4.5
            typing-ticks: 1
            start-page: "start"
            pages:
              start:
                text: "Watch the oil stains, %player_name%. Been fixing rusted-out Rustside trucks since sunrise. Need something?"
                answers:
                  1:
                    text: "Who's got cash around Rustside?"
                    goto: "rumor"
                  2:
                    text: "What do you smoke after work?"
                    goto: "prefs"
                  3:
                    text: "Leave (Back to work)"
                    reply: "Yeah, these rusted bolts won't loosen themselves."
              rumor:
                text: "Most of us are flat broke, except Elena Rostova from the freight yard and Sal over at the pawn shop — those two actually buy in bulk."
                answers:
                  1:
                    text: "Leave (Thanks Victor)"
                    reply: "Keep your head down."
              prefs:
                text: "Just plain OG Kush, cheap and steady. Don't try charging me uptown prices or I'll tell you to get lost."
                answers:
                  1:
                    text: "Leave (Fair enough)"
                    reply: "You know where my garage is."
        """.trimIndent() + "\n",

        "chef_mateo" to """
            speaker: "Chef Mateo Cruz"
            show-portrait: true
            name-color: "#FCC860"
            freeze-mode: "POSITION"
            max-range: 4.5
            typing-ticks: 1
            start-page: "start"
            pages:
              start:
                text: "Hola %player_name%! Rustside Diner — cheapest hot meal on the block. Everything good?"
                answers:
                  1:
                    text: "Business busy at the diner?"
                    goto: "diner"
                  2:
                    text: "What do you like after closing?"
                    goto: "prefs"
                  3:
                    text: "Leave (Smells great Chef)"
                    reply: "Come back anytime the grill's hot!"
              diner:
                text: "Whole neighborhood eats here — Hank, Chloe, Devon, even Elena grabs lunch with her crew."
                answers:
                  1:
                    text: "Leave (Nice spot)"
                    reply: "Keep hustling, amigo!"
              prefs:
                text: "A fair-priced baggie of OG Kush after I scrub the grill. Keep it affordable and I'll be a loyal regular."
                answers:
                  1:
                    text: "Leave (Deal!)"
                    reply: "Hit me up on the phone app!"
        """.trimIndent() + "\n",

        "barista_chloe" to """
            speaker: "Chloe Bennett"
            show-portrait: true
            name-color: "#4ADE80"
            freeze-mode: "POSITION"
            max-range: 4.5
            typing-ticks: 1
            start-page: "start"
            pages:
              start:
                text: "Hey %player_name%! Grabbing a quick Rustside coffee? Tips have been super slow today."
                answers:
                  1:
                    text: "Hear any neighborhood news?"
                    goto: "news"
                  2:
                    text: "Do you buy OG Kush?"
                    goto: "prefs"
                  3:
                    text: "Leave (See you Chloe)"
                    reply: "Have a great day!"
              news:
                text: "Everyone in Rustside sticks to OG Kush because nobody can afford the expensive stuff yet. Sal Moretti buys more than anyone else here!"
                answers:
                  1:
                    text: "Leave (Good to know!)"
                    reply: "Always happy to chat!"
              prefs:
                text: "Yep! Calming or refreshing OG Kush — usually just 1 baggie at a time since my budget is pretty small."
                answers:
                  1:
                    text: "Leave (I'll bring a sample)"
                    reply: "Awesome, see you around!"
        """.trimIndent() + "\n",

        "banker_arthur" to """
            speaker: "Arthur Sterling"
            show-portrait: true
            name-color: "#94A3B8"
            freeze-mode: "POSITION"
            max-range: 4.5
            typing-ticks: 1
            start-page: "start"
            pages:
              start:
                text: "Good day, %player_name%. Living quietly on my pension here in Rustside — prices keep climbing everywhere."
                answers:
                  1:
                    text: "Any money advice for starting out?"
                    goto: "advice"
                  2:
                    text: "What are you looking to buy?"
                    goto: "prefs"
                  3:
                    text: "Leave (Good day sir)"
                    reply: "Take care, young friend."
              advice:
                text: "Don't get greedy on prices with Rustside folks — our wallets are thin. Save up your cash, deposit at ATMs, and work toward better districts."
                answers:
                  1:
                    text: "Leave (Smart advice)"
                    reply: "Use it wisely."
              prefs:
                text: "Only mild, calming OG Kush within my modest budget. Keep the price reasonable and we'll get along nicely."
                answers:
                  1:
                    text: "Leave (Understood)"
                    reply: "Good day."
        """.trimIndent() + "\n",

        "lawyer_sofia" to """
            speaker: "Sofia Al-Mansoor"
            show-portrait: true
            name-color: "#C87DFF"
            freeze-mode: "POSITION"
            max-range: 4.5
            typing-ticks: 1
            start-page: "start"
            pages:
              start:
                text: "Hello %player_name%. Sofia Al-Mansoor, Rustside legal aid. Hopefully you aren't in trouble with Sgt. Morales."
                answers:
                  1:
                    text: "How do I avoid getting busted here?"
                    goto: "tip"
                  2:
                    text: "What helps after long cases?"
                    goto: "prefs"
                  3:
                    text: "Leave (Just saying hi)"
                    reply: "Stay out of handcuffs!"
              tip:
                text: "Never hold baggies in front of Rustside patrols, and break line of sight before slipping into your motel room."
                answers:
                  1:
                    text: "Leave (Thanks Sofia)"
                    reply: "Smart folks stay free."
              prefs:
                text: "Public defender pay barely covers rent, so I stick to budget-friendly OG Kush. Bring a sample whenever you harvest!"
                answers:
                  1:
                    text: "Leave (Will do)"
                    reply: "Talk soon."
        """.trimIndent() + "\n",

        "courier_devon" to """
            speaker: "Devon Brooks"
            show-portrait: true
            name-color: "#FCC860"
            freeze-mode: "POSITION"
            max-range: 4.5
            typing-ticks: 1
            start-page: "start"
            pages:
              start:
                text: "Yo %player_name%! Running parcels across Rustside all day for pocket change. What's up?"
                answers:
                  1:
                    text: "Know any shortcuts in Rustside?"
                    goto: "shortcuts"
                  2:
                    text: "Looking for OG Kush?"
                    goto: "prefs"
                  3:
                    text: "Leave (Catch you later)"
                    reply: "Peace! Watch out for patrols!"
              shortcuts:
                text: "Use your /map GPS — it traces the paved roads right around walls and fences so you never get stuck."
                answers:
                  1:
                    text: "Leave (Nice tip)"
                    reply: "See you out there!"
              prefs:
                text: "For sure, man! Just cheap OG Kush — I'm broke till payday so don't tax me too hard!"
                answers:
                  1:
                    text: "Leave (Got you)"
                    reply: "Hit me up with a sample!"
        """.trimIndent() + "\n",

        "janitor_hank" to """
            speaker: "Hank Kowalski"
            show-portrait: true
            name-color: "#94A3B8"
            freeze-mode: "POSITION"
            max-range: 4.5
            typing-ticks: 1
            start-page: "start"
            pages:
              start:
                text: "Hmph... wipe your boots before walking into the Rustside motel, %player_name%. What do you want?"
                answers:
                  1:
                    text: "Are the motel rooms private?"
                    goto: "motel"
                  2:
                    text: "Ever buy anything after work?"
                    goto: "prefs"
                  3:
                    text: "Leave (Sorry Hank)"
                    reply: "Yeah, yeah. Keep the noise down."
              motel:
                text: "Every room's locked tight to its owner. Cheap place to get your first couple of pots going."
                answers:
                  1:
                    text: "Leave (Thanks Hank)"
                    reply: "Just don't leave a mess!"
              prefs:
                text: "One cheap baggie of OG Kush when my back hurts. My budget's tightest on the block — don't push your luck."
                answers:
                  1:
                    text: "Leave (Fair deal)"
                    reply: "Keep it cheap and we're good."
        """.trimIndent() + "\n",

        "dj_zara" to """
            speaker: "Zara Novak"
            show-portrait: true
            name-color: "#C084FC"
            freeze-mode: "POSITION"
            max-range: 4.5
            typing-ticks: 1
            start-page: "start"
            pages:
              start:
                text: "Hey %player_name%! Rustside feels dead till sundown — that's when the basement speakers turn on."
                answers:
                  1:
                    text: "Any night dealing tips?"
                    goto: "night"
                  2:
                    text: "What's your go-to strain?"
                    goto: "prefs"
                  3:
                    text: "Leave (Enjoy the set)"
                    reply: "Keep the bass loud and the cops far!"
              night:
                text: "Night deals pay a little extra, just dodge Lt. Shaw's flashlight down Main Street."
                answers:
                  1:
                    text: "Leave (Got it)"
                    reply: "See you after dark!"
              prefs:
                text: "Clean OG Kush — bonus points if you mix a fun effect into it, just keep it affordable for a starving DJ!"
                answers:
                  1:
                    text: "Leave (I'll hook you up)"
                    reply: "Text my phone when it's ready!"
        """.trimIndent() + "\n",

        // --- 2 NEW HIGHER-BUDGET RUSTSIDE BUYERS ($170-$185) ---
        "pawn_sal" to """
            speaker: "Sal Moretti"
            show-portrait: true
            name-color: "#FACC15"
            freeze-mode: "POSITION"
            max-range: 4.5
            typing-ticks: 1
            start-page: "start"
            pages:
              start:
                text: "Hey kid, Sal Moretti — I run Rustside Pawn & Loan. Unlike half this neighborhood, I actually keep cash in my register."
                answers:
                  1:
                    text: "So you buy larger amounts?"
                    goto: "bulk"
                  2:
                    text: "What exactly are you looking for?"
                    goto: "prefs"
                  3:
                    text: "Leave (Catch you later Sal)"
                    reply: "Door's open till 10 PM. Bring quality."
              bulk:
                text: "You bet. Most Rustside locals only scrape up enough for one baggie — I'll gladly take 2 to 4 at a time if the OG Kush is solid."
                answers:
                  1:
                    text: "Leave (I'll keep you stocked)"
                    reply: "Now you're talking business!"
              prefs:
                text: "Straight OG Kush — calming or refreshing mixes are even better. Bring me a free sample first so I can test your batch."
                answers:
                  1:
                    text: "Leave (Sample coming right up)"
                    reply: "Don't disappoint me, %player_name%."
        """.trimIndent() + "\n",

        "foreman_elena" to """
            speaker: "Elena Rostova"
            show-portrait: true
            name-color: "#FACC15"
            freeze-mode: "POSITION"
            max-range: 4.5
            typing-ticks: 1
            start-page: "start"
            pages:
              start:
                text: "Hey %player_name%. Elena Rostova — I run the freight yard crew here in Rustside. Long hours, solid overtime pay."
                answers:
                  1:
                    text: "Do you buy for your whole shift?"
                    goto: "crew"
                  2:
                    text: "What kind of product do you want?"
                    goto: "prefs"
                  3:
                    text: "Leave (Stay safe on site)"
                    reply: "Always. Hard hats on, eyes open."
              crew:
                text: "Yeah, I pick up bigger orders than most folks in Rustside — usually 2 to 4 baggies of OG Kush so I'm set for the week."
                answers:
                  1:
                    text: "Leave (I'm your supplier)"
                    reply: "Prove your quality with a sample and you've got a regular."
              prefs:
                text: "Good OG Kush, especially calming or energizing mixes. Keep the price fair and I'll pay better than anyone else on this block except maybe Sal."
                answers:
                  1:
                    text: "Leave (Sounds like a plan)"
                    reply: "See you at the meetup spot!"
        """.trimIndent() + "\n"
    )
}
