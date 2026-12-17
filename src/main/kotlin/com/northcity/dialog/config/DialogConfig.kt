package com.northcity.dialog.config

import com.northcity.dialog.theme.DialogTheme
import com.northcity.dialog.theme.FreezeMode
import net.kyori.adventure.text.format.TextColor
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.Plugin
import java.io.File

data class MoneyHudConfig(
    val enabled: Boolean = true,
    val offsetX: Int = 94,
    val gapPx: Int = 3,
    val compactFormat: Boolean = true,
    val currencySymbol: String = "$",
    val cashEnabled: Boolean = true,
    val cashPlaceholder: String = "%vault_eco_balance%",
    val cashUseVaultFallback: Boolean = true,
    val bankEnabled: Boolean = true,
    val bankPlaceholder: String = "%vault_eco_bank_balance%",
    val bankUseVaultFallback: Boolean = false,
    val effectsEnabled: Boolean = true,
    val pollIntervalTicks: Int = 4,
    val ticksPerFrame: Int = 2,
    val gainColor: TextColor = TextColor.color(0x5BFF82),
    val lossColor: TextColor = TextColor.color(0xFF5E5E),
    val gainSound: String = "minecraft:entity.experience_orb.pickup",
    val lossSound: String = "minecraft:ui.button.click",
    val effectSoundVolume: Float = 0.45f
)

data class PoliceGearHookConfig(
    val pistolDisplayName: String = "Service Pistol",
    val pistolGiveCommand: String = "",
    val ammoDisplayName: String = "Pistol Magazine",
    val ammoGiveCommand: String = ""
)

data class PoliceConfig(
    val enabled: Boolean = true,
    val investigatingSeconds: Int = 30,
    val underArrestSeconds: Int = 45,
    val deadOrAliveSeconds: Int = 60,
    val investigatingMinCops: Int = 1,
    val investigatingMaxCops: Int = 2,
    val underArrestCops: Int = 5,
    val deadOrAliveCops: Int = 10,
    val autoDispatchBackup: Boolean = true,
    val copSightRange: Double = 22.0,
    val taserRange: Double = 7.5,
    val pistolRange: Double = 18.0,
    val pistolDamage: Double = 5.0,
    val taserCooldownTicks: Int = 50,
    val pistolCooldownTicks: Int = 32,
    val copCallCountdownSeconds: Double = 5.0,
    val gearHook: PoliceGearHookConfig = PoliceGearHookConfig()
)

data class StealConfig(
    val enabled: Boolean = true,
    val behindDistance: Double = 2.4,
    val timeoutTicks: Int = 90,
    val knifeAttackChance: Double = 0.50,
    val knifeDamage: Double = 4.0,
    val knifeChaseSeconds: Int = 18,
    val policeCallSeconds: Int = 5
)

data class NpcLifeConfig(
    val enabled: Boolean = true,
    val respawnDelayMinutes: Int = 20,
    val copDisarmedInGameDays: Int = 6,
    val proximitySpawnRadius: Double = 56.0,
    val walkSpeedPerTick: Double = 0.22
)

data class EconomyConfig(
    val atmWeeklyDepositLimit: Double = 10_000.0,
    val startingCashOnReset: Double = 0.0,
    val enforceItemRanks: Boolean = true,
    val supplierRequireZeroDebt: Boolean = false,
    val lockMainInventory: Boolean = true,
    val adminBypassInventoryLock: Boolean = true,
    val hideInventoryInPhone: Boolean = true,
    val requireApartmentForTime: Boolean = true,
    val personalTimeTicksPerSecond: Double = 16.67,
    val autoTriggerIntroOnJoin: Boolean = true,
    val introRejoinDelayTicks: Long = 40L,
    val onResetCommands: List<String> = listOf("typewriter trigger %player_name% first_join_intro")
)

data class DatabaseConfig(
    val type: String = "sqlite", // sqlite | mysql | yaml
    val sqliteFile: String = "northcity_data.db",
    val host: String = "127.0.0.1",
    val port: Int = 3306,
    val database: String = "northcity",
    val username: String = "root",
    val password: String = "",
    val useSsl: Boolean = false,
    val tablePrefix: String = "nc_"
)

data class PhoneConfig(
    val enabled: Boolean = true,
    val giveOnJoin: Boolean = true,
    val openOnSneakSwapHand: Boolean = true,
    val customerOrderIntervalSeconds: Int = 60,
    val supplierMeetupDurationSeconds: Int = 180,
    val dealerRequireAssignedCustomers: Boolean = true,
    val meetupWalkSpeedBpt: Double = 0.20,
    val meetupGraceTicks: Long = 600L,
    val allowWgFallbackSpot: Boolean = true
)

