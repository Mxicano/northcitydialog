package com.northcity.dialog.npc

import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.Plugin
import java.io.File

object CityRosterBatch1 {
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
        "nc_dj_zara.png"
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

    /**
     * Auto-extracts all 13 bundled realistic 64x64 skins directly into `plugins/FancyNpcs/skins/`
     * so FancyNpcs loads them locally without any Mojang UUID lookup errors!
     */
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
     * One-time clean migration (or manual re-install via `/ncdialog npc installbatch1`):
     * 1. Deletes all legacy test NPCs & dialogues (`dr_lena`, `sewer_rico`, `officer_marcus`, `officer_kane`, `homeless_eddie`)
     * 2. Installs Batch 1: 10 unique Citizens/Workers/Doctors + 3 Police Officers covering 24 hours
     * 3. Installs 13 unique multi-page Dialogues (each ending with a clean Leave option)
     * 4. Registers the 10 Citizens in `customers.yml` linked to their real walking FancyNpc bodies!
     */
    fun ensureBatch1Installed(plugin: Plugin, forceReinstall: Boolean = false) {
        extractSkinsToFancyNpcs(plugin, overwrite = forceReinstall)

        val flagFile = File(plugin.dataFolder, "roster_batch1_installed.flag")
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

        // Clean legacy entries from npc_state.yml
        val stateFile = File(plugin.dataFolder, "npc_state.yml")
        if (stateFile.exists()) {
            val sy = YamlConfiguration.loadConfiguration(stateFile)
            for (legacyId in listOf("dr_lena", "sewer_rico", "officer_marcus", "officer_kane", "homeless_eddie")) {
                sy.set("states.$legacyId", null)
            }
            runCatching { sy.save(stateFile) }
        }

        // 2. Write all 13 Batch-1 NPC profiles (3 Police + 10 Citizens)
        for ((id, yml) in NPC_YAMLS) {
            val target = File(npcsDir, "$id.yml")
            if (!target.exists() || forceReinstall) {
                target.writeText(yml, Charsets.UTF_8)
            }
        }

        // 3. Write all 13 Batch-1 Interactive Dialogues
        for ((id, yml) in DIALOGUE_YAMLS) {
            val target = File(dlgDir, "$id.yml")
            if (!target.exists() || forceReinstall) {
                target.writeText(yml, Charsets.UTF_8)
            }
        }

        // 4. Sync the 10 Batch-1 Citizens into customers.yml (and remove legacy `dr_lena`)
        val custFile = File(plugin.dataFolder, "customers.yml")
        if (custFile.exists()) {
            val cy = YamlConfiguration.loadConfiguration(custFile)
            cy.set("customers.dr_lena", null)
            for (c in BATCH1_CUSTOMER_ENTRIES) {
                val base = "customers.${c.id}"
                if (forceReinstall || !cy.contains(base)) {
                    cy.set("$base.name", c.name)
                    cy.set("$base.district", c.district)
                    cy.set("$base.region-id", c.regionId)
                    cy.set("$base.life-npc-id", c.id)
                    cy.set("$base.skin", c.skin)
                    cy.set("$base.living-status", c.livingStatus)
                    cy.set("$base.favorite-strain", c.favoriteStrain)
                    cy.set("$base.preferred-effects", c.preferredEffects)
                }
            }
            runCatching { cy.save(custFile) }
        }

        runCatching { flagFile.writeText("installed_v4.9.0_batch1_10citizens_3cops\n", Charsets.UTF_8) }
        plugin.logger.info("[NorthCity Roster] Cleaned $removedLegacy legacy test file(s) & installed Batch 1 (10 Citizens + 3 Police Officers + 13 Dialogues + 13 Skins)!")
    }

    data class BatchCustomerMeta(
        val id: String,
        val name: String,
        val district: String,
        val regionId: String,
        val skin: String,
        val livingStatus: String,
        val favoriteStrain: String,
        val preferredEffects: List<String>
    )

