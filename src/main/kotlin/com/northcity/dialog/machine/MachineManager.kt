package com.northcity.dialog.machine

import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.farming.CustomItemKind
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.farming.ProductRarity
import com.northcity.dialog.farming.StrainType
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
    DRYING("drying", "Drying Rack", TextColor.color(0xFCC860), Material.CAMPFIRE, CustomItemKind.MACHINE_DRYING);

    fun durationSeconds(): Int = when (this) {
        PACKAGING -> DialogConfig.machines.packagingSeconds
        MIXING -> DialogConfig.machines.mixingSeconds
        DRYING -> DialogConfig.machines.dryingSeconds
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
    var inputRarity: ProductRarity = ProductRarity.STANDARD,
    var inputAmount: Int = 0,
    var inputMixed: Boolean = false,
    var outputAsJar: Boolean = false,
    var waitingForMixer: Boolean = false,
    var startedAtMs: Long = 0L,
    var durationMs: Long = 0L,
    var holoUuid: UUID? = null
) {
    fun blockLocation(): Location? {
        val w = Bukkit.getWorld(worldName) ?: return null
        return Location(w, x.toDouble(), y.toDouble(), z.toDouble())
    }

    fun isProcessing(): Boolean = inputStrain != null && !waitingForMixer && startedAtMs > 0L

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

    private fun keyOf(worldName: String, x: Int, y: Int, z: Int): String = "$worldName:$x:$y:$z"

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onPlaceMachine(event: BlockPlaceEvent) {
        if (!DialogConfig.machines.enabled) return
        val kind = FarmingItems.getKind(event.itemInHand)
        val mType = MachineType.fromItemKind(kind) ?: return
        val player = event.player

        if (DialogConfig.machines.onlyInProperties &&
            !player.world.name.equals(DialogConfig.properties.worldName, ignoreCase = true) &&
            !(player.hasPermission("northcity.dialog.admin") && player.isSneaking)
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
        b.world.dropItemNaturally(b.location.add(0.5, 0.5, 0.5), FarmingItems.createMachineItem(machine.type.itemKind))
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
            val strain = m.inputStrain!!
            val reward = when (m.type) {
                MachineType.PACKAGING -> if (m.outputAsJar) {
                    FarmingItems.createJar(strain, m.inputRarity, 1, mixed = m.inputMixed)
                } else {
                    FarmingItems.createBaggie(strain, m.inputRarity, m.inputAmount, mixed = m.inputMixed)
                }
                MachineType.MIXING -> FarmingItems.createBud(strain, m.inputRarity, m.inputAmount, mixed = true)
                MachineType.DRYING -> FarmingItems.createBud(strain, m.inputRarity.upgrade(1), m.inputAmount, mixed = m.inputMixed)
            }
            val leftovers = player.inventory.addItem(reward)
            for (extra in leftovers.values) {
                player.world.dropItemNaturally(player.location, extra)
            }

            m.inputStrain = null
            m.inputAmount = 0
            m.inputMixed = false
            m.outputAsJar = false
            m.waitingForMixer = false
            m.startedAtMs = 0L
            m.durationMs = 0L
            updateHologram(m, nowMs)
            saveMachines()

            playSound(player, "minecraft:entity.experience_orb.pickup", 1.45f)
            b.world.spawnParticle(Particle.HAPPY_VILLAGER, b.location.add(0.5, 1.1, 0.5), 10, 0.25, 0.15, 0.25)
            player.sendMessage(
                Component.text("[${m.type.displayName}] ", m.type.accent, TextDecoration.BOLD)
                    .append(Component.text("Collected finished product!", NamedTextColor.GREEN).decoration(TextDecoration.BOLD, false))
            )
            return
        }

        if (m.isProcessing()) {
            val remSec = (((m.startedAtMs + m.durationMs) - nowMs) / 1000L).coerceAtLeast(1L)
            player.sendMessage(
                Component.text("[${m.type.displayName}] ", m.type.accent)
                    .append(Component.text("Processing ${m.inputStrain!!.displayName}... ${remSec}s left.", NamedTextColor.GRAY))
            )
            return
        }

        val hand = player.inventory.itemInMainHand
        val handKind = FarmingItems.getKind(hand)

        if (m.type == MachineType.MIXING && m.waitingForMixer) {
            if (com.northcity.dialog.catalog.Schedule1Catalog.isMixer(hand) || hand.type in VALID_MIXERS) {
                consumeAmount(player, hand, 1)
                m.waitingForMixer = false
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
            m.waitingForMixer = true
            m.startedAtMs = 0L
            m.durationMs = 0L
            playSound(player, "minecraft:item.bottle.fill", 1.1f)
            player.sendMessage(Component.text("[Mixing Station] Loaded ${loadCount}x ${strain.displayName}. Now right-click with a Mixer (Sugar / Energy Drink / Glowstone)!", m.type.accent))
        } else {
            m.waitingForMixer = false
            m.startedAtMs = nowMs
            m.durationMs = m.type.durationSeconds() * 1000L
            playSound(player, "minecraft:block.barrel.open", 1.25f)
        }
        updateHologram(m, nowMs)
        saveMachines()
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
            td.isPersistent = false
            td.billboard = Display.Billboard.CENTER
            td.isShadowed = true
            td.backgroundColor = Color.fromARGB(180, 12, 15, 22)
            td.text(text)
        }
        m.holoUuid = disp.uniqueId
    }

    private fun buildMachineHoloText(m: PlacedMachine, nowMs: Long): Component {
        val header = Component.text(m.type.displayName, m.type.accent, TextDecoration.BOLD)
        if (m.inputStrain == null) {
            val idleHint = if (m.type == MachineType.PACKAGING) {
                "Right-Click: Baggie (1x) | Shift+Click: Jar (5x)"
            } else {
                "Idle • Right-Click w/ Buds"
            }
            return header.append(Component.newline())
                .append(Component.text(idleHint, NamedTextColor.GRAY))
        }
        if (m.waitingForMixer) {
            return header.append(Component.newline())
                .append(Component.text("Add Mixer Ingredient!", TextColor.color(0xFCC860), TextDecoration.BOLD))
        }
        if (m.isReady(nowMs)) {
            return header.append(Component.newline())
                .append(Component.text("✔ READY! Right-Click to Collect", TextColor.color(0x5BFF82), TextDecoration.BOLD))
        }
        val pct = (m.progress(nowMs) * 100.0).roundToInt().coerceIn(0, 99)
        val filled = (pct / 10).coerceIn(0, 10)
        return header.append(Component.newline())
            .append(Component.text("${m.inputStrain!!.displayName} ", m.inputStrain!!.color))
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
        if (!saveFile.exists()) return
        val yaml = YamlConfiguration.loadConfiguration(saveFile)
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
                inputRarity = ProductRarity.parse(s.getString("rarity")),
                inputAmount = s.getInt("amount", 0),
                inputMixed = s.getBoolean("mixed", false),
                outputAsJar = s.getBoolean("output-jar", false),
                waitingForMixer = s.getBoolean("waiting-mixer", false),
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
            yaml.set("$p.rarity", m.inputRarity.id)
            yaml.set("$p.amount", m.inputAmount)
            yaml.set("$p.mixed", m.inputMixed)
            yaml.set("$p.output-jar", m.outputAsJar)
            yaml.set("$p.waiting-mixer", m.waitingForMixer)
            yaml.set("$p.started-ms", m.startedAtMs)
            yaml.set("$p.duration-ms", m.durationMs)
        }
        runCatching { yaml.save(saveFile) }
    }
}