data class SalesConfig(
    val enabled: Boolean = true,
    val nightBonusMultiplier: Double = 1.20,
    val policeWitnessRange: Double = 14.0,
    val greedyRejectPoliceChance: Double = 0.25,
    val allowFreeDealerHireWithoutVault: Boolean = true,
    val dealerTickIntervalSeconds: Int = 5,
    val homelessBegChance: Double = 0.15,
    val homelessBegCooldownMinutes: Int = 15
)

data class ShopsConfig(
    val enabled: Boolean = true,
    val allowFreeIfNoVault: Boolean = true,
    val maxBulkBuy: Int = 10,
    val openSound: String = "minecraft:block.barrel.open",
    val buySound: String = "minecraft:entity.experience_orb.pickup"
)

data class PropertiesConfig(
    val enabled: Boolean = true,
    val worldName: String = "northcity_interiors",
    val gridSpacing: Int = 512,
    val baseY: Int = 64,
    val blockEntryWhileSpotted: Boolean = true,
    val allowFreeIfNoVault: Boolean = true,
    val maxGuestsPerProperty: Int = 5
)

data class ObjectivesHudConfig(
    val enabled: Boolean = true,
    val offsetX: Int = -470,
    val hideDuringDialogue: Boolean = false,
    val showNpcOrders: Boolean = true,
    val maxVisibleCards: Int = 4,
    val autoGpsTopOrder: Boolean = true
)

data class FarmingConfig(
    val enabled: Boolean = true,
    val onlyInProperties: Boolean = false,
    val growSpeedMultiplier: Double = 1.0,
    val growTentSpeedBonus: Double = 1.35,
    val hologramViewDistance: Double = 4.5,
    val sprinklerIntervalSeconds: Int = 8,
    val soilPourerIntervalSeconds: Int = 5
)

data class MachinesConfig(
    val enabled: Boolean = true,
    val onlyInProperties: Boolean = true,
    val requirePackagingContainers: Boolean = false,
    val packagingSeconds: Int = 6,
    val mixingSeconds: Int = 12,
    val dryingSeconds: Int = 45
)

data class VitalsConfig(
    val disableHunger: Boolean = true,
    val damageVignetteEnabled: Boolean = true,
    val lowHealthHeartbeat: Boolean = true,
    val xpBarStaminaEnabled: Boolean = true,
    val staminaDrainPerTick: Float = 0.0085f,
    val staminaJumpCost: Float = 0.06f,
    val staminaRegenWalkPerTick: Float = 0.0065f,
    val staminaRegenIdlePerTick: Float = 0.012f
)

object DialogConfig {
    @Volatile
    var baseTheme: DialogTheme = DialogTheme.NORTH_CITY
        private set

    @Volatile
    var moneyHud: MoneyHudConfig = MoneyHudConfig()
        private set

    @Volatile
    var police: PoliceConfig = PoliceConfig()
        private set

    @Volatile
    var steal: StealConfig = StealConfig()
        private set

    @Volatile
    var npcLife: NpcLifeConfig = NpcLifeConfig()
        private set

    @Volatile
    var economy: EconomyConfig = EconomyConfig()
        private set

    @Volatile
    var database: DatabaseConfig = DatabaseConfig()
        private set

    @Volatile
    var phone: PhoneConfig = PhoneConfig()
        private set

    @Volatile
    var sales: SalesConfig = SalesConfig()
        private set

    @Volatile
    var shops: ShopsConfig = ShopsConfig()
        private set

    @Volatile
    var properties: PropertiesConfig = PropertiesConfig()
        private set

    @Volatile
    var objectivesHud: ObjectivesHudConfig = ObjectivesHudConfig()
        private set

    @Volatile
    var farming: FarmingConfig = FarmingConfig()
        private set

    @Volatile
    var machines: MachinesConfig = MachinesConfig()
        private set

    @Volatile
    var vitals: VitalsConfig = VitalsConfig()
        private set

    @Volatile
    private var npcOverrides: Map<String, DialogTheme> = emptyMap()