    val BATCH1_CUSTOMER_ENTRIES: List<BatchCustomerMeta> = listOf(
        BatchCustomerMeta("dr_nadia", "Dr. Nadia Karim", "North City Hospital", "hospital", "nc_dr_nadia.png", "UPPER", "og_kush", listOf("Calming", "Refreshing")),
        BatchCustomerMeta("nurse_omar", "Nurse Omar Haddad", "North City Hospital", "hospital", "nc_nurse_omar.png", "MIDDLE", "sour_diesel", listOf("Energizing", "Refreshing")),
        BatchCustomerMeta("mech_victor", "Victor Russo", "Docks Garage", "docks", "nc_mech_victor.png", "MIDDLE", "green_crack", listOf("Energizing", "Athletic")),
        BatchCustomerMeta("chef_mateo", "Chef Mateo Cruz", "Downtown Bistro", "downtown", "nc_chef_mateo.png", "UPPER", "sour_diesel", listOf("Spicy", "Calorie-Dense")),
        BatchCustomerMeta("barista_chloe", "Chloe Bennett", "Northtown Cafe", "northtown", "nc_barista_chloe.png", "MIDDLE", "og_kush", listOf("Calming", "Energizing")),
        BatchCustomerMeta("banker_arthur", "Arthur Sterling", "Uptown Financial", "uptown", "nc_banker_arthur.png", "LUXURY", "granddaddy_purple", listOf("Sedating", "Thought-Provoking")),
        BatchCustomerMeta("lawyer_sofia", "Sofia Al-Mansoor", "Downtown Chambers", "downtown", "nc_lawyer_sofia.png", "LUXURY", "granddaddy_purple", listOf("Calming", "Bright-Eyed")),
        BatchCustomerMeta("courier_devon", "Devon Brooks", "Westville Express", "westville", "nc_courier_devon.png", "LOW", "green_crack", listOf("Athletic", "Sneaky")),
        BatchCustomerMeta("janitor_hank", "Hank Kowalski", "Motel Strip", "motel_strip", "nc_janitor_hank.png", "LOW", "og_kush", listOf("Calming", "Foggy")),
        BatchCustomerMeta("dj_zara", "Zara Novak", "Suburbia Lounge", "suburbia", "nc_dj_zara.png", "UPPER", "granddaddy_purple", listOf("Tropic Thunder", "Bright-Eyed"))
    )

