package com.northcity.dialog.machine

import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.farming.CustomItemKind
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.farming.ProductRarity
import com.northcity.dialog.farming.StrainType
import com.northcity.dialog.phone.ProductCatalogManager
import com.northcity.dialog.progression.RankManager
import com.northcity.dialog.util.SafeStorage
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.block.data.type.Campfire
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Display
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

enum class MachineType(
    val id: String,
    val displayName: String,
    val accent: TextColor,
    val blockMaterial: Material,
    val itemKind: CustomItemKind
) {
    PACKAGING("packaging", "Packaging Station", TextColor.color(0x58B8C2), Material.SMITHING_TABLE, CustomItemKind.MACHINE_PACKAGING),
    MIXING("mixing", "Mixing Station", TextColor.color(0xC692FA), Material.BREWING_STAND, CustomItemKind.MACHINE_MIXING),
    DRYING("drying", "Drying Rack", TextColor.color(0xFCC860), Material.CAMPFIRE, CustomItemKind.MACHINE_DRYING),
    CHEMISTRY("chemistry", "Chemistry Station", TextColor.color(0x58C4F6), Material.BREWING_STAND, CustomItemKind.MACHINE_CHEMISTRY),
    LAB_OVEN("lab_oven", "Lab Oven", TextColor.color(0xFB923C), Material.BLAST_FURNACE, CustomItemKind.MACHINE_LAB_OVEN),
    CAULDRON("cauldron", "Cauldron", TextColor.color(0x7CD676), Material.CAULDRON, CustomItemKind.MACHINE_CAULDRON),
    BRICK_PRESS("brick_press", "Brick Press", TextColor.color(0xFACC15), Material.STONECUTTER, CustomItemKind.MACHINE_BRICK_PRESS);

    fun durationSeconds(): Int = when (this) {
        PACKAGING -> DialogConfig.machines.packagingSeconds
        MIXING -> DialogConfig.machines.mixingSeconds
        DRYING -> DialogConfig.machines.dryingSeconds
        CHEMISTRY -> 25
        LAB_OVEN -> 30
        CAULDRON -> 35
        BRICK_PRESS -> 12
    }

    companion object {
        fun fromItemKind(kind: CustomItemKind?): MachineType? = entries.firstOrNull { it.itemKind == kind }
        fun parse(raw: String?): MachineType? = entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
    }
}

data class PlacedMachine(
    val key: String,
    val type: MachineType,
    val worldName: String,
    val x: Int,
    val y: Int,
    val z: Int,
    var inputStrain: StrainType? = null,
    var inputCatalogId: String? = null,
    var inputRarity: ProductRarity = ProductRarity.STANDARD,
    var inputAmount: Int = 0,
    var inputMixed: Boolean = false,
    var outputAsJar: Boolean = false,
    var mixerId: String? = null,
    var mixerName: String? = null,
    var mixerEffect: String? = null,
    var recipeStep: Int = 0,
    var startedAtMs: Long = 0L,
    var durationMs: Long = 0L,
    var holoUuid: UUID? = null
) {
    fun blockLocation(): Location? {
        val w = Bukkit.getWorld(worldName) ?: return null
        return Location(w, x.toDouble(), y.toDouble(), z.toDouble())
    }

    fun hasInput(): Boolean = inputStrain != null || !inputCatalogId.isNullOrBlank()
    fun isProcessing(): Boolean = hasInput() && recipeStep == 0 && startedAtMs > 0L

    fun progress(nowMs: Long = System.currentTimeMillis()): Double {
        if (!isProcessing() || durationMs <= 0L) return 0.0
        return ((nowMs - startedAtMs).toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.0)
    }

    fun isReady(nowMs: Long = System.currentTimeMillis()): Boolean =
        isProcessing() && progress(nowMs) >= 1.0
}

object MachineManager : Listener {
    private val machines = ConcurrentHashMap<String, PlacedMachine>()
    private val VALID_MIXERS = setOf(
        Material.SUGAR, Material.GLOWSTONE_DUST, Material.HONEY_BOTTLE,
        Material.POTION, Material.REDSTONE, Material.COCOA_BEANS, Material.SWEET_BERRIES
    )
    private val PSEUDO_IDS = setOf("low_quality_pseudo", "pseudo", "high_quality_pseudo")
    private val LIQUID_LAB_IDS = setOf("liquid_meth", "liquid_baby_blue", "liquid_biker_crank", "liquid_glass", "cocaine_base")