    fun load(plugin: Plugin) {
        val file = File(plugin.dataFolder, "config.yml")
        if (!file.exists()) {
            file.parentFile?.mkdirs()
            file.writeText(DEFAULT_YAML, Charsets.UTF_8)
        }

        val yaml = YamlConfiguration.loadConfiguration(file)
        val defaults = DialogTheme.NORTH_CITY
        val base = DialogTheme(
            showFog = yaml.getBoolean("hud.show-fog", true),
            showPortrait = yaml.getBoolean("hud.show-portrait", true),
            showControlsHint = yaml.getBoolean("hud.show-controls-hint", true),
            nameColor = parseHex(yaml.getString("colors.name"), 0xFCC860),
            textColor = parseHex(yaml.getString("colors.text"), 0xE8EEF5),
            hintColor = parseHex(yaml.getString("colors.hint"), 0x8A98AE),
            optionColor = parseHex(yaml.getString("colors.option"), 0xA8B5C8),
            selectedOptionColor = parseHex(yaml.getString("colors.selected-option"), 0xFFF3D1),
            hintTyping = yaml.getString("hints.typing") ?: defaults.hintTyping,
            hintNext = yaml.getString("hints.next") ?: defaults.hintNext,
            hintOptions = yaml.getString("hints.options") ?: defaults.hintOptions,
            typingTicksPerChar = yaml.getInt("behavior.typing-ticks-per-char", 1).coerceIn(1, 20),
            maxRangeBlocks = yaml.getDouble("behavior.max-range-blocks", 4.0).coerceIn(1.5, 64.0),
            freezeMode = FreezeMode.parse(yaml.getString("behavior.freeze-mode")),
            hideChat = yaml.getBoolean("behavior.hide-chat", true),
            allowSneakExit = yaml.getBoolean("behavior.allow-sneak-exit", true),
            scrollCooldownMs = yaml.getLong("behavior.scroll-cooldown-ms", 110L).coerceIn(0L, 1000L),
            bedrockFallback = yaml.getBoolean("behavior.bedrock-fallback", true),
            typingSound = yaml.getString("sounds.typing") ?: "luxtw:dialog.type",
            scrollSound = yaml.getString("sounds.scroll") ?: "luxtw:dialog.scroll",
            confirmSound = yaml.getString("sounds.confirm") ?: "luxtw:dialog.confirm",
            soundVolume = yaml.getDouble("sounds.volume", 0.65).toFloat().coerceIn(0.0f, 2.0f)
        )
        baseTheme = base

        moneyHud = MoneyHudConfig(
            enabled = yaml.getBoolean("money-hud.enabled", true),
            offsetX = yaml.getInt("money-hud.offset-x", 94),
            gapPx = yaml.getInt("money-hud.gap-px", 3).coerceIn(0, 20),
            compactFormat = yaml.getBoolean("money-hud.compact-format", true),
            currencySymbol = yaml.getString("money-hud.currency-symbol") ?: "$",
            cashEnabled = yaml.getBoolean("money-hud.cash.enabled", true),
            cashPlaceholder = yaml.getString("money-hud.cash.placeholder") ?: "%vault_eco_balance%",
            cashUseVaultFallback = yaml.getBoolean("money-hud.cash.use-vault-fallback", true),
            bankEnabled = yaml.getBoolean("money-hud.bank.enabled", true),
            bankPlaceholder = yaml.getString("money-hud.bank.placeholder") ?: "%vault_eco_bank_balance%",
            bankUseVaultFallback = yaml.getBoolean("money-hud.bank.use-vault-fallback", false),
            effectsEnabled = yaml.getBoolean("money-hud.effects.enabled", true),
            pollIntervalTicks = yaml.getInt("money-hud.effects.poll-interval-ticks", 4).coerceIn(1, 40),
            ticksPerFrame = yaml.getInt("money-hud.effects.ticks-per-frame", 2).coerceIn(1, 6),
            gainColor = parseHex(yaml.getString("money-hud.effects.gain-color"), 0x5BFF82),
            lossColor = parseHex(yaml.getString("money-hud.effects.loss-color"), 0xFF5E5E),
            gainSound = yaml.getString("money-hud.effects.gain-sound") ?: "minecraft:entity.experience_orb.pickup",
            lossSound = yaml.getString("money-hud.effects.loss-sound") ?: "minecraft:ui.button.click",
            effectSoundVolume = yaml.getDouble("money-hud.effects.sound-volume", 0.45).toFloat().coerceIn(0.0f, 2.0f)
        )

        val invMin = yaml.getInt("police.counts.investigating-min", 1).coerceIn(1, 5)
        val invMax = yaml.getInt("police.counts.investigating-max", 2).coerceIn(invMin, 6)
        police = PoliceConfig(
            enabled = yaml.getBoolean("police.enabled", true),
            investigatingSeconds = yaml.getInt("police.investigating-seconds", 30).coerceIn(5, 600),
            underArrestSeconds = yaml.getInt("police.under-arrest-seconds", 45).coerceIn(5, 600),
            deadOrAliveSeconds = yaml.getInt("police.dead-or-alive-seconds", 60).coerceIn(5, 600),
            investigatingMinCops = invMin,
            investigatingMaxCops = invMax,
            underArrestCops = yaml.getInt("police.counts.under-arrest", 5).coerceIn(1, 20),
            deadOrAliveCops = yaml.getInt("police.counts.dead-or-alive", 10).coerceIn(1, 25),
            autoDispatchBackup = yaml.getBoolean("police.auto-dispatch-backup", true),
            copSightRange = yaml.getDouble("police.cop-sight-range", 22.0).coerceIn(6.0, 64.0),
            taserRange = yaml.getDouble("police.taser-range", 7.5).coerceIn(3.0, 20.0),
            pistolRange = yaml.getDouble("police.pistol-range", 18.0).coerceIn(5.0, 40.0),
            pistolDamage = yaml.getDouble("police.pistol-damage", 5.0).coerceIn(1.0, 20.0),
            taserCooldownTicks = yaml.getInt("police.taser-cooldown-ticks", 50).coerceIn(15, 200),
            pistolCooldownTicks = yaml.getInt("police.pistol-cooldown-ticks", 32).coerceIn(10, 200),
            copCallCountdownSeconds = yaml.getDouble("police.cop-call-countdown-seconds", 5.0).coerceIn(2.0, 20.0),
            gearHook = PoliceGearHookConfig(
                pistolDisplayName = yaml.getString("police.pocket-gear.pistol-name") ?: "Service Pistol",
                pistolGiveCommand = yaml.getString("police.pocket-gear.pistol-give-command") ?: "",
                ammoDisplayName = yaml.getString("police.pocket-gear.ammo-name") ?: "Pistol Magazine",
                ammoGiveCommand = yaml.getString("police.pocket-gear.ammo-give-command") ?: ""
            )
        )

        steal = StealConfig(
            enabled = yaml.getBoolean("steal.enabled", true),
            behindDistance = yaml.getDouble("steal.behind-distance", 2.4).coerceIn(1.5, 4.5),
            timeoutTicks = yaml.getInt("steal.timeout-ticks", 90).coerceIn(30, 200),
            knifeAttackChance = yaml.getDouble("steal.knife-attack-chance", 0.50).coerceIn(0.0, 1.0),
            knifeDamage = yaml.getDouble("steal.knife-damage", 4.0).coerceIn(1.0, 20.0),
            knifeChaseSeconds = yaml.getInt("steal.knife-chase-seconds", 18).coerceIn(5, 60),
            policeCallSeconds = yaml.getInt("steal.police-call-seconds", 5).coerceIn(2, 30)
        )

        npcLife = NpcLifeConfig(
            enabled = yaml.getBoolean("npc-life.enabled", true),
            respawnDelayMinutes = yaml.getInt("npc-life.respawn-delay-minutes", 20).coerceIn(1, 240),
            copDisarmedInGameDays = yaml.getInt("npc-life.cop-disarmed-in-game-days", 6).coerceIn(1, 30),
            proximitySpawnRadius = yaml.getDouble("npc-life.proximity-spawn-radius", 56.0).coerceIn(16.0, 128.0),
            walkSpeedPerTick = yaml.getDouble("npc-life.walk-speed-per-tick", 0.22).coerceIn(0.08, 0.5)
        )

        economy = EconomyConfig(
            atmWeeklyDepositLimit = yaml.getDouble("economy.atm-weekly-deposit-limit", 10_000.0).coerceAtLeast(100.0),
            startingCashOnReset = yaml.getDouble("economy.starting-cash-on-reset", 0.0).coerceAtLeast(0.0),
            enforceItemRanks = yaml.getBoolean("economy.enforce-item-ranks", true),
            supplierRequireZeroDebt = yaml.getBoolean("economy.supplier-require-zero-debt", false),
            lockMainInventory = yaml.getBoolean("economy.lock-main-inventory", true),
            adminBypassInventoryLock = yaml.getBoolean("economy.admin-bypass-inventory-lock", true),
            hideInventoryInPhone = yaml.getBoolean("economy.hide-inventory-in-phone", true),
            requireApartmentForTime = yaml.getBoolean("economy.require-apartment-for-time", true),
            personalTimeTicksPerSecond = yaml.getDouble("economy.personal-time-ticks-per-second", 16.67).coerceIn(1.0, 200.0),
            autoTriggerIntroOnJoin = yaml.getBoolean("economy.auto-trigger-intro-on-join", true),
            introRejoinDelayTicks = yaml.getLong("economy.intro-rejoin-delay-ticks", 40L).coerceIn(10L, 200L),
            onResetCommands = yaml.getStringList("economy.on-reset-commands").ifEmpty {
                listOf("typewriter trigger %player_name% first_join_intro")
            }
        )

        database = DatabaseConfig(
            type = (yaml.getString("database.type") ?: "sqlite").trim().lowercase(),
            sqliteFile = yaml.getString("database.sqlite-file") ?: "northcity_data.db",
            host = yaml.getString("database.host") ?: "127.0.0.1",
            port = yaml.getInt("database.port", 3306).coerceIn(1, 65535),
            database = yaml.getString("database.database") ?: "northcity",
            username = yaml.getString("database.username") ?: "root",
            password = yaml.getString("database.password") ?: "",
            useSsl = yaml.getBoolean("database.use-ssl", false),
            tablePrefix = (yaml.getString("database.table-prefix") ?: "nc_").replace(Regex("[^a-zA-Z0-9_]"), "")
        )

        phone = PhoneConfig(
            enabled = yaml.getBoolean("phone.enabled", true),
            giveOnJoin = yaml.getBoolean("phone.give-on-join", true),
            openOnSneakSwapHand = yaml.getBoolean("phone.open-on-sneak-swap-hand", true),
            customerOrderIntervalSeconds = yaml.getInt("phone.customer-order-interval-seconds", 60).coerceIn(15, 600),
            supplierMeetupDurationSeconds = yaml.getInt("phone.supplier-meetup-duration-seconds", 180).coerceIn(30, 900),
            dealerRequireAssignedCustomers = yaml.getBoolean("phone.dealer-require-assigned-customers", true),
            meetupWalkSpeedBpt = yaml.getDouble("phone.meetup-walk-speed-bpt", 0.20).coerceIn(0.08, 0.45),
            meetupGraceTicks = yaml.getLong("phone.meetup-grace-ticks", 600L).coerceIn(100L, 4000L),
            allowWgFallbackSpot = yaml.getBoolean("phone.allow-wg-fallback-spot", true)
        )

        sales = SalesConfig(
            enabled = yaml.getBoolean("sales.enabled", true),
            nightBonusMultiplier = yaml.getDouble("sales.night-bonus-multiplier", 1.20).coerceIn(1.0, 2.5),
            policeWitnessRange = yaml.getDouble("sales.police-witness-range", 14.0).coerceIn(0.0, 48.0),
            greedyRejectPoliceChance = yaml.getDouble("sales.greedy-reject-police-chance", 0.25).coerceIn(0.0, 1.0),
            allowFreeDealerHireWithoutVault = yaml.getBoolean("sales.allow-free-dealer-hire-without-vault", true),
            dealerTickIntervalSeconds = yaml.getInt("sales.dealer-tick-interval-seconds", 5).coerceIn(1, 60),
            homelessBegChance = yaml.getDouble("sales.homeless-beg-chance", 0.15).coerceIn(0.01, 1.0),
            homelessBegCooldownMinutes = yaml.getInt("sales.homeless-beg-cooldown-minutes", 15).coerceIn(1, 180)
        )

        shops = ShopsConfig(
            enabled = yaml.getBoolean("shops.enabled", true),
            allowFreeIfNoVault = yaml.getBoolean("shops.allow-free-if-no-vault", true),
            maxBulkBuy = yaml.getInt("shops.max-bulk-buy", 10).coerceIn(1, 64),
            openSound = yaml.getString("shops.open-sound") ?: "minecraft:block.barrel.open",
            buySound = yaml.getString("shops.buy-sound") ?: "minecraft:entity.experience_orb.pickup"
        )

        properties = PropertiesConfig(
            enabled = yaml.getBoolean("properties.enabled", true),
            worldName = yaml.getString("properties.world-name") ?: "northcity_interiors",
            gridSpacing = yaml.getInt("properties.grid-spacing", 512).coerceIn(128, 2048),
            baseY = yaml.getInt("properties.base-y", 64).coerceIn(16, 200),
            blockEntryWhileSpotted = yaml.getBoolean("properties.block-entry-while-spotted", true),
            allowFreeIfNoVault = yaml.getBoolean("properties.allow-free-if-no-vault", true),
            maxGuestsPerProperty = yaml.getInt("properties.max-guests-per-property", 5).coerceIn(0, 20)
        )

        objectivesHud = ObjectivesHudConfig(
            enabled = yaml.getBoolean("objectives-hud.enabled", true),
            offsetX = yaml.getInt("objectives-hud.offset-x", -470),
            hideDuringDialogue = yaml.getBoolean("objectives-hud.hide-during-dialogue", false),
            showNpcOrders = yaml.getBoolean("objectives-hud.show-npc-orders", true),
            maxVisibleCards = yaml.getInt("objectives-hud.max-visible-cards", 4).coerceIn(1, 4),
            autoGpsTopOrder = yaml.getBoolean("objectives-hud.auto-gps-top-order", true)
        )

        farming = FarmingConfig(
            enabled = yaml.getBoolean("farming.enabled", true),
            onlyInProperties = yaml.getBoolean("farming.only-in-properties", false),
            growSpeedMultiplier = yaml.getDouble("farming.grow-speed-multiplier", 1.0).coerceIn(0.1, 20.0),
            growTentSpeedBonus = yaml.getDouble("farming.grow-tent-speed-bonus", 1.35).coerceIn(1.0, 3.0),
            hologramViewDistance = yaml.getDouble("farming.hologram-view-distance", 4.5).coerceIn(2.0, 10.0),
            sprinklerIntervalSeconds = yaml.getInt("farming.sprinkler-interval-seconds", 8).coerceIn(2, 120),
            soilPourerIntervalSeconds = yaml.getInt("farming.soil-pourer-interval-seconds", 5).coerceIn(2, 120)
        )

        machines = MachinesConfig(
            enabled = yaml.getBoolean("machines.enabled", true),
            onlyInProperties = yaml.getBoolean("machines.only-in-properties", true),
            requirePackagingContainers = yaml.getBoolean("machines.require-packaging-containers", false),
            packagingSeconds = yaml.getInt("machines.packaging-seconds", 6).coerceIn(2, 300),
            mixingSeconds = yaml.getInt("machines.mixing-seconds", 12).coerceIn(2, 600),
            dryingSeconds = yaml.getInt("machines.drying-seconds", 45).coerceIn(5, 1800)
        )

        vitals = VitalsConfig(
            disableHunger = yaml.getBoolean("vitals.disable-hunger", true),
            damageVignetteEnabled = yaml.getBoolean("vitals.damage-vignette-enabled", true),
            lowHealthHeartbeat = yaml.getBoolean("vitals.low-health-heartbeat", true),
            xpBarStaminaEnabled = yaml.getBoolean("vitals.xp-bar-stamina-enabled", true),
            staminaDrainPerTick = yaml.getDouble("vitals.stamina-drain-per-tick", 0.0085).toFloat().coerceIn(0.001f, 0.05f),
            staminaJumpCost = yaml.getDouble("vitals.stamina-jump-cost", 0.06).toFloat().coerceIn(0.0f, 0.3f),
            staminaRegenWalkPerTick = yaml.getDouble("vitals.stamina-regen-walk-per-tick", 0.0065).toFloat().coerceIn(0.001f, 0.05f),
            staminaRegenIdlePerTick = yaml.getDouble("vitals.stamina-regen-idle-per-tick", 0.012).toFloat().coerceIn(0.001f, 0.05f)
        )

        val overrides = mutableMapOf<String, DialogTheme>()
        val section = yaml.getConfigurationSection("npc-overrides")
        if (section != null) {
            for (key in section.getKeys(false)) {
                val sub = section.getConfigurationSection(key) ?: continue
                val parsedGlyph = parseUnicodeChar(sub.getString("portrait-glyph")) ?: base.portraitGlyph
                val overrideTheme = base.copy(
                    id = key.lowercase(),
                    showPortrait = sub.getBoolean("show-portrait", base.showPortrait),
                    portraitGlyph = parsedGlyph,
                    nameColor = if (sub.contains("name-color")) parseHex(sub.getString("name-color"), base.nameColor.value()) else base.nameColor,
                    freezeMode = if (sub.contains("freeze-mode")) FreezeMode.parse(sub.getString("freeze-mode")) else base.freezeMode,
                    typingTicksPerChar = sub.getInt("typing-ticks-per-char", base.typingTicksPerChar).coerceIn(1, 20)
                )
                overrides[normalizeKey(key)] = overrideTheme
            }
        }
        npcOverrides = overrides
    }