    // ==========================================================
    // 13 Batch-1 NPC YAML Definitions (3 Rotating 24h Police + 10 Citizens)
    // ==========================================================
    val NPC_YAMLS: LinkedHashMap<String, String> = linkedMapOf(
        // --- 3 POLICE OFFICERS (24-HOUR SHIFT COVERAGE) ---
        "cop_dante" to """
            id: "cop_dante"
            name: "Sgt. Dante Morales"
            role: "COP"
            job: "cop"
            skin: "nc_cop_dante.png"
            story: "Morning shift sergeant known for sharp eyes, aviator shades, and zero tolerance for street deals."
            dialogue-id: "cop_dante"
            home-node: "police_hq"
            region-id: "motel_strip"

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
                activity: "morning_avenue_patrol"
              - time: "09:30"
                node: "north_hospital"
                action: "PATROL"
                activity: "hospital_perimeter_watch"
              - time: "12:00"
                node: "town_square"
                action: "PATROL"
                activity: "midday_plaza_check"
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
            story: "Afternoon and evening patrol officer who monitors Westville, Downtown shops, and busy crossroads."
            dialogue-id: "cop_claire"
            home-node: "police_hq"
            region-id: "downtown"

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
                activity: "afternoon_foot_patrol"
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
            story: "Veteran night-shift lieutenant enforcing curfew across Downtown alleys, Docks, and late-night blocks."
            dialogue-id: "cop_raymond"
            home-node: "police_hq"
            region-id: "docks"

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
                activity: "curfew_sweep"
              - time: "01:30"
                node: "sewer_north_exit"
                action: "PATROL"
                activity: "late_night_alley_check"
              - time: "04:00"
                node: "town_square"
                action: "PATROL"
                activity: "predawn_rounds"
        """.trimIndent() + "\n",

        // --- 10 CITIZENS / WORKERS / DOCTORS (BATCH 1 OF 50) ---
        "dr_nadia" to """
            id: "dr_nadia"
            name: "Dr. Nadia Karim"
            role: "CITIZEN"
            job: "doctor"
            skin: "nc_dr_nadia.png"
            story: "Chief physician at North City Hospital. Sharp, empathetic, and works 12-hour shifts."
            dialogue-id: "dr_nadia"
            home-node: "apt_nadia"
            region-id: "hospital"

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
                activity: "morning_espresso"
              - time: "07:30"
                node: "north_hospital"
                action: "WALK_TO"
                activity: "hospital_day_shift"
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
            story: "ER trauma nurse covering the late afternoon and midnight hospital shift."
            dialogue-id: "nurse_omar"
            home-node: "apt_omar"
            region-id: "hospital"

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
                activity: "hospital_er_shift"
        """.trimIndent() + "\n",

        "mech_victor" to """
            id: "mech_victor"
            name: "Victor Russo"
            role: "CITIZEN"
            job: "technician"
            skin: "nc_mech_victor.png"
            story: "Docks diesel mechanic who repairs cargo lifts and hears every late-night shipment rumor."
            dialogue-id: "mech_victor"
            home-node: "docks_garage"
            region-id: "docks"

            personality:
              traits: [gritty, loyal, streetwise]
              speech-style: "rough"
              favorite-item: "wrench"
              hated-item: "police_badge"
              knife-attack-chance: 0.70
              nocturnal: false

            schedule:
              - time: "08:00"
                node: "docks_garage"
                action: "WALK_TO"
                activity: "repairing_engines"
              - time: "15:00"
                node: "main_street"
                action: "WALK_TO"
                activity: "buying_parts"
              - time: "17:00"
                node: "docks_garage"
                action: "WALK_TO"
                activity: "closing_shop"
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
            story: "Passionate head chef at Downtown Bistro who loves bold spices and late dinner crowds."
            dialogue-id: "chef_mateo"
            home-node: "downtown_bistro"
            region-id: "downtown"

            personality:
              traits: [warm, talkative, perfectionist]
              speech-style: "energetic"
              favorite-item: "chili"
              hated-item: "trash"
              knife-attack-chance: 0.45
              nocturnal: false

            schedule:
              - time: "09:00"
                node: "town_square"
                action: "WALK_TO"
                activity: "market_ingredients"
              - time: "10:30"
                node: "downtown_bistro"
                action: "WALK_TO"
                activity: "cooking_service"
              - time: "22:30"
                node: "downtown_bistro"
                action: "ENTER_HOME"
                activity: "kitchen_closed"
        """.trimIndent() + "\n",

        "barista_chloe" to """
            id: "barista_chloe"
            name: "Chloe Bennett"
            role: "CITIZEN"
            job: "citizen"
            skin: "nc_barista_chloe.png"
            story: "Cheerful barista at Corner Cafe who knows every neighborhood rumor before 9 AM."
            dialogue-id: "barista_chloe"
            home-node: "apt_chloe"
            region-id: "northtown"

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
                activity: "opening_cafe"
              - time: "16:30"
                node: "town_square"
                action: "WALK_TO"
                activity: "afternoon_walk"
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
            story: "Wealthy Uptown investment advisor who values discretion, clean suits, and premium goods."
            dialogue-id: "banker_arthur"
            home-node: "uptown_villa"
            region-id: "uptown"

            personality:
              traits: [wealthy, refined, discreet]
              speech-style: "formal"
              favorite-item: "watch"
              hated-item: "cheap_goods"
              knife-attack-chance: 0.10
              nocturnal: false

            schedule:
              - time: "08:30"
                node: "main_street"
                action: "WALK_TO"
                activity: "bank_office_hours"
              - time: "13:00"
                node: "corner_cafe"
                action: "WALK_TO"
                activity: "business_lunch"
              - time: "18:30"
                node: "uptown_villa"
                action: "ENTER_HOME"
                activity: "evening_estate"
        """.trimIndent() + "\n",

        "lawyer_sofia" to """
            id: "lawyer_sofia"
            name: "Sofia Al-Mansoor"
            role: "CITIZEN"
            job: "citizen"
            skin: "nc_lawyer_sofia.png"
            story: "Sharp defense attorney in Downtown who knows every loophole in North City's police code."
            dialogue-id: "lawyer_sofia"
            home-node: "downtown_office"
            region-id: "downtown"

            personality:
              traits: [sharp, confident, calm]
              speech-style: "articulate"
              favorite-item: "briefcase"
              hated-item: "carelessness"
              knife-attack-chance: 0.15
              nocturnal: false

            schedule:
              - time: "09:00"
                node: "downtown_office"
                action: "WALK_TO"
                activity: "client_consultations"
              - time: "14:00"
                node: "town_square"
                action: "WALK_TO"
                activity: "courthouse_errands"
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
            story: "Fast-moving Westville parcel courier who knows every alley shortcut and dead-drop corner."
            dialogue-id: "courier_devon"
            home-node: "westville_hub"
            region-id: "westville"

            personality:
              traits: [energetic, streetwise, observant]
              speech-style: "slang"
              favorite-item: "skateboard"
              hated-item: "slow_traffic"
              knife-attack-chance: 0.40
              nocturnal: false

            schedule:
              - time: "07:30"
                node: "westville_hub"
                action: "WALK_TO"
                activity: "sorting_packages"
              - time: "11:00"
                node: "main_street"
                action: "WALK_TO"
                activity: "midday_deliveries"
              - time: "16:00"
                node: "town_square"
                action: "WALK_TO"
                activity: "express_dropoffs"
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
            story: "Grumpy Motel Strip custodian who keeps the hallways running and sees every late-night guest."
            dialogue-id: "janitor_hank"
            home-node: "motel_office"
            region-id: "motel_strip"

            personality:
              traits: [grumpy, observant, practical]
              speech-style: "blunt"
              favorite-item: "keys"
              hated-item: "vandals"
              knife-attack-chance: 0.35
              nocturnal: false

            schedule:
              - time: "05:30"
                node: "motel_office"
                action: "WALK_TO"
                activity: "early_cleaning"
              - time: "10:30"
                node: "corner_cafe"
                action: "WALK_TO"
                activity: "coffee_break"
              - time: "12:00"
                node: "motel_office"
                action: "WALK_TO"
                activity: "motel_maintenance"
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
            story: "Nocturnal synth-house DJ from Suburbia who comes alive after sunset and knows all the night owls."
            dialogue-id: "dj_zara"
            home-node: "suburbia_loft"
            region-id: "suburbia"

            personality:
              traits: [creative, night_owl, bold]
              speech-style: "hip"
              favorite-item: "headphones"
              hated-item: "curfew"
              knife-attack-chance: 0.30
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
                activity: "night_club_set"
        """.trimIndent() + "\n"
    )