    private lateinit var plugin: Plugin
    private lateinit var saveFile: File
    private var tickTask: BukkitTask? = null

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.saveFile = File(plugin.dataFolder, "property_machines.yml")
        loadMachines()
        Bukkit.getPluginManager().registerEvents(this, plugin)

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickMachines()
        }, 10L, 10L)
    }

    fun shutdown() {
        tickTask?.cancel()
        tickTask = null
        saveMachines()
        for (m in machines.values) {
            m.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
            m.holoUuid = null
        }
        machines.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun machineCount(): Int = machines.size
    fun hasMachineAt(worldName: String, x: Int, y: Int, z: Int): Boolean = machines.containsKey(keyOf(worldName, x, y, z))

    private fun keyOf(worldName: String, x: Int, y: Int, z: Int): String = "$worldName:$x:$y:$z"

    private fun catalogIdOf(stack: ItemStack?): String? {
        if (stack == null || stack.type.isAir) return null
        return stack.itemMeta?.persistentDataContainer
            ?.get(Schedule1Catalog.catalogIdKey, PersistentDataType.STRING)
            ?.lowercase()
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onPlaceMachine(event: BlockPlaceEvent) {
        if (!DialogConfig.machines.enabled) return
        val kind = FarmingItems.getKind(event.itemInHand)
        val mType = MachineType.fromItemKind(kind) ?: return
        val player = event.player

        if (DialogConfig.machines.onlyInProperties &&
            !player.world.name.equals(DialogConfig.properties.worldName, ignoreCase = true) &&
            !(com.northcity.dialog.util.AdminPermissions.isAdmin(player, com.northcity.dialog.util.AdminPermissions.BYPASS) && player.isSneaking)
        ) {
            event.isCancelled = true
            player.sendMessage(Component.text("[Machines] Place machines inside your owned Property!", TextColor.color(0xFF5E5E)))
            return
        }

        val b = event.blockPlaced
        val k = keyOf(b.world.name, b.x, b.y, b.z)

        Bukkit.getScheduler().runTask(plugin, Runnable {
            b.setType(mType.blockMaterial, false)
            if (mType == MachineType.DRYING) {
                (b.blockData as? Campfire)?.let { cf ->
                    cf.isLit = false
                    b.setBlockData(cf, false)
                }
            }
        })

        val placed = PlacedMachine(k, mType, b.world.name, b.x, b.y, b.z)
        machines[k] = placed
        updateHologram(placed, System.currentTimeMillis())
        saveMachines()
        playSound(player, "minecraft:block.anvil.place", 1.35f)
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onBreakMachine(event: BlockBreakEvent) {
        val b = event.block
        val k = keyOf(b.world.name, b.x, b.y, b.z)
        val machine = machines.remove(k) ?: return

        machine.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
        saveMachines()
        event.isDropItems = false
        val dropLoc = b.location.add(0.5, 0.5, 0.5)
        b.world.dropItemNaturally(dropLoc, FarmingItems.createMachineItem(machine.type.itemKind))
        val loadedStrain = machine.inputStrain
        if (loadedStrain != null && machine.inputAmount > 0) {
            b.world.dropItemNaturally(dropLoc, FarmingItems.createBud(loadedStrain, machine.inputRarity, machine.inputAmount, mixed = machine.inputMixed))
        } else if (!machine.inputCatalogId.isNullOrBlank() && machine.inputAmount > 0) {
            Schedule1Catalog.createItem(machine.inputCatalogId!!, machine.inputAmount)?.let {
                b.world.dropItemNaturally(dropLoc, it)
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onInteractMachine(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        if (event.action != Action.RIGHT_CLICK_BLOCK) return
        val b = event.clickedBlock ?: return
        val k = keyOf(b.world.name, b.x, b.y, b.z)
        val m = machines[k] ?: return

        event.isCancelled = true
        val player = event.player
        val nowMs = System.currentTimeMillis()

        if (m.isReady(nowMs)) {
            val (reward, xpReward) = buildMachineOutput(player, m)
            if (reward != null) {
                val leftovers = player.inventory.addItem(reward)
                for (extra in leftovers.values) {
                    player.world.dropItemNaturally(player.location, extra)
                }
            }
            resetMachineState(m)
            updateHologram(m, nowMs)
            saveMachines()

            playSound(player, "minecraft:entity.experience_orb.pickup", 1.45f)
            b.world.spawnParticle(Particle.HAPPY_VILLAGER, b.location.add(0.5, 1.1, 0.5), 10, 0.25, 0.15, 0.25)
            RankManager.addXp(player, xpReward, m.type.displayName)
            return
        }

        if (m.isProcessing()) {
            val remSec = (((m.startedAtMs + m.durationMs) - nowMs) / 1000L).coerceAtLeast(1L)
            player.sendMessage(
                Component.text("[${m.type.displayName}] ", m.type.accent)
                    .append(Component.text("Processing... ${remSec}s left.", NamedTextColor.GRAY))
            )
            return
        }

        val hand = player.inventory.itemInMainHand
        val handKind = FarmingItems.getKind(hand)
        val handCatId = catalogIdOf(hand)

        when (m.type) {
            MachineType.CHEMISTRY -> handleChemistryInput(player, m, hand, handCatId, nowMs)
            MachineType.LAB_OVEN -> handleLabOvenInput(player, m, hand, handCatId, nowMs)
            MachineType.CAULDRON -> handleCauldronInput(player, m, hand, handKind, handCatId, nowMs)
            MachineType.BRICK_PRESS -> handleBrickPressInput(player, m, hand, handKind, handCatId, nowMs)
            MachineType.PACKAGING, MachineType.MIXING, MachineType.DRYING ->
                handleClassicBudMachine(player, m, hand, handKind, nowMs)
        }
    }

    private fun buildMachineOutput(player: Player, m: PlacedMachine): Pair<ItemStack?, Int> {
        return when (m.type) {
            MachineType.PACKAGING -> {
                val st = m.inputStrain ?: return null to 0
                val item = if (m.outputAsJar) {
                    FarmingItems.createJar(st, m.inputRarity, 1, mixed = m.inputMixed)
                } else {
                    FarmingItems.createBaggie(st, m.inputRarity, m.inputAmount, mixed = m.inputMixed)
                }
                item to (if (m.outputAsJar) 25 else 12)
            }
            MachineType.MIXING -> {
                val st = m.inputStrain ?: return null to 0
                val mId = m.mixerId ?: "special_mix"
                val mName = m.mixerName ?: "Mixer"
                val mEff = m.mixerEffect ?: "Enhanced"
                val discovered = ProductCatalogManager.discoverCustomMix(player, st, mId, mName, mEff)
                FarmingItems.createBud(st, m.inputRarity, m.inputAmount, mixed = true, customMixName = discovered.displayName, customMixEffect = mEff) to 25
            }
            MachineType.DRYING -> {
                val st = m.inputStrain ?: return null to 0
                FarmingItems.createBud(st, m.inputRarity.upgrade(1), m.inputAmount, mixed = m.inputMixed) to 20
            }
            MachineType.CHEMISTRY -> {
                val outId = when (m.inputCatalogId) {
                    "high_quality_pseudo" -> "liquid_baby_blue"
                    "pseudo" -> "liquid_meth"
                    else -> "liquid_biker_crank"
                }
                Schedule1Catalog.createItem(outId, 1) to 30
            }
            MachineType.LAB_OVEN -> {
                val (outId, qty) = when (m.inputCatalogId) {
                    "liquid_baby_blue" -> "baby_blue" to 8
                    "liquid_glass" -> "glass" to 8
                    "liquid_biker_crank" -> "biker_crank" to 8
                    "cocaine_base" -> "cocaine" to 8
                    else -> "meth" to 8
                }
                Schedule1Catalog.createItem(outId, qty) to 40
            }
            MachineType.CAULDRON -> {
                Schedule1Catalog.createItem("cocaine_base", 1) to 35
            }
            MachineType.BRICK_PRESS -> {
                val st = m.inputStrain
                val item = if (st != null) {
                    val bCmd = when (st) {
                        StrainType.OG_KUSH -> 1901
                        StrainType.SOUR_DIESEL -> 1902
                        StrainType.GREEN_CRACK -> 1903
                        StrainType.GRANDDADDY_PURPLE -> 1904
                    }
                    FarmingItems.createBrick(st, st.displayName, bCmd, m.inputRarity, 1, m.inputMixed)
                } else if (m.inputCatalogId == "cocaine") {
                    FarmingItems.createBrick(null, "Refined Powder", 1906, m.inputRarity, 1, false)
                } else {
                    FarmingItems.createBrick(null, "Crystal Product", 1905, m.inputRarity, 1, false)
                }
                item to 45
            }
        }
    }

    private fun handleChemistryInput(player: Player, m: PlacedMachine, hand: ItemStack, handCatId: String?, nowMs: Long) {
        when (m.recipeStep) {
            0 -> {
                if (handCatId !in PSEUDO_IDS) {
                    player.sendMessage(Component.text("[Chemistry Station] Step 1: Right-click with Pseudo (Low/Standard/High Quality)!", m.type.accent))
                    return
                }
                consumeAmount(player, hand, 1)
                m.inputCatalogId = handCatId
                m.inputAmount = 1
                m.recipeStep = 1
                playSound(player, "minecraft:item.bottle.fill", 1.1f)
                player.sendMessage(Component.text("[Chemistry Station] Loaded Pseudo! Step 2: Add 1x Acid.", m.type.accent))
            }
            1 -> {
                if (handCatId != "acid") {
                    player.sendMessage(Component.text("[Chemistry Station] Step 2: Hold Acid & right-click!", m.type.accent))
                    return
                }
                consumeAmount(player, hand, 1)
                m.recipeStep = 2
                playSound(player, "minecraft:block.brewing_stand.brew", 1.0f)
                player.sendMessage(Component.text("[Chemistry Station] Added Acid! Step 3: Add 1x Phosphorus to start synthesis.", m.type.accent))
            }
            else -> {
                if (handCatId != "phosphorus") {
                    player.sendMessage(Component.text("[Chemistry Station] Step 3: Hold Phosphorus & right-click to cook!", m.type.accent))
                    return
                }
                consumeAmount(player, hand, 1)
                m.recipeStep = 0
                m.startedAtMs = nowMs
                m.durationMs = m.type.durationSeconds() * 1000L
                playSound(player, "minecraft:block.brewing_stand.brew", 1.35f)
            }
        }
        updateHologram(m, nowMs)
        saveMachines()
    }

    private fun handleLabOvenInput(player: Player, m: PlacedMachine, hand: ItemStack, handCatId: String?, nowMs: Long) {
        if (handCatId !in LIQUID_LAB_IDS) {
            player.sendMessage(Component.text("[Lab Oven] Right-click with Liquid Crystal Mix (from Chemistry Station) or Coca Paste Base (from Cauldron)!", m.type.accent))
            return
        }
        consumeAmount(player, hand, 1)
        m.inputCatalogId = handCatId
        m.inputAmount = 1
        m.recipeStep = 0
        m.startedAtMs = nowMs
        m.durationMs = m.type.durationSeconds() * 1000L
        playSound(player, "minecraft:block.blastfurnace.fire_crackle", 1.15f)
        updateHologram(m, nowMs)
        saveMachines()
    }

    private fun handleCauldronInput(player: Player, m: PlacedMachine, hand: ItemStack, handKind: CustomItemKind?, handCatId: String?, nowMs: Long) {
        if (m.recipeStep == 0) {
            val isCoca = (handKind == CustomItemKind.COCA_LEAF || handCatId == "coca_leaf")
            if (!isCoca || hand.amount < 4) {
                player.sendMessage(Component.text("[Cauldron] Step 1: Hold at least 4x Coca Leaf and right-click!", m.type.accent))
                return
            }
            consumeAmount(player, hand, 4)
            m.inputCatalogId = "coca_leaf"
            m.inputAmount = 4
            m.recipeStep = 1
            playSound(player, "minecraft:item.bucket.fill", 1.0f)
            player.sendMessage(Component.text("[Cauldron] Loaded 4x Coca Leaf! Step 2: Add 1x Gasoline to boil into Coca Paste Base.", m.type.accent))
        } else {
            if (handCatId != "gasoline") {
                player.sendMessage(Component.text("[Cauldron] Step 2: Hold 1x Gasoline (from Gas-Mart) & right-click!", m.type.accent))
                return
            }
            consumeAmount(player, hand, 1)
            m.recipeStep = 0
            m.startedAtMs = nowMs
            m.durationMs = m.type.durationSeconds() * 1000L
            playSound(player, "minecraft:block.campfire.crackle", 1.25f)
        }
        updateHologram(m, nowMs)
        saveMachines()
    }

    private fun handleBrickPressInput(player: Player, m: PlacedMachine, hand: ItemStack, handKind: CustomItemKind?, handCatId: String?, nowMs: Long) {
        val validBud = (handKind == CustomItemKind.BUD && FarmingItems.getStrain(hand) != null)
        val validHard = (handKind == CustomItemKind.CRYSTAL_SHARD || handKind == CustomItemKind.POWDER_ROCK || handCatId in setOf("meth", "baby_blue", "biker_crank", "glass", "cocaine"))
        if ((!validBud && !validHard) || hand.amount < 20) {
            player.sendMessage(Component.text("[Brick Press] Hold 20x Buds, Crystal Product, or Refined Powder to press into a 20x Brick!", m.type.accent))
            return
        }
        consumeAmount(player, hand, 20)
        m.inputStrain = if (validBud) FarmingItems.getStrain(hand) else null
        m.inputCatalogId = if (validBud) null else (handCatId ?: if (handKind == CustomItemKind.POWDER_ROCK) "cocaine" else "meth")
        m.inputRarity = FarmingItems.getRarity(hand)
        m.inputMixed = FarmingItems.isMixed(hand)
        m.inputAmount = 20
        m.recipeStep = 0
        m.startedAtMs = nowMs
        m.durationMs = m.type.durationSeconds() * 1000L
        playSound(player, "minecraft:block.piston.extend", 0.9f)
        updateHologram(m, nowMs)
        saveMachines()
    }

    private fun handleClassicBudMachine(player: Player, m: PlacedMachine, hand: ItemStack, handKind: CustomItemKind?, nowMs: Long) {
        if (m.type == MachineType.MIXING && m.recipeStep == 1) {
            if (Schedule1Catalog.isMixer(hand) || hand.type in VALID_MIXERS) {
                val catId = catalogIdOf(hand)
                val catDef = Schedule1Catalog.get(catId)
                m.mixerId = catDef?.id ?: hand.type.name.lowercase()
                m.mixerName = catDef?.displayName ?: hand.type.name.lowercase().replace("_", " ").replaceFirstChar { it.uppercase() }
                m.mixerEffect = Schedule1Catalog.getMixerEffect(hand) ?: "Enhanced"
                consumeAmount(player, hand, 1)
                m.recipeStep = 0
                m.startedAtMs = nowMs
                m.durationMs = m.type.durationSeconds() * 1000L
                updateHologram(m, nowMs)
                saveMachines()
                playSound(player, "minecraft:block.brewing_stand.brew", 1.15f)
            } else {
                player.sendMessage(Component.text("[Mixing Station] Hold any Gas-Mart Mixer (Cuke / Banana / Donut / Energy Drink / Chili / Addy...) & right-click!", m.type.accent))
            }
            return
        }

        if (handKind != CustomItemKind.BUD) {
            player.sendMessage(Component.text("[${m.type.displayName}] Hold harvested Buds in your main hand and right-click to load!", m.type.accent))
            return
        }

        val strain = FarmingItems.getStrain(hand) ?: return
        val rarity = FarmingItems.getRarity(hand)
        val mixed = FarmingItems.isMixed(hand)

        if (m.type == MachineType.DRYING && rarity == ProductRarity.HEAVENLY) {
            player.sendMessage(Component.text("[Drying Rack] These buds are already HEAVENLY (Max Rarity)!", TextColor.color(0xFACC15)))
            return
        }
        if (m.type == MachineType.MIXING && mixed) {
            player.sendMessage(Component.text("[Mixing Station] This batch is already mixed!", NamedTextColor.YELLOW))
            return
        }

        val wantsJar = (m.type == MachineType.PACKAGING && player.isSneaking && hand.amount >= 5)
        val loadCount = if (wantsJar) 5 else hand.amount.coerceIn(1, 4)

        if (m.type == MachineType.PACKAGING && DialogConfig.machines.requirePackagingContainers && player.gameMode != GameMode.CREATIVE) {
            val reqKind = if (wantsJar) CustomItemKind.JAR_EMPTY else CustomItemKind.BAGGIE_EMPTY
            val reqCount = if (wantsJar) 1 else loadCount
            if (!consumePackagingContainers(player, reqKind, reqCount)) {
                val containerName = if (wantsJar) "1x Empty Jar" else "${loadCount}x Empty Baggie(s)"
                player.sendMessage(Component.text("[Packaging Station] You need $containerName in your inventory!", TextColor.color(0xFF5E5E)))
                return
            }
        }

        consumeAmount(player, hand, loadCount)
        m.inputStrain = strain
        m.inputRarity = rarity
        m.inputAmount = loadCount
        m.inputMixed = mixed
        m.outputAsJar = wantsJar

        if (m.type == MachineType.MIXING) {
            m.recipeStep = 1
            m.startedAtMs = 0L
            m.durationMs = 0L
            playSound(player, "minecraft:item.bottle.fill", 1.1f)
            player.sendMessage(Component.text("[Mixing Station] Loaded ${loadCount}x ${strain.displayName}. Now right-click with any Gas-Mart Mixer!", m.type.accent))
        } else {
            m.recipeStep = 0
            m.startedAtMs = nowMs
            m.durationMs = m.type.durationSeconds() * 1000L
            playSound(player, "minecraft:block.barrel.open", 1.25f)
        }
        updateHologram(m, nowMs)
        saveMachines()
    }

    private fun resetMachineState(m: PlacedMachine) {
        m.inputStrain = null
        m.inputCatalogId = null
        m.inputAmount = 0
        m.inputMixed = false
        m.outputAsJar = false
        m.mixerId = null
        m.mixerName = null
        m.mixerEffect = null
        m.recipeStep = 0
        m.startedAtMs = 0L
        m.durationMs = 0L
    }

    private fun tickMachines() {
        val nowMs = System.currentTimeMillis()
        for (m in machines.values) {
            val loc = m.blockLocation() ?: continue
            if (!loc.world.isChunkLoaded(m.x shr 4, m.z shr 4)) {
                m.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
                m.holoUuid = null
                continue
            }
            updateHologram(m, nowMs)
        }
    }

    private fun updateHologram(m: PlacedMachine, nowMs: Long) {
        val loc = m.blockLocation() ?: return
        if (!loc.world.isChunkLoaded(m.x shr 4, m.z shr 4)) return

        val text = buildMachineHoloText(m, nowMs)
        val existing = m.holoUuid?.let { Bukkit.getEntity(it) as? TextDisplay }
        if (existing != null && existing.isValid) {
            existing.text(text)
            return
        }

        val holoLoc = loc.clone().add(0.5, 1.45, 0.5)
        val disp = loc.world.spawn(holoLoc, TextDisplay::class.java) { td ->
            SafeStorage.tagManagedDisplay(td)
            td.billboard = Display.Billboard.CENTER
            td.isShadowed = true
            td.backgroundColor = Color.fromARGB(180, 12, 15, 22)
            td.text(text)
        }
        m.holoUuid = disp.uniqueId
    }

    private fun buildMachineHoloText(m: PlacedMachine, nowMs: Long): Component {
        val header = Component.text(m.type.displayName, m.type.accent, TextDecoration.BOLD)
        if (!m.hasInput()) {
            val idleHint = when (m.type) {
                MachineType.PACKAGING -> "Right-Click: Baggie (1x) | Shift: Jar (5x)"
                MachineType.CHEMISTRY -> "Idle • Load Pseudo -> Acid -> Phosphorus"
                MachineType.LAB_OVEN -> "Idle • Load Liquid Mix or Coca Base"
                MachineType.CAULDRON -> "Idle • Load 4x Coca Leaf -> 1x Gasoline"
                MachineType.BRICK_PRESS -> "Idle • Load 20x Product -> 1x Brick"
                else -> "Idle • Right-Click w/ Buds"
            }
            return header.append(Component.newline()).append(Component.text(idleHint, NamedTextColor.GRAY))
        }
        if (m.recipeStep > 0) {
            val needText = when {
                m.type == MachineType.MIXING -> "Add Gas-Mart Mixer!"
                m.type == MachineType.CHEMISTRY && m.recipeStep == 1 -> "Step 2/3: Add Acid!"
                m.type == MachineType.CHEMISTRY && m.recipeStep == 2 -> "Step 3/3: Add Phosphorus!"
                m.type == MachineType.CAULDRON -> "Step 2/2: Add Gasoline!"
                else -> "Add Next Ingredient!"
            }
            return header.append(Component.newline()).append(Component.text(needText, TextColor.color(0xFCC860), TextDecoration.BOLD))
        }
        if (m.isReady(nowMs)) {
            return header.append(Component.newline()).append(Component.text("✔ READY! Right-Click to Collect", TextColor.color(0x5BFF82), TextDecoration.BOLD))
        }
        val pct = (m.progress(nowMs) * 100.0).roundToInt().coerceIn(0, 99)
        val filled = (pct / 10).coerceIn(0, 10)
        val batchName = m.inputStrain?.displayName ?: Schedule1Catalog.get(m.inputCatalogId)?.displayName ?: "Batch"
        return header.append(Component.newline())
            .append(Component.text("$batchName ", NamedTextColor.WHITE))
            .append(Component.text("$pct%", TextColor.color(0xFCC860), TextDecoration.BOLD))
            .append(Component.newline())
            .append(Component.text("█".repeat(filled), m.type.accent))
            .append(Component.text("░".repeat(10 - filled), TextColor.color(0x475569)))
    }

    private fun consumePackagingContainers(player: Player, reqKind: CustomItemKind, needed: Int): Boolean {
        val contents = player.inventory.contents
        var available = 0
        for (item in contents) {
            if (FarmingItems.getKind(item) == reqKind) available += item!!.amount
        }
        if (available < needed) return false
        var rem = needed
        for (slot in contents.indices) {
            val item = contents[slot] ?: continue
            if (FarmingItems.getKind(item) != reqKind) continue
            if (item.amount <= rem) {
                rem -= item.amount
                player.inventory.setItem(slot, null)
            } else {
                item.amount -= rem
                rem = 0
            }
            if (rem <= 0) break
        }
        return true
    }

    private fun consumeAmount(player: Player, stack: ItemStack, amount: Int) {
        if (player.gameMode == GameMode.CREATIVE) return
        if (stack.amount <= amount) {
            player.inventory.setItemInMainHand(null)
        } else {
            stack.amount -= amount
        }
    }

    private fun playSound(player: Player, id: String, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key(id), Sound.Source.MASTER, 0.7f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }

    private fun loadMachines() {
        machines.clear()
        val yaml = SafeStorage.loadYaml(saveFile)
        val sec = yaml.getConfigurationSection("machines") ?: return
        for (k in sec.getKeys(false)) {
            val s = sec.getConfigurationSection(k) ?: continue
            val mType = MachineType.parse(s.getString("type")) ?: continue
            val w = s.getString("world") ?: continue
            val x = s.getInt("x")
            val y = s.getInt("y")
            val z = s.getInt("z")
            val fullKey = keyOf(w, x, y, z)
            machines[fullKey] = PlacedMachine(
                key = fullKey,
                type = mType,
                worldName = w,
                x = x, y = y, z = z,
                inputStrain = StrainType.parse(s.getString("strain")),
                inputCatalogId = s.getString("cat-id"),
                inputRarity = ProductRarity.parse(s.getString("rarity")),
                inputAmount = s.getInt("amount", 0),
                inputMixed = s.getBoolean("mixed", false),
                outputAsJar = s.getBoolean("output-jar", false),
                mixerId = s.getString("mixer-id"),
                mixerName = s.getString("mixer-name"),
                mixerEffect = s.getString("mixer-effect"),
                recipeStep = s.getInt("recipe-step", if (s.getBoolean("waiting-mixer", false)) 1 else 0),
                startedAtMs = s.getLong("started-ms", 0L),
                durationMs = s.getLong("duration-ms", 0L)
            )
        }
    }

    fun saveMachines() {
        val yaml = YamlConfiguration()
        for ((k, m) in machines) {
            val safe = k.replace(":", "__")
            val p = "machines.$safe"
            yaml.set("$p.type", m.type.id)
            yaml.set("$p.world", m.worldName)
            yaml.set("$p.x", m.x)
            yaml.set("$p.y", m.y)
            yaml.set("$p.z", m.z)
            yaml.set("$p.strain", m.inputStrain?.id)
            yaml.set("$p.cat-id", m.inputCatalogId)
            yaml.set("$p.rarity", m.inputRarity.id)
            yaml.set("$p.amount", m.inputAmount)
            yaml.set("$p.mixed", m.inputMixed)
            yaml.set("$p.output-jar", m.outputAsJar)
            yaml.set("$p.mixer-id", m.mixerId)
            yaml.set("$p.mixer-name", m.mixerName)
            yaml.set("$p.mixer-effect", m.mixerEffect)
            yaml.set("$p.recipe-step", m.recipeStep)
            yaml.set("$p.started-ms", m.startedAtMs)
            yaml.set("$p.duration-ms", m.durationMs)
        }
        SafeStorage.saveYamlAsync(saveFile, yaml)
    }
}