    fun themeForSpeaker(speakerName: String): DialogTheme =
        npcOverrides[normalizeKey(speakerName)] ?: baseTheme

    fun setObjectivesOffsetX(plugin: Plugin, newOffsetX: Int) {
        val clamped = newOffsetX.coerceIn(-900, 400)
        objectivesHud = objectivesHud.copy(offsetX = clamped)
        val file = File(plugin.dataFolder, "config.yml")
        if (file.exists()) {
            val yaml = YamlConfiguration.loadConfiguration(file)
            yaml.set("objectives-hud.offset-x", clamped)
            runCatching { yaml.save(file) }
        }
    }

    fun overrideCount(): Int = npcOverrides.size

    fun parseHex(raw: String?, fallback: Int): TextColor {
        if (raw.isNullOrBlank()) return TextColor.color(fallback)
        val cleaned = raw.trim().removePrefix("#")
        return runCatching { TextColor.color(cleaned.toInt(16)) }.getOrDefault(TextColor.color(fallback))
    }

    fun parseUnicodeChar(raw: String?): Char? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        if (trimmed.startsWith("\\u", ignoreCase = true) && trimmed.length == 6) {
            return runCatching { trimmed.substring(2).toInt(16).toChar() }.getOrNull()
        }
        if (trimmed.startsWith("0x", ignoreCase = true)) {
            return runCatching { trimmed.substring(2).toInt(16).toChar() }.getOrNull()
        }
        return trimmed.firstOrNull()
    }

    private fun normalizeKey(raw: String): String =
        raw.replace(Regex("§[0-9a-fk-orA-FK-OR]"), "")
            .replace(Regex("<[^>]+>"), "")
            .trim()
            .lowercase()

    private val DEFAULT_YAML = """
        # ============================================
        # NorthCityDialog v5.2 Configuration (Paper 1.21.4)
        # Reload live in-game via: /ncdialog reload
        # ============================================
        hud:
          show-fog: true
          show-portrait: true
          show-controls-hint: true

        # Schedule 1 Left-Middle Quests / Objectives Frame
        objectives-hud:
          enabled: true
          offset-x: -470
          hide-during-dialogue: false
          # Stack active NPC Orders directly under the Main Quest (or at the top when no Main Quest is active)
          show-npc-orders: true
          # Max stacked HUD cards displayed simultaneously (extra orders stay queued & automatically shift up!)
          max-visible-cards: 4
          # Automatically lock Smart Road GPS onto NPC Order #1 when scheduled or promoted
          auto-gps-top-order: true

        # Schedule 1 Growing System (Grow Pots, Soil First, Water Before/After, Harvest Cutter)
        farming:
          enabled: true
          only-in-properties: false
          grow-speed-multiplier: 1.0
          grow-tent-speed-bonus: 1.35
          hologram-view-distance: 4.5
          sprinkler-interval-seconds: 8
          soil-pourer-interval-seconds: 5

        # Property Machines (Packaging Station Baggies/5x Jars, Mixing Station, Drying Rack)
        machines:
          enabled: true
          only-in-properties: true
          require-packaging-containers: false
          packaging-seconds: 6
          mixing-seconds: 12
          drying-seconds: 45

        # Bank, ATMs, Laundering & Player Reset (Typewriter first_join_intro compatibility)
        economy:
          atm-weekly-deposit-limit: 10000.0
          starting-cash-on-reset: 0.0
          enforce-item-ranks: true
          # If false, players can order dead drops up to their Supplier Credit Limit; if true, ANY unpaid debt blocks new orders
          supplier-require-zero-debt: false
          # Lock the 27 main inventory slots (only Hotbar allowed until player unlocks a Backpack!)
          lock-main-inventory: true
          # Admins in CREATIVE mode bypass inventory lock automatically while building
          admin-bypass-inventory-lock: true
          # Temporarily hide player inventory & hotbar items while the Vertical Phone is open
          hide-inventory-in-phone: true
          # Freeze new players at 07:00 AM Day 1 until they buy an apartment from the Landlord NPC or property door
          require-apartment-for-time: true
          # Personal clock speed in Minecraft ticks per real second (16.67 = ~1 in-game minute per real second)
          personal-time-ticks-per-second: 16.67
          # If true, brand-new players AND anyone who disconnected mid-intro automatically replay first_join_intro on join!
          auto-trigger-intro-on-join: true
          intro-rejoin-delay-ticks: 40
          on-reset-commands:
            - "typewriter trigger %player_name% first_join_intro"

        # Database Storage (SQLite default = single fast WAL file; switch to mysql for multi-server networks)
        database:
          # Options: sqlite | mysql | yaml
          type: "sqlite"
          sqlite-file: "northcity_data.db"
          host: "127.0.0.1"
          port: 3306
          database: "northcity"
          username: "root"
          password: ""
          use-ssl: false
          table-prefix: "nc_"

        # Smartphone System (Map, Dealers, Messages/Orders, Products, Suppliers & 4 Day Periods)
        phone:
          enabled: true
          give-on-join: true
          # Vanilla shortcut: Sneak + Press F (Swap Hand) opens Phone; /phone & /map bindable to P & M
          open-on-sneak-swap-hand: true
          customer-order-interval-seconds: 60
          supplier-meetup-duration-seconds: 180
          # Dealers sell passively to customers assigned via Phone -> Dealers App
          dealer-require-assigned-customers: true
          # Walking speed (blocks/tick) for customers heading to scheduled meetups (0.20 = ~4 blocks/sec)
          meetup-walk-speed-bpt: 0.20
          # Extra ticks grace after period ends so NPCs with long walks never cause missed deals
          meetup-grace-ticks: 600
          # If a customer's WorldGuard region has zero placed meetup spots, sample a safe walkable block inside that region
          allow-wg-fallback-spot: true

        # Street Sales (Baggies & Jars -> Citizens) + Hireable Dealers (Benji, Molly, Brad, Jane)
        sales:
          enabled: true
          # +20% Curfew / Night-time bonus between 19:00 and 05:00 in-game
          night-bonus-multiplier: 1.20
          # If a Police Officer sees you completing a street deal within this distance -> UNDER ARREST!
          police-witness-range: 14.0
          # Chance a citizen calls police if you reject-fail an overpriced deal
          greedy-reject-police-chance: 0.25
          allow-free-dealer-hire-without-vault: true
          dealer-tick-interval-seconds: 5
          # Chance (0.15 = 15%) a homeless NPC approaches when walking nearby, with 15 real-minute cooldown
          homeless-beg-chance: 0.15
          homeless-beg-cooldown-minutes: 15

        # NPC Shops (Dan's Hardware, Gas-Mart, Albert Hoover & Custom shops.yml)
        shops:
          enabled: true
          # If Vault economy plugin is not installed yet, allows free test purchases
          allow-free-if-no-vault: true
          max-bulk-buy: 10
          open-sound: "minecraft:block.barrel.open"
          buy-sound: "minecraft:entity.experience_orb.pickup"

        # Instanced Interior Grid Properties (One City Building -> Private Interior Per Player)
        properties:
          enabled: true
          world-name: "northcity_interiors"
          # Distance in blocks between separate player interior cells in the void world
          grid-spacing: 512
          base-y: 64
          # Prevents slipping inside a property while police actively have eyes on you ([SPOTTED!])
          block-entry-while-spotted: true
          # If Vault is not installed yet, allows testing property purchases for free
          allow-free-if-no-vault: true
          max-guests-per-property: 5

        # Schedule 1 NPC Life Cycle, 20m Death Respawn & 6 In-Game Days Cop Disarmament
        npc-life:
          enabled: true
          # Real minutes a killed NPC stays dead before returning to life
          respawn-delay-minutes: 20
          # In-game days a killed Police Officer stays WITHOUT their pistol after respawning
          cop-disarmed-in-game-days: 6
          # Only materialize physical NPC entities when a player is within this distance (saves TPS)
          proximity-spawn-radius: 56.0
          walk-speed-per-tick: 0.22

        # Schedule 1 Police Wanted Phases (Dynamic Officer Counts: 1-2 / 5 / 10)
        police:
          enabled: true
          investigating-seconds: 30
          under-arrest-seconds: 45
          dead-or-alive-seconds: 60
          auto-dispatch-backup: true
          counts:
            investigating-min: 1
            investigating-max: 2
            under-arrest: 5
            dead-or-alive: 10
          cop-sight-range: 22.0
          taser-range: 7.5
          pistol-range: 18.0
          pistol-damage: 5.0
          taser-cooldown-ticks: 50
          pistol-cooldown-ticks: 32
          cop-call-countdown-seconds: 5.0
          # Future Weapons Plugin Hook for Police Pocket Gear (Pistol + Ammo Magazine)
          # Leave give-command empty until you install your weapons plugin (e.g. "wm give %player_name% glock19")
          pocket-gear:
            pistol-name: "Service Pistol"
            pistol-give-command: ""
            ammo-name: "Pistol Magazine"
            ammo-give-command: ""

        # Clean Schedule 1 Vitals: No Hunger, Red Damage Vignette, XP Bar -> Stamina Bar
        vitals:
          disable-hunger: true
          damage-vignette-enabled: true
          low-health-heartbeat: true
          xp-bar-stamina-enabled: true
          stamina-drain-per-tick: 0.0085
          stamina-jump-cost: 0.06
          stamina-regen-walk-per-tick: 0.0065
          stamina-regen-idle-per-tick: 0.012

        # Stealth Pickpocketing (Shift behind ANY Citizen or Police Officer)
        steal:
          enabled: true
          behind-distance: 2.4
          timeout-ticks: 90
          knife-attack-chance: 0.50
          knife-damage: 4.0
          knife-chase-seconds: 18
          police-call-seconds: 5

        # Schedule 1 Cash & Bank Boxes + Rising/Fading Delta FX (+$300 / -$50)
        money-hud:
          enabled: true
          offset-x: 94
          gap-px: 3
          compact-format: true
          currency-symbol: "$"
          cash:
            enabled: true
            placeholder: "%vault_eco_balance%"
            use-vault-fallback: true
          bank:
            enabled: true
            placeholder: "%vault_eco_bank_balance%"
            use-vault-fallback: false
          effects:
            enabled: true
            poll-interval-ticks: 4
            ticks-per-frame: 2
            gain-color: "#5BFF82"
            loss-color: "#FF5E5E"
            gain-sound: "minecraft:entity.experience_orb.pickup"
            loss-sound: "minecraft:ui.button.click"
            sound-volume: 0.45

        colors:
          name: "#FCC860"
          text: "#E8EEF5"
          hint: "#8A98AE"
          option: "#A8B5C8"
          selected-option: "#FFF3D1"

        hints:
          typing: "<#FCC860>[F]</#FCC860> Skip   <#4E5B70>|</#4E5B70>   <#FCC860>[Shift]</#FCC860> Exit"
          next: "<#FCC860>[F]</#FCC860> Next   <#4E5B70>|</#4E5B70>   <#FCC860>[Shift]</#FCC860> Exit"
          options: "<#FCC860>[Scroll]</#FCC860> Select  <#4E5B70>|</#4E5B70>  <#FCC860>[F]</#FCC860> Confirm  <#4E5B70>|</#4E5B70>  <#FCC860>[Shift]</#FCC860> Exit"

        behavior:
          typing-ticks-per-char: 1
          max-range-blocks: 4.0
          freeze-mode: "POSITION"
          hide-chat: true
          allow-sneak-exit: true
          scroll-cooldown-ms: 110
          bedrock-fallback: true

        sounds:
          typing: "luxtw:dialog.type"
          scroll: "luxtw:dialog.scroll"
          confirm: "luxtw:dialog.confirm"
          volume: 0.65

        npc-overrides:
          "Officer Marcus":
            show-portrait: true
            name-color: "#56B4FF"
          "Officer Kane":
            show-portrait: true
            name-color: "#56B4FF"
          "Sewer Technician":
            show-portrait: true
            name-color: "#58B8C2"
    """.trimIndent() + "\n"
}