    // ==========================================================
    // 13 Batch-1 Interactive Dialogues (Every Page Has Clean Choices + Exit!)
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
                text: "Morning, %player_name%. I run the early patrol down Main Street and the Motel Strip. Keep your pockets clean."
                answers:
                  1:
                    text: "Any trouble around the Motel Strip?"
                    goto: "motel_note"
                  2:
                    text: "Where is North City Hospital?"
                    goto: "hospital_dir"
                  3:
                    text: "Leave (Yes Sergeant)"
                    reply: "Move along safely. Don't make me write you up."
              motel_note:
                text: "Plenty of shady traffic behind the alleys lately. If I catch anyone flashing contraband or weapons in daylight, it's straight under arrest."
                answers:
                  1:
                    text: "Leave (Understood)"
                    reply: "Good. Keep out of trouble."
              hospital_dir:
                text: "Follow the main road east toward Northtown — Dr. Nadia Karim runs the morning clinic there. Use /map if you lose your bearings."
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
                text: "Good afternoon, %player_name%. North City PD has afternoon foot patrols all over Downtown and Westville."
                answers:
                  1:
                    text: "How strict is the evening curfew?"
                    goto: "curfew"
                  2:
                    text: "Any tips for staying safe?"
                    goto: "safety"
                  3:
                    text: "Leave (Have a good shift)"
                    reply: "You too, citizen. Stay on the right side of the law."
              curfew:
                text: "Once Lt. Shaw takes over at 10 PM, anyone spotted dealing or carrying illegal gear in the open gets pursued on sight."
                answers:
                  1:
                    text: "Leave (Good to know)"
                    reply: "Keep it legal and we won't have any issues."
              safety:
                text: "Watch your back around busy plazas — pickpockets have been targeting distracted locals, and even officers' belts!"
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
                text: "Late to be walking around North City, %player_name%. Night curfew is active — what's your business out here?"
                answers:
                  1:
                    text: "Just heading back to my place"
                    goto: "heading_home"
                  2:
                    text: "Heard the Docks get rough at night"
                    goto: "docks_warn"
                  3:
                    text: "Leave (Moving along)"
                    reply: "Keep your hands visible where I can see them."
              heading_home:
                text: "Smart move. Keep off the back alleys and don't let me catch you running away from a patrol unit."
                answers:
                  1:
                    text: "Leave (Goodnight Lieutenant)"
                    reply: "Move along."
              docks_warn:
                text: "Smugglers love the Docks after midnight. We've got units ready to converge if anyone starts trouble down by the warehouses."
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
                text: "Hello %player_name%. Another twelve-hour shift at North City Hospital — if you ever get bruised up out there, don't ignore it."
                answers:
                  1:
                    text: "How's the hospital holding up?"
                    goto: "hospital_talk"
                  2:
                    text: "What helps you unwind after shifts?"
                    goto: "unwind"
                  3:
                    text: "Leave (Take care Doctor)"
                    reply: "Stay healthy, %player_name%."
              hospital_talk:
                text: "Busy from 7 AM till sunset. Nurse Omar takes over the ER at night so I can finally catch some sleep."
                answers:
                  1:
                    text: "Leave (Good luck today)"
                    reply: "Thank you — I'll need another coffee first!"
              unwind:
                text: "Honestly? Something calming and refreshing like clean OG Kush helps take the edge off long shifts. Keep it between us."
                answers:
                  1:
                    text: "Leave (My lips are sealed)"
                    reply: "I appreciate discretion."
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
                text: "Yo %player_name%! Just running on caffeine and adrenaline for the night ER shift. Everything alright?"
                answers:
                  1:
                    text: "See many crazy night injuries?"
                    goto: "er_stories"
                  2:
                    text: "How do you stay awake till 2 AM?"
                    goto: "stay_awake"
                  3:
                    text: "Leave (Keep up the good work)"
                    reply: "Always! Try not to end up on my stretcher."
              er_stories:
                text: "Mostly skateboard wipeouts and folks picking fights with the wrong citizens in Downtown alleys."
                answers:
                  1:
                    text: "Leave (I'll watch my step)"
                    reply: "Smart call, friend."
              stay_awake:
                text: "Gas-Mart energy drinks... and if someone happens to carry energizing Sour Diesel, I'm definitely listening."
                answers:
                  1:
                    text: "Leave (Got it, see you around)"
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
                text: "Watch the grease, %player_name%. Been wrenching on Docks cargo lifts since sunrise. Need something?"
                answers:
                  1:
                    text: "Hear anything interesting at the Docks?"
                    goto: "docks_rumor"
                  2:
                    text: "What keeps you going on long repairs?"
                    goto: "prefs"
                  3:
                    text: "Leave (Back to work)"
                    reply: "Yeah, these pistons won't fix themselves."
              docks_rumor:
                text: "Warehouses down here are prime real estate if you're scaling up operations. Just watch out for Lt. Shaw after 10 PM."
                answers:
                  1:
                    text: "Leave (Thanks for the heads up)"
                    reply: "No problem. Keep your head down."
              prefs:
                text: "Anything athletic and energizing — Green Crack hits right when I've got twelve hours of steel work ahead."
                answers:
                  1:
                    text: "Leave (I'll remember that)"
                    reply: "You know where to find my garage."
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
                text: "Bienvenidos, %player_name%! Fresh herbs, hot pans, and the best bistro aroma in Downtown. Hungry?"
                answers:
                  1:
                    text: "What's the secret to your dishes?"
                    goto: "secret"
                  2:
                    text: "Who dines around Downtown?"
                    goto: "crowd"
                  3:
                    text: "Leave (Smells amazing Chef)"
                    reply: "Come back anytime my kitchen lights are on!"
              secret:
                text: "Bold flavor! I love spicy, calorie-dense mixes — even outside the kitchen, a punchy Sour Diesel blend inspires my menu."
                answers:
                  1:
                    text: "Leave (Great taste Chef)"
                    reply: "Haha, quality recognizes quality!"
              crowd:
                text: "Lawyers like Sofia, bankers from Uptown... big spenders with deep pockets if you offer top-grade goods."
                answers:
                  1:
                    text: "Leave (Good to know)"
                    reply: "Keep cooking up success, friend!"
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
                text: "Hey %player_name%! Welcome to Northtown — nothing beats a fresh morning roast before the city wakes up."
                answers:
                  1:
                    text: "Who stops by the cafe early?"
                    goto: "regulars"
                  2:
                    text: "Any favorite chill-out blend?"
                    goto: "chill"
                  3:
                    text: "Leave (See you later Chloe)"
                    reply: "Have an awesome day!"
              regulars:
                text: "Dr. Nadia grabs espresso at 6:30 sharp, Hank drops in from the Motel around 10:30, and Arthur comes for lunch!"
                answers:
                  1:
                    text: "Leave (You know everyone!)"
                    reply: "Perks of pouring half the city's coffee!"
              chill:
                text: "Something calming and lightly energizing — classic OG Kush hits the sweet spot after closing the espresso bar."
                answers:
                  1:
                    text: "Leave (Noted!)"
                    reply: "Text me on the phone app anytime!"
        """.trimIndent() + "\n",

        "banker_arthur" to """
            speaker: "Arthur Sterling"
            show-portrait: true
            name-color: "#FACC15"
            freeze-mode: "POSITION"
            max-range: 4.5
            typing-ticks: 1
            start-page: "start"
            pages:
              start:
                text: "Good day, %player_name%. Time is capital in Uptown — do we have business to discuss?"
                answers:
                  1:
                    text: "Any advice on managing big cash?"
                    goto: "finance"
                  2:
                    text: "What kind of quality do you buy?"
                    goto: "luxury_taste"
                  3:
                    text: "Leave (Excuse me, sir)"
                    reply: "Good day."
              finance:
                text: "ATMs cap weekly deposits strictly. Smart operators invest in front businesses like the Laundromat or Car Wash via their Bank App."
                answers:
                  1:
                    text: "Leave (Valuable advice)"
                    reply: "Use it wisely."
              luxury_taste:
                text: "I only pay top dollar for refined, sedating Granddaddy Purple — heavenly quality or nothing at all."
                answers:
                  1:
                    text: "Leave (I'll bring the finest)"
                    reply: "My budget rewards excellence."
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
                text: "Hello %player_name%. Sofia Al-Mansoor, defense counsel. Hopefully you're here socially and not needing bail."
                answers:
                  1:
                    text: "How do I stay clear of North City PD?"
                    goto: "legal_tip"
                  2:
                    text: "What helps you focus on long cases?"
                    goto: "focus"
                  3:
                    text: "Leave (Just saying hello)"
                    reply: "Keep my name handy if things ever get complicated."
              legal_tip:
                text: "Never hold packaged product or weapons in plain sight of an officer, and break line of sight before ducking into a property."
                answers:
                  1:
                    text: "Leave (Noted, counselor)"
                    reply: "Smart clients stay free clients."
              focus:
                text: "Calming, bright-eyed Granddaddy Purple keeps my head crystal clear during late-night briefs. I pay generously for top tier."
                answers:
                  1:
                    text: "Leave (I'll keep you stocked)"
                    reply: "Looking forward to doing business."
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
                text: "Yo %player_name%! Gotta keep moving — Westville deliveries never stop. Need the word on the street?"
                answers:
                  1:
                    text: "Fastest way to get around North City?"
                    goto: "speed_tip"
                  2:
                    text: "What's your go-to product?"
                    goto: "devon_taste"
                  3:
                    text: "Leave (Catch you later)"
                    reply: "Peace! Watch the corners!"
              speed_tip:
                text: "Grab a cruiser skateboard from Shred Shack and use your /map GPS — it routes right around walls and straight down the paved roads!"
                answers:
                  1:
                    text: "Leave (Awesome tip)"
                    reply: "See you flying down Main Street!"
              devon_taste:
                text: "Athletic or sneaky Green Crack! Keeps my legs light when I'm sprinting deliveries all afternoon."
                answers:
                  1:
                    text: "Leave (Got you covered)"
                    reply: "Hit me up whenever you got a sample!"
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
                text: "Hmph... don't track mud into the Motel Strip hallway, %player_name%. What do you want?"
                answers:
                  1:
                    text: "Is the Motel safe for storage?"
                    goto: "motel_safe"
                  2:
                    text: "Ever relax after work?"
                    goto: "hank_relax"
                  3:
                    text: "Leave (Sorry to bother you)"
                    reply: "Yeah, yeah. Keep the noise down at night."
              motel_safe:
                text: "Every tenant gets their own private locked room. Best starter spot in town to set up your first grow pots."
                answers:
                  1:
                    text: "Leave (Thanks Hank)"
                    reply: "Just don't flood the floor with sprinklers!"
              hank_relax:
                text: "A simple calming or foggy OG Kush baggie after 5 PM does wonders for my aching back. Nothing fancy."
                answers:
                  1:
                    text: "Leave (I'll bring some by)"
                    reply: "Keep the price fair and we're good."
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
                text: "Hey %player_name%! City finally wakes up once the sun drops. Ready for the night scene?"
                answers:
                  1:
                    text: "Why do you prefer the night shift?"
                    goto: "night_vibe"
                  2:
                    text: "What's your favorite party mix?"
                    goto: "party_mix"
                  3:
                    text: "Leave (Enjoy the set Zara)"
                    reply: "Keep the bass loud and the cops far!"
              night_vibe:
                text: "Neon lights, cooler air, and night-curfew street deals pay an extra bonus if you dodge Lt. Shaw's patrols."
                answers:
                  1:
                    text: "Leave (Good to know)"
                    reply: "See you under the streetlights!"
              party_mix:
                text: "Granddaddy Purple mixed with Tropic Thunder or Bright-Eyed effects — makes the whole set glow!"
                answers:
                  1:
                    text: "Leave (I'll cook up a batch)"
                    reply: "Hit my phone when it's ready!"
        """.trimIndent() + "\n"
    )
}
