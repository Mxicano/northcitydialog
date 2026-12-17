package com.northcity.dialog.property

import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.police.PoliceWantedManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.MoneyEffectManager
import com.northcity.dialog.steal.StealManager
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.title.Title
import org.bukkit.Bukkit
import org.bukkit.GameRule
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.WorldCreator
import org.bukkit.WorldType
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.Directional
import org.bukkit.block.data.type.Bed
import org.bukkit.block.data.type.Door
import org.bukkit.block.structure.Mirror
import org.bukkit.block.structure.StructureRotation
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import org.bukkit.util.BlockVector
import java.io.File
import java.time.Duration
import java.util.Random
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

private data class SelectionCorners(
    var pos1: Location? = null,
    var pos2: Location? = null
)

private data class ActiveInteriorVisit(
    val instanceKey: String,
    val propertyId: String,
    val ownerUuid: UUID,
    val returnLocation: Location
)

class PropertyMenuHolder(
    val propertyId: String,
    val mode: String, // "BUY" or "ACCESS"
    val slotOwners: MutableMap<Int, UUID> = mutableMapOf()
) : InventoryHolder {
    lateinit var inv: Inventory
    override fun getInventory(): Inventory = inv
}

object PropertyManager : Listener {
    private const val GRID_COLUMNS = 100
    private val ACCENT = TextColor.color(0xFCC860)

    private val templates = ConcurrentHashMap<String, InteriorTemplate>()
    private val definitions = ConcurrentHashMap<String, PropertyDefinition>()
    private val instances = ConcurrentHashMap<String, PropertyInstance>() // "propId:ownerUuid" -> PropertyInstance
    private val activeVisits = ConcurrentHashMap<UUID, ActiveInteriorVisit>()
    private val selections = ConcurrentHashMap<UUID, SelectionCorners>()
    private val transitionLock = ConcurrentHashMap.newKeySet<UUID>()

    private var nextGridIndex: Int = 0
    private lateinit var plugin: Plugin
    private lateinit var propsFile: File
    private lateinit var templatesFile: File
    private lateinit var instancesFile: File
    private lateinit var structuresDir: File

    @Volatile
    private var interiorWorld: World? = null

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.propsFile = File(plugin.dataFolder, "properties.yml")
        this.templatesFile = File(plugin.dataFolder, "property_templates.yml")
        this.instancesFile = File(plugin.dataFolder, "property_instances.yml")
        this.structuresDir = File(plugin.dataFolder, "structures")
        this.structuresDir.mkdirs()

        ensureBuiltInTemplates()
        loadTemplates()
        loadDefinitions()
        loadInstances()

        if (DialogConfig.properties.enabled) {
            ensureInteriorWorld()
        }

        Bukkit.getPluginManager().registerEvents(this, plugin)
    }

    fun reload(plugin: Plugin) {
        saveAll()
        ensureBuiltInTemplates()
        loadTemplates()
        loadDefinitions()
        loadInstances()
        if (DialogConfig.properties.enabled) {
            ensureInteriorWorld()
        }
    }

    fun shutdown() {
        saveAll()
        activeVisits.clear()
        transitionLock.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun getInteriorWorld(): World? = interiorWorld ?: ensureInteriorWorld()

    fun ensureInteriorWorld(): World? {
        val worldName = DialogConfig.properties.worldName
        val existing = Bukkit.getWorld(worldName)
        if (existing != null) {
            interiorWorld = existing
            return existing
        }

        val created = runCatching {
            WorldCreator(worldName)
                .environment(World.Environment.NORMAL)
                .type(WorldType.FLAT)
                .generator(VoidChunkGenerator())
                .generateStructures(false)
                .createWorld()
        }.onFailure { err ->
            plugin.logger.warning("[NorthCityProperties] Failed to create interior world '$worldName': ${err.message}")
        }.getOrNull()

        if (created != null) {
            created.setGameRule(GameRule.DO_MOB_SPAWNING, false)
            created.setGameRule(GameRule.DO_WEATHER_CYCLE, false)
            created.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false)
            created.setGameRule(GameRule.DO_FIRE_TICK, false)
            created.setGameRule(GameRule.MOB_GRIEFING, false)
            created.time = 6000L
            created.setStorm(false)
            interiorWorld = created
            plugin.logger.info("[NorthCityProperties] Void interior world '$worldName' ready (grid spacing: ${DialogConfig.properties.gridSpacing}).")
        }
        return created
    }

    fun propertyCount(): Int = definitions.size
    fun instanceCount(): Int = instances.size

    fun resetPlayer(player: Player) {
        val uuid = player.uniqueId
        if (activeVisits.containsKey(uuid)) {
            exitInterior(player, silent = true)
        }
        val removed = instances.entries.removeIf { it.value.ownerUuid == uuid }
        for (inst in instances.values) {
            inst.guests.remove(uuid)
        }
        if (removed) saveInstances()
    }
    fun templateIds(): List<String> = templates.keys.sorted()
    fun propertyIds(): List<String> = definitions.keys.sorted()
    fun getProperty(id: String): PropertyDefinition? = definitions[id.lowercase()]

    fun hasAnyProperty(ownerUuid: UUID): Boolean =
        instances.values.any { it.ownerUuid == ownerUuid }

    fun spawnLandlordNpc(location: Location, customName: String = "Apartment Landlord", skin: String = "nc_banker_arthur.png"): com.northcity.dialog.compat.ManagedFancyNpc {
        val fKey = "nc_landlord_${location.blockX}_${location.blockZ}".replace("-", "n")
        return com.northcity.dialog.compat.FancyNpcsHook.spawnManagedNpc(
            key = fKey,
            role = com.northcity.dialog.compat.ManagedNpcRole.LANDLORD,
            refId = "landlord",
            displayName = customName,
            miniMessageName = "<#FCC860><bold>$customName",
            jobId = "citizen",
            location = location,
            skin = skin,
            stealable = false,
            turnToPlayer = true
        )
    }

    fun openLandlordDialog(player: Player, landlordName: String, originLoc: Location) {
        if (com.northcity.dialog.session.DialogManager.get(player.uniqueId) != null) return
        com.northcity.dialog.npc.NpcVoiceManager.speak(player, com.northcity.dialog.npc.NpcVoiceType.SHOPKEEPER, landlordName, originLoc)

        val unowned = definitions.values.filter { getInstance(it.id, player.uniqueId) == null }.sortedBy { it.price }
        val theme = DialogConfig.themeForSpeaker(landlordName)

        if (unowned.isEmpty()) {
            val allOwned = definitions.isNotEmpty()
            val msg = if (allOwned) {
                "Welcome back, ${player.name}! You already own every property I manage. Make yourself at home."
            } else {
                "No apartments are registered yet! Ask an admin to create a Motel Room door in /ncadmin -> Step 9."
            }
            val session = com.northcity.dialog.session.DialogSession(
                player = player,
                theme = theme,
                rawSpeakerName = landlordName,
                rawText = msg,
                rawOptions = listOf("Leave (Thanks)"),
                origin = player.location.clone(),
                onSelectOption = {},
                onAdvance = {},
                onCancel = {}
            )
            com.northcity.dialog.session.DialogManager.start(session)
            return
        }

        val offerList = unowned.take(2)
        val options = offerList.map { "Buy ${it.displayName} ($${it.price.toInt()})" } + listOf("Leave (Maybe Later)")
        val intro = if (!com.northcity.dialog.phone.PlayerTimeManager.hasBoughtApartment(player.uniqueId)) {
            "Welcome to North City, ${player.name}! You need a place of your own before your day can begin. Interested in buying your first apartment?"
        } else {
            "Looking to expand your real estate, ${player.name}? Here's what I currently have available:"
        }
        val session = com.northcity.dialog.session.DialogSession(
            player = player,
            theme = theme,
            rawSpeakerName = landlordName,
            rawText = intro,
            rawOptions = options,
            origin = player.location.clone(),
            onSelectOption = { idx ->
                val chosen = offerList.getOrNull(idx) ?: return@DialogSession
                purchaseOrGrantProperty(player, chosen, freeGrant = false)
            },
            onAdvance = {},
            onCancel = {}
        )
        com.northcity.dialog.session.DialogManager.start(session)
    }

    fun isInsideInterior(player: Player): Boolean =
        activeVisits.containsKey(player.uniqueId) || player.world.name.equals(DialogConfig.properties.worldName, ignoreCase = true)

    // ==========================================================
    // 1. In-Game Template Capture (Native Paper StructureManager)
    // ==========================================================
    fun setPos1(player: Player) {
        selections.computeIfAbsent(player.uniqueId) { SelectionCorners() }.pos1 = player.location.block.location
        val l = player.location.block.location
        player.sendMessage(Component.text("[Property] Pos1 set at (${l.blockX}, ${l.blockY}, ${l.blockZ}).", NamedTextColor.GREEN))
    }

    fun setPos2(player: Player) {
        selections.computeIfAbsent(player.uniqueId) { SelectionCorners() }.pos2 = player.location.block.location
        val l = player.location.block.location
        player.sendMessage(Component.text("[Property] Pos2 set at (${l.blockX}, ${l.blockY}, ${l.blockZ}).", NamedTextColor.GREEN))
    }

    fun saveCustomTemplate(player: Player, rawId: String): Boolean {
        val sel = selections[player.uniqueId]
        val p1 = sel?.pos1
        val p2 = sel?.pos2
        if (p1 == null || p2 == null || p1.world != p2.world) {
            player.sendMessage(Component.text("Set both Pos1 and Pos2 in the same world first (/ncdialog prop pos1 & pos2).", NamedTextColor.RED))
            return false
        }

        val minX = min(p1.blockX, p2.blockX)
        val minY = min(p1.blockY, p2.blockY)
        val minZ = min(p1.blockZ, p2.blockZ)
        val maxX = max(p1.blockX, p2.blockX)
        val maxY = max(p1.blockY, p2.blockY)
        val maxZ = max(p1.blockZ, p2.blockZ)

        val sizeX = maxX - minX + 1
        val sizeY = maxY - minY + 1
        val sizeZ = maxZ - minZ + 1

        if (sizeX > 48 || sizeY > 48 || sizeZ > 48) {
            player.sendMessage(Component.text("Interior template exceeds Minecraft's 48x48x48 structure limit (${sizeX}x${sizeY}x${sizeZ}).", NamedTextColor.RED))
            return false
        }

        val id = rawId.lowercase().replace(Regex("[^a-z0-9_]"), "_")
        val world = p1.world
        val origin = Location(world, minX.toDouble(), minY.toDouble(), minZ.toDouble())

        // Detect first Door inside selection as the interior exit door, or fallback to player's standing block
        var detectedDoor: BlockOffset? = null
        outer@ for (y in minY..maxY) {
            for (x in minX..maxX) {
                for (z in minZ..maxZ) {
                    val b = world.getBlockAt(x, y, z)
                    if (b.blockData is Door) {
                        val doorData = b.blockData as Door
                        val lowerY = if (doorData.half == Bisected.Half.TOP) y - 1 else y
                        detectedDoor = BlockOffset(x - minX, (lowerY - minY).coerceAtLeast(0), z - minZ)
                        break@outer
                    }
                }
            }
        }

        val ploc = player.location
        val relSpawnX = (ploc.x - minX).coerceIn(1.5, (sizeX - 1.5).coerceAtLeast(1.5))
        val relSpawnY = (ploc.y - minY).coerceIn(1.0, (sizeY - 2.0).coerceAtLeast(1.0))
        val relSpawnZ = (ploc.z - minZ).coerceIn(1.5, (sizeZ - 1.5).coerceAtLeast(1.5))
        val exitDoor = detectedDoor ?: BlockOffset(relSpawnX.toInt(), relSpawnY.toInt(), relSpawnZ.toInt())

        val structure = Bukkit.getStructureManager().createStructure()
        structure.fill(origin, BlockVector(sizeX, sizeY, sizeZ), false)
        val outFile = File(structuresDir, "$id.nbt")
        runCatching {
            Bukkit.getStructureManager().saveStructure(outFile, structure)
        }.onFailure { err ->
            player.sendMessage(Component.text("Failed to save structure file: ${err.message}", NamedTextColor.RED))
            return false
        }

        val tmpl = InteriorTemplate(
            id = id,
            sizeX = sizeX,
            sizeY = sizeY,
            sizeZ = sizeZ,
            spawnOffset = SpawnOffset(relSpawnX, relSpawnY, relSpawnZ, ploc.yaw),
            exitDoorOffset = exitDoor,
            buildMin = BlockOffset(1, 1, 1),
            buildMax = BlockOffset((sizeX - 2).coerceAtLeast(1), (sizeY - 2).coerceAtLeast(1), (sizeZ - 2).coerceAtLeast(1)),
            hasCustomStructureFile = true
        )
        templates[id] = tmpl
        saveTemplates()

        player.sendMessage(
            Component.text("[Property] ", ACCENT, TextDecoration.BOLD)
                .append(Component.text("Saved custom interior template '$id' (${sizeX}x${sizeY}x${sizeZ}) with exit door at (${exitDoor.x},${exitDoor.y},${exitDoor.z}).", NamedTextColor.GREEN).decoration(TextDecoration.BOLD, false))
        )
        return true
    }

    // ==========================================================
    // 2. Creating Exterior Property Doors in North City
    // ==========================================================
    fun createPropertyAtDoor(
        player: Player,
        rawId: String,
        price: Double,
        templateId: String,
        displayName: String
    ): PropertyDefinition? {
        val tmplKey = templateId.lowercase()
        if (!templates.containsKey(tmplKey)) {
            player.sendMessage(Component.text("Unknown template '$tmplKey'. Available: ${templateIds().joinToString(", ")}", NamedTextColor.RED))
            return null
        }

        val targetBlock = player.getTargetBlockExact(5)
        val doorBlock: Block = if (targetBlock != null && targetBlock.blockData is Door) {
            val d = targetBlock.blockData as Door
            if (d.half == Bisected.Half.TOP) targetBlock.getRelative(BlockFace.DOWN) else targetBlock
        } else {
            // Allow clicking a solid marker block/doorframe or standing right next to a door
            targetBlock ?: player.location.block
        }

        val id = rawId.lowercase().replace(Regex("[^a-z0-9_]"), "_")
        val exitLoc = player.location.clone()
        val def = PropertyDefinition(
            id = id,
            displayName = displayName.ifBlank { id },
            price = price.coerceAtLeast(0.0),
            templateId = tmplKey,
            worldName = doorBlock.world.name,
            doorX = doorBlock.x,
            doorY = doorBlock.y,
            doorZ = doorBlock.z,
            exitX = exitLoc.x,
            exitY = exitLoc.y,
            exitZ = exitLoc.z,
            exitYaw = exitLoc.yaw
        )
        definitions[id] = def
        saveDefinitions()
        return def
    }

    fun deleteProperty(id: String): Boolean {
        val removed = definitions.remove(id.lowercase()) ?: return false
        saveDefinitions()
        return removed != null
    }

    // ==========================================================
    // 3. Purchasing, Instancing & Grid Allocation
    // ==========================================================
    fun getInstance(propertyId: String, ownerUuid: UUID): PropertyInstance? =
        instances["${propertyId.lowercase()}:$ownerUuid"]

    fun getAccessibleInstances(propertyId: String, playerUuid: UUID): List<PropertyInstance> =
        instances.values
            .filter { it.propertyId.equals(propertyId, ignoreCase = true) && it.canAccess(playerUuid) }
            .sortedByDescending { it.ownerUuid == playerUuid }

    fun purchaseOrGrantProperty(player: Player, def: PropertyDefinition, freeGrant: Boolean = false): PropertyInstance? {
        val existing = getInstance(def.id, player.uniqueId)
        if (existing != null) return existing

        val world = ensureInteriorWorld()
        if (world == null) {
            player.sendMessage(Component.text("[Property] Interior world is not available!", NamedTextColor.RED))
            return null
        }

        if (!freeGrant && def.price > 0.0) {
            if (MoneyHook.isVaultConnected()) {
                if (!MoneyHook.hasEnough(player, def.price)) {
                    player.sendMessage(
                        Component.text("[Property] ", TextColor.color(0xFF5E5E), TextDecoration.BOLD)
                            .append(Component.text("Not enough cash! You need $${def.price.toInt()} to buy ${def.displayName}.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                    )
                    playSound(player, "minecraft:entity.villager.no", 0.9f)
                    return null
                }
                val deducted = MoneyEffectManager.withdrawCashWithEffect(player, def.price)
                if (!deducted) {
                    player.sendMessage(Component.text("[Property] Payment failed. Please try again.", NamedTextColor.RED))
                    return null
                }
                DialogManager.refreshPlayerNow(player)
            } else if (!DialogConfig.properties.allowFreeIfNoVault) {
                player.sendMessage(Component.text("[Property] Economy (Vault) is not connected on this server.", NamedTextColor.RED))
                return null
            }
        }

        val gridIdx = nextGridIndex++
        val spacing = DialogConfig.properties.gridSpacing
        val col = gridIdx % GRID_COLUMNS
        val row = gridIdx / GRID_COLUMNS
        val originX = col * spacing
        val originY = DialogConfig.properties.baseY
        val originZ = row * spacing

        val tmpl = templates[def.templateId] ?: templates["motel_room"]!!
        pasteTemplateAt(world, originX, originY, originZ, tmpl)

        val inst = PropertyInstance(
            propertyId = def.id,
            ownerUuid = player.uniqueId,
            ownerName = player.name,
            gridIndex = gridIdx,
            originX = originX,
            originY = originY,
            originZ = originZ
        )
        instances[inst.instanceKey()] = inst
        saveInstances()

        player.sendMessage(
            Component.text("[Property] ", TextColor.color(0x5BFF82), TextDecoration.BOLD)
                .append(Component.text("Purchased '${def.displayName}'! Your private interior is ready.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
        )
        playSound(player, "minecraft:entity.player.levelup", 1.3f)
        com.northcity.dialog.phone.PlayerTimeManager.unlockApartmentTime(player, announce = true)
        return inst
    }

    fun inviteGuest(owner: Player, propertyId: String, guest: Player): Boolean {
        val inst = getInstance(propertyId, owner.uniqueId) ?: return false
        if (guest.uniqueId == owner.uniqueId) return false
        if (inst.guests.size >= DialogConfig.properties.maxGuestsPerProperty && guest.uniqueId !in inst.guests) {
            owner.sendMessage(Component.text("Maximum guests (${DialogConfig.properties.maxGuestsPerProperty}) reached for this property.", NamedTextColor.RED))
            return false
        }
        inst.guests.add(guest.uniqueId)
        saveInstances()
        return true
    }

    fun kickGuest(owner: Player, propertyId: String, guestUuid: UUID): Boolean {
        val inst = getInstance(propertyId, owner.uniqueId) ?: return false
        val removed = inst.guests.remove(guestUuid)
        if (removed) {
            saveInstances()
            // Eject kicked guest if currently inside
            val visit = activeVisits[guestUuid]
            if (visit != null && visit.instanceKey == inst.instanceKey()) {
                Bukkit.getPlayer(guestUuid)?.let { p ->
                    exitInterior(p, silent = true)
                    p.sendMessage(Component.text("[Property] You were removed from ${owner.name}'s property.", NamedTextColor.YELLOW))
                }
            }
        }
        return removed
    }

    // ==========================================================
    // 4. Smooth Enter & Exit Transitions + Police Sightline Check + Catch-Up Hook
    // ==========================================================
    fun enterInstance(player: Player, def: PropertyDefinition, inst: PropertyInstance) {
        val uuid = player.uniqueId
        if (uuid in transitionLock) return

        // Police Chase Integration: cannot slip into a property while a cop actively sees you!
        if (DialogConfig.properties.blockEntryWhileSpotted && PoliceWantedManager.isSpottedByCop(uuid)) {
            player.sendMessage(
                Component.text("[Police] ", TextColor.color(0xFF5E5E), TextDecoration.BOLD)
                    .append(Component.text("Cannot enter property while police have eyes on you! Break line of sight first.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 0.85f)
            return
        }

        val world = ensureInteriorWorld() ?: return
        val tmpl = templates[def.templateId] ?: templates["motel_room"] ?: return

        val returnLoc = def.exteriorExitLocation() ?: player.location.clone()
        val dest = Location(
            world,
            inst.originX + tmpl.spawnOffset.x,
            inst.originY + tmpl.spawnOffset.y,
            inst.originZ + tmpl.spawnOffset.z,
            tmpl.spawnOffset.yaw,
            0f
        )

        // Timestamp Catch-Up for any saved machines/plants while owner was away (Zero force-loaded chunks!)
        val nowMs = System.currentTimeMillis()
        val elapsedSec = ((nowMs - inst.lastVisitedMs) / 1000L).coerceAtLeast(0L)
        if (elapsedSec > 0L && inst.machines.isNotEmpty()) {
            catchUpMachines(inst, elapsedSec, nowMs)
        }
        inst.lastVisitedMs = nowMs
        saveInstances()

        transitionLock.add(uuid)
        playSound(player, "minecraft:block.wooden_door.open", 1.0f)
        player.showTitle(
            Title.title(
                Component.empty(),
                Component.text(def.displayName, ACCENT, TextDecoration.BOLD),
                Title.Times.times(Duration.ofMillis(120), Duration.ofMillis(380), Duration.ofMillis(260))
            )
        )

        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            transitionLock.remove(uuid)
            if (!player.isOnline) return@Runnable
            player.teleport(dest)
            activeVisits[uuid] = ActiveInteriorVisit(
                instanceKey = inst.instanceKey(),
                propertyId = def.id,
                ownerUuid = inst.ownerUuid,
                returnLocation = returnLoc
            )
            playSound(player, "minecraft:block.wooden_door.close", 0.95f)
        }, 5L)
    }

    fun exitInterior(player: Player, silent: Boolean = false): Boolean {
        val uuid = player.uniqueId
        if (uuid in transitionLock) return false

        val visit = activeVisits.remove(uuid)
        val fallbackWorld = Bukkit.getWorlds().firstOrNull { !it.name.equals(DialogConfig.properties.worldName, ignoreCase = true) }
        val target = visit?.returnLocation ?: fallbackWorld?.spawnLocation ?: return false

        if (visit != null) {
            instances[visit.instanceKey]?.let {
                it.lastVisitedMs = System.currentTimeMillis()
                saveInstances()
            }
        }

        if (silent) {
            player.teleport(target)
            return true
        }

        transitionLock.add(uuid)
        playSound(player, "minecraft:block.wooden_door.open", 1.0f)
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            transitionLock.remove(uuid)
            if (!player.isOnline) return@Runnable
            player.teleport(target)
            playSound(player, "minecraft:block.wooden_door.close", 0.95f)
        }, 4L)
        return true
    }

    private fun catchUpMachines(inst: PropertyInstance, elapsedSec: Long, nowMs: Long) {
        // Ready hook for Schedule 1 machines & grow pots: advances progress cleanly from elapsed offline seconds
        for ((key, machine) in inst.machines.toMap()) {
            val ratePerSec = 0.01 * machine.level
            val newProg = (machine.progress + elapsedSec * ratePerSec).coerceAtMost(1.0)
            inst.machines[key] = machine.copy(lastUpdatedMs = nowMs, progress = newProg)
        }
    }

    // ==========================================================
    // 5. Urban Metro Noir Purchase & Access Menus (3-Row generic_54)
    // ==========================================================
    private fun openBuyMenu(player: Player, def: PropertyDefinition) {
        val holder = PropertyMenuHolder(def.id, "BUY")
        val inv = Bukkit.createInventory(
            holder,
            27,
            Component.text("Buy Property: ${def.displayName}", ACCENT)
        )
        holder.inv = inv

        val cashStr = if (MoneyHook.isVaultConnected()) {
            MoneyHook.getFormattedBalance(player, DialogConfig.moneyHud.cashPlaceholder, true, "$", false)
        } else if (DialogConfig.properties.allowFreeIfNoVault) {
            "Dev Free Mode"
        } else {
            "$0"
        }

        val infoItem = ItemStack(Material.DARK_OAK_DOOR).apply {
            editMeta { m ->
                m.displayName(Component.text(def.displayName, ACCENT, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
                m.lore(
                    listOf(
                        Component.text("Type: ${def.templateId}", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                        Component.text("Price: $${def.price.toInt()}", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false),
                        Component.text("Your Cash: $cashStr", TextColor.color(0xCBD5E1)).decoration(TextDecoration.ITALIC, false),
                        Component.empty(),
                        Component.text("Private interior instanced just for you.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                        Component.text("Place machines, storage & invite friends!", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)
                    )
                )
            }
        }

        val buyBtn = ItemStack(Material.LIME_CONCRETE).apply {
            editMeta { m ->
                m.displayName(Component.text("✔ Purchase Property ($${def.price.toInt()})", TextColor.color(0x5BFF82), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
                m.lore(listOf(Component.text("Click to buy & enter immediately", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)))
            }
        }

        val cancelBtn = ItemStack(Material.RED_CONCRETE).apply {
            editMeta { m ->
                m.displayName(Component.text("✖ Cancel", TextColor.color(0xFF5E5E), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            }
        }

        inv.setItem(11, buyBtn)
        inv.setItem(13, infoItem)
        inv.setItem(15, cancelBtn)
        player.openInventory(inv)
    }

    private fun openAccessMenu(player: Player, def: PropertyDefinition, accessible: List<PropertyInstance>) {
        val holder = PropertyMenuHolder(def.id, "ACCESS")
        val inv = Bukkit.createInventory(
            holder,
            27,
            Component.text("Enter: ${def.displayName}", ACCENT)
        )
        holder.inv = inv

        val ownsSelf = accessible.any { it.ownerUuid == player.uniqueId }
        var slot = 10

        if (!ownsSelf) {
            val buyOwn = ItemStack(Material.EMERALD_BLOCK).apply {
                editMeta { m ->
                    m.displayName(Component.text("Buy Your Own Instance ($${def.price.toInt()})", TextColor.color(0x5BFF82), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
                    m.lore(listOf(Component.text("Click to purchase your own private room", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)))
                }
            }
            inv.setItem(slot++, buyOwn)
        }

        for (inst in accessible) {
            if (slot > 16) break
            val isMine = inst.ownerUuid == player.uniqueId
            val icon = ItemStack(if (isMine) Material.GOLD_BLOCK else Material.IRON_DOOR).apply {
                editMeta { m ->
                    val title = if (isMine) "Enter My ${def.displayName}" else "Enter ${inst.ownerName}'s ${def.displayName}"
                    m.displayName(Component.text(title, if (isMine) ACCENT else TextColor.color(0x56B4FF), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
                    m.lore(
                        listOf(
                            Component.text(if (isMine) "Owner (Guests: ${inst.guests.size})" else "Invited Roommate", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                            Component.text("Click to enter", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                        )
                    )
                }
            }
            holder.slotOwners[slot] = inst.ownerUuid
            inv.setItem(slot++, icon)
        }

        player.openInventory(inv)
    }

    // ==========================================================
    // 6. Events: Exterior Door, Interior Exit Door, Protection & Void Catch
    // ==========================================================
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onDoorInteract(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        if (event.action != Action.RIGHT_CLICK_BLOCK) return
        if (!DialogConfig.properties.enabled) return
        val block = event.clickedBlock ?: return
        val player = event.player
        if (StealManager.isStealing(player.uniqueId) || DialogManager.get(player.uniqueId) != null) return

        // A. Inside Interior World -> check if player clicked their Interior Exit Door
        val visit = activeVisits[player.uniqueId]
        if (visit != null && block.world.name.equals(DialogConfig.properties.worldName, ignoreCase = true)) {
            val inst = instances[visit.instanceKey]
            val def = definitions[visit.propertyId]
            val tmpl = def?.let { templates[it.templateId] }
            if (inst != null && tmpl != null) {
                val dx = inst.originX + tmpl.exitDoorOffset.x
                val dy = inst.originY + tmpl.exitDoorOffset.y
                val dz = inst.originZ + tmpl.exitDoorOffset.z
                if (block.x == dx && block.z == dz && (block.y == dy || block.y == dy + 1)) {
                    event.isCancelled = true
                    exitInterior(player)
                    return
                }
            }
            return
        }

        // B. Outside in North City -> check if clicked block matches any Property Exterior Door
        val prop = definitions.values.firstOrNull { it.matchesDoor(block.location) } ?: return
        event.isCancelled = true

        val accessible = getAccessibleInstances(prop.id, player.uniqueId)
        val ownInst = accessible.firstOrNull { it.ownerUuid == player.uniqueId }

        when {
            accessible.isEmpty() -> openBuyMenu(player, prop)
            accessible.size == 1 && ownInst != null -> enterInstance(player, prop, ownInst)
            else -> openAccessMenu(player, prop, accessible)
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onMenuClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? PropertyMenuHolder ?: return
        val player = event.whoClicked as? Player ?: return
        event.isCancelled = true
        if (event.clickedInventory != event.view.topInventory) return

        val def = definitions[holder.propertyId] ?: run {
            player.closeInventory()
            return
        }

        when (holder.mode) {
            "BUY" -> when (event.slot) {
                11 -> {
                    player.closeInventory()
                    val inst = purchaseOrGrantProperty(player, def, freeGrant = false) ?: return
                    enterInstance(player, def, inst)
                }
                15 -> player.closeInventory()
            }
            "ACCESS" -> {
                val ownerUuid = holder.slotOwners[event.slot]
                if (ownerUuid != null) {
                    val inst = getInstance(def.id, ownerUuid)
                    player.closeInventory()
                    if (inst != null && inst.canAccess(player.uniqueId)) {
                        enterInstance(player, def, inst)
                    }
                } else if (event.currentItem?.type == Material.EMERALD_BLOCK) {
                    player.closeInventory()
                    val inst = purchaseOrGrantProperty(player, def, freeGrant = false) ?: return
                    enterInstance(player, def, inst)
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onMenuDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is PropertyMenuHolder) {
            event.isCancelled = true
        }
    }

    // Protect outer walls, floor, ceiling & exit door inside the interior world; allow full placement inside buildable zone!
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onInteriorBlockBreak(event: BlockBreakEvent) {
        val block = event.block
        if (!block.world.name.equals(DialogConfig.properties.worldName, ignoreCase = true)) return
        val player = event.player
        if (com.northcity.dialog.util.AdminPermissions.isAdmin(player, com.northcity.dialog.util.AdminPermissions.BYPASS) && player.isSneaking) return

        if (!canModifyInteriorBlock(player, block)) {
            event.isCancelled = true
            player.sendActionBar(Component.text("You cannot break the property's outer walls or exit door.", TextColor.color(0xFF5E5E)))
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onInteriorBlockPlace(event: BlockPlaceEvent) {
        val block = event.blockPlaced
        if (!block.world.name.equals(DialogConfig.properties.worldName, ignoreCase = true)) return
        val player = event.player
        if (com.northcity.dialog.util.AdminPermissions.isAdmin(player, com.northcity.dialog.util.AdminPermissions.BYPASS) && player.isSneaking) return

        if (!canModifyInteriorBlock(player, block)) {
            event.isCancelled = true
            player.sendActionBar(Component.text("You can only place furniture/machines inside your room.", TextColor.color(0xFF5E5E)))
        }
    }

    private fun canModifyInteriorBlock(player: Player, block: Block): Boolean {
        val visit = activeVisits[player.uniqueId] ?: return false
        val inst = instances[visit.instanceKey] ?: return false
        if (!inst.canAccess(player.uniqueId)) return false
        val def = definitions[visit.propertyId] ?: return false
        val tmpl = templates[def.templateId] ?: return false

        val rx = block.x - inst.originX
        val ry = block.y - inst.originY
        val rz = block.z - inst.originZ

        // Protect exit door and immediate doorway tile so nobody gets trapped
        val ed = tmpl.exitDoorOffset
        if (rx == ed.x && rz == ed.z && (ry == ed.y || ry == ed.y + 1)) return false

        return rx in tmpl.buildMin.x..tmpl.buildMax.x &&
            ry in tmpl.buildMin.y..tmpl.buildMax.y &&
            rz in tmpl.buildMin.z..tmpl.buildMax.z
    }

    // Safety net: if a player ever falls into the void in northcity_interiors, bring them back safely
    @EventHandler(ignoreCancelled = true)
    fun onVoidFallCatch(event: PlayerMoveEvent) {
        val to = event.to
        if (to.y > 24.0) return
        if (!to.world.name.equals(DialogConfig.properties.worldName, ignoreCase = true)) return
        exitInterior(event.player, silent = true)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val uuid = event.player.uniqueId
        transitionLock.remove(uuid)
        selections.remove(uuid)
        val visit = activeVisits.remove(uuid)
        if (visit != null) {
            instances[visit.instanceKey]?.let {
                it.lastVisitedMs = System.currentTimeMillis()
                saveInstances()
            }
            // Return player safely to outside street on quit so they never log back into an unloaded interior state
            event.player.teleport(visit.returnLocation)
        }
    }

    // ==========================================================
    // 7. Built-In Procedural Templates + Custom .nbt Structure Pasting
    // ==========================================================
    private fun ensureBuiltInTemplates() {
        templates.putIfAbsent(
            "motel_room",
            InteriorTemplate(
                id = "motel_room",
                sizeX = 11, sizeY = 5, sizeZ = 11,
                spawnOffset = SpawnOffset(5.5, 1.0, 2.5, 0f),
                exitDoorOffset = BlockOffset(5, 1, 0),
                buildMin = BlockOffset(1, 1, 1),
                buildMax = BlockOffset(9, 3, 9),
                hasCustomStructureFile = false
            )
        )
        templates.putIfAbsent(
            "warehouse",
            InteriorTemplate(
                id = "warehouse",
                sizeX = 17, sizeY = 6, sizeZ = 17,
                spawnOffset = SpawnOffset(8.5, 1.0, 2.5, 0f),
                exitDoorOffset = BlockOffset(8, 1, 0),
                buildMin = BlockOffset(1, 1, 1),
                buildMax = BlockOffset(15, 4, 15),
                hasCustomStructureFile = false
            )
        )
    }

    private fun pasteTemplateAt(world: World, ox: Int, oy: Int, oz: Int, tmpl: InteriorTemplate) {
        val customFile = File(structuresDir, "${tmpl.id}.nbt")
        if (tmpl.hasCustomStructureFile && customFile.exists()) {
            val loaded = runCatching { Bukkit.getStructureManager().loadStructure(customFile) }.getOrNull()
            if (loaded != null) {
                loaded.place(
                    Location(world, ox.toDouble(), oy.toDouble(), oz.toDouble()),
                    false,
                    StructureRotation.NONE,
                    Mirror.NONE,
                    0,
                    1.0f,
                    Random()
                )
                return
            }
        }

        // Procedural fallback: Schedule 1 Motel Room or Industrial North City Warehouse
        if (tmpl.id == "warehouse") {
            buildProceduralWarehouse(world, ox, oy, oz)
        } else {
            buildProceduralMotelRoom(world, ox, oy, oz)
        }
    }

    private fun buildProceduralMotelRoom(world: World, ox: Int, oy: Int, oz: Int) {
        val w = 11
        val h = 5
        val d = 11

        for (y in 0 until h) {
            for (x in 0 until w) {
                for (z in 0 until d) {
                    val b = world.getBlockAt(ox + x, oy + y, oz + z)
                    val isEdgeX = x == 0 || x == w - 1
                    val isEdgeZ = z == 0 || z == d - 1
                    when {
                        y == 0 -> b.type = if (isEdgeX || isEdgeZ) Material.POLISHED_DEEPSLATE else Material.GREEN_WOOL
                        y == h - 1 -> b.type = if ((x == 3 || x == 7) && (z == 3 || z == 7)) Material.SEA_LANTERN else Material.GRAY_CONCRETE
                        isEdgeX || isEdgeZ -> {
                            // Frosted Schedule 1 motel window on back wall (z == d - 1)
                            if (z == d - 1 && x in 4..6 && y in 2..3) {
                                b.type = Material.LIGHT_GRAY_STAINED_GLASS
                            } else if (y == 1) {
                                b.type = Material.DEEPSLATE_BRICKS
                            } else {
                                b.type = Material.TERRACOTTA
                            }
                        }
                        else -> b.type = Material.AIR
                    }
                }
            }
        }

        // Place Exit Door at (5, 1..2, 0)
        placeDoubleDoor(world, ox + 5, oy + 1, oz + 0, Material.DARK_OAK_DOOR, BlockFace.SOUTH)

        // Starter Motel Furniture (Bed + Desk + Storage Barrel + Lantern)
        placeSimpleBed(world, ox + 8, oy + 1, oz + 8, Material.BLUE_BED, BlockFace.SOUTH)
        world.getBlockAt(ox + 2, oy + 1, oz + 8).type = Material.DARK_OAK_SLAB
        world.getBlockAt(ox + 2, oy + 2, oz + 8).type = Material.LANTERN
        world.getBlockAt(ox + 1, oy + 1, oz + 5).type = Material.BARREL
        world.getBlockAt(ox + 1, oy + 1, oz + 6).type = Material.CRAFTING_TABLE
    }

    private fun buildProceduralWarehouse(world: World, ox: Int, oy: Int, oz: Int) {
        val w = 17
        val h = 6
        val d = 17

        for (y in 0 until h) {
            for (x in 0 until w) {
                for (z in 0 until d) {
                    val b = world.getBlockAt(ox + x, oy + y, oz + z)
                    val isEdgeX = x == 0 || x == w - 1
                    val isEdgeZ = z == 0 || z == d - 1
                    when {
                        y == 0 -> b.type = if ((x + z) % 4 == 0) Material.POLISHED_ANDESITE else Material.GRAY_CONCRETE
                        y == h - 1 -> b.type = if (x in listOf(4, 8, 12) && z in listOf(4, 8, 12)) Material.SEA_LANTERN else Material.DEEPSLATE_TILES
                        isEdgeX || isEdgeZ -> {
                            val isPillar = (x == 0 || x == w - 1 || x == 8) && (z == 0 || z == d - 1 || z == 8)
                            b.type = when {
                                isPillar -> Material.POLISHED_DEEPSLATE
                                y == 4 && ((x in 3..5 || x in 11..13) && isEdgeZ) -> Material.TINTED_GLASS
                                y <= 2 -> Material.DEEPSLATE_BRICKS
                                else -> Material.LIGHT_GRAY_CONCRETE
                            }
                        }
                        else -> b.type = Material.AIR
                    }
                }
            }
        }

        // Place Exit Door at (8, 1..2, 0)
        placeDoubleDoor(world, ox + 8, oy + 1, oz + 0, Material.IRON_DOOR, BlockFace.SOUTH)

        // Starter Industrial Storage Shelves
        for (z in 5..8) {
            world.getBlockAt(ox + 1, oy + 1, oz + z).type = Material.BARREL
            world.getBlockAt(ox + 1, oy + 2, oz + z).type = Material.BARREL
        }
        world.getBlockAt(ox + 15, oy + 1, oz + 8).type = Material.CRAFTING_TABLE
        world.getBlockAt(ox + 15, oy + 1, oz + 9).type = Material.FURNACE
    }

    private fun placeDoubleDoor(world: World, x: Int, y: Int, z: Int, mat: Material, facing: BlockFace) {
        val bottom = world.getBlockAt(x, y, z)
        val top = world.getBlockAt(x, y + 1, z)
        bottom.setType(mat, false)
        top.setType(mat, false)
        (bottom.blockData as? Door)?.let { d ->
            d.half = Bisected.Half.BOTTOM
            d.facing = facing
            bottom.setBlockData(d, false)
        }
        (top.blockData as? Door)?.let { d ->
            d.half = Bisected.Half.TOP
            d.facing = facing
            top.setBlockData(d, false)
        }
    }

    private fun placeSimpleBed(world: World, footX: Int, y: Int, footZ: Int, mat: Material, facing: BlockFace) {
        val foot = world.getBlockAt(footX, y, footZ)
        val head = foot.getRelative(facing)
        foot.setType(mat, false)
        head.setType(mat, false)
        (foot.blockData as? Bed)?.let { b ->
            b.part = Bed.Part.FOOT
            b.facing = facing
            foot.setBlockData(b, false)
        }
        (head.blockData as? Bed)?.let { b ->
            b.part = Bed.Part.HEAD
            b.facing = facing
            head.setBlockData(b, false)
        }
    }

    private fun playSound(player: Player, id: String, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key(id), Sound.Source.MASTER, 0.7f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }

    // ==========================================================
    // 8. YAML Persistence (Templates, Property Definitions, Player Instances)
    // ==========================================================
    fun saveAll() {
        saveTemplates()
        saveDefinitions()
        saveInstances()
    }

    private fun loadTemplates() {
        if (!templatesFile.exists()) return
        val yaml = YamlConfiguration.loadConfiguration(templatesFile)
        val sec = yaml.getConfigurationSection("templates") ?: return
        for (id in sec.getKeys(false)) {
            val s = sec.getConfigurationSection(id) ?: continue
            val tmpl = InteriorTemplate(
                id = id.lowercase(),
                sizeX = s.getInt("size.x", 11),
                sizeY = s.getInt("size.y", 5),
                sizeZ = s.getInt("size.z", 11),
                spawnOffset = SpawnOffset(
                    s.getDouble("spawn.x", 5.5),
                    s.getDouble("spawn.y", 1.0),
                    s.getDouble("spawn.z", 2.5),
                    s.getDouble("spawn.yaw", 0.0).toFloat()
                ),
                exitDoorOffset = BlockOffset(
                    s.getInt("exit-door.x", 5),
                    s.getInt("exit-door.y", 1),
                    s.getInt("exit-door.z", 0)
                ),
                buildMin = BlockOffset(s.getInt("build-min.x", 1), s.getInt("build-min.y", 1), s.getInt("build-min.z", 1)),
                buildMax = BlockOffset(s.getInt("build-max.x", 9), s.getInt("build-max.y", 3), s.getInt("build-max.z", 9)),
                hasCustomStructureFile = s.getBoolean("custom-structure", false)
            )
            templates[tmpl.id] = tmpl
        }
    }

    private fun saveTemplates() {
        val yaml = YamlConfiguration()
        for ((id, t) in templates.toSortedMap()) {
            val p = "templates.$id"
            yaml.set("$p.size.x", t.sizeX)
            yaml.set("$p.size.y", t.sizeY)
            yaml.set("$p.size.z", t.sizeZ)
            yaml.set("$p.spawn.x", t.spawnOffset.x)
            yaml.set("$p.spawn.y", t.spawnOffset.y)
            yaml.set("$p.spawn.z", t.spawnOffset.z)
            yaml.set("$p.spawn.yaw", t.spawnOffset.yaw.toDouble())
            yaml.set("$p.exit-door.x", t.exitDoorOffset.x)
            yaml.set("$p.exit-door.y", t.exitDoorOffset.y)
            yaml.set("$p.exit-door.z", t.exitDoorOffset.z)
            yaml.set("$p.build-min.x", t.buildMin.x)
            yaml.set("$p.build-min.y", t.buildMin.y)
            yaml.set("$p.build-min.z", t.buildMin.z)
            yaml.set("$p.build-max.x", t.buildMax.x)
            yaml.set("$p.build-max.y", t.buildMax.y)
            yaml.set("$p.build-max.z", t.buildMax.z)
            yaml.set("$p.custom-structure", t.hasCustomStructureFile)
        }
        runCatching { yaml.save(templatesFile) }
    }

    private fun loadDefinitions() {
        definitions.clear()
        if (!propsFile.exists()) return
        val yaml = YamlConfiguration.loadConfiguration(propsFile)
        val sec = yaml.getConfigurationSection("properties") ?: return
        for (id in sec.getKeys(false)) {
            val s = sec.getConfigurationSection(id) ?: continue
            val def = PropertyDefinition(
                id = id.lowercase(),
                displayName = s.getString("name") ?: id,
                price = s.getDouble("price", 500.0),
                templateId = (s.getString("template") ?: "motel_room").lowercase(),
                worldName = s.getString("world") ?: continue,
                doorX = s.getInt("door.x"),
                doorY = s.getInt("door.y"),
                doorZ = s.getInt("door.z"),
                exitX = s.getDouble("exit.x"),
                exitY = s.getDouble("exit.y"),
                exitZ = s.getDouble("exit.z"),
                exitYaw = s.getDouble("exit.yaw", 0.0).toFloat()
            )
            definitions[def.id] = def
        }
    }

    private fun saveDefinitions() {
        val yaml = YamlConfiguration()
        for ((id, d) in definitions.toSortedMap()) {
            val p = "properties.$id"
            yaml.set("$p.name", d.displayName)
            yaml.set("$p.price", d.price)
            yaml.set("$p.template", d.templateId)
            yaml.set("$p.world", d.worldName)
            yaml.set("$p.door.x", d.doorX)
            yaml.set("$p.door.y", d.doorY)
            yaml.set("$p.door.z", d.doorZ)
            yaml.set("$p.exit.x", d.exitX)
            yaml.set("$p.exit.y", d.exitY)
            yaml.set("$p.exit.z", d.exitZ)
            yaml.set("$p.exit.yaw", d.exitYaw.toDouble())
        }
        runCatching { yaml.save(propsFile) }
    }

    private fun loadInstances() {
        instances.clear()
        if (!instancesFile.exists()) return
        val yaml = YamlConfiguration.loadConfiguration(instancesFile)
        nextGridIndex = yaml.getInt("next-grid-index", 0)
        val sec = yaml.getConfigurationSection("instances") ?: return
        for (key in sec.getKeys(false)) {
            val s = sec.getConfigurationSection(key) ?: continue
            val ownerUuid = runCatching { UUID.fromString(s.getString("owner-uuid") ?: "") }.getOrNull() ?: continue
            val propId = (s.getString("property-id") ?: continue).lowercase()
            val gridIdx = s.getInt("grid-index", 0)
            if (gridIdx >= nextGridIndex) nextGridIndex = gridIdx + 1

            val guests = s.getStringList("guests")
                .mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() }
                .toMutableSet()

            val machines = linkedMapOf<String, PropertyMachineData>()
            val mSec = s.getConfigurationSection("machines")
            if (mSec != null) {
                for (mk in mSec.getKeys(false)) {
                    val ms = mSec.getConfigurationSection(mk) ?: continue
                    machines[mk] = PropertyMachineData(
                        type = ms.getString("type") ?: "generic",
                        level = ms.getInt("level", 1),
                        lastUpdatedMs = ms.getLong("last-updated-ms", System.currentTimeMillis()),
                        progress = ms.getDouble("progress", 0.0)
                    )
                }
            }

            val inst = PropertyInstance(
                propertyId = propId,
                ownerUuid = ownerUuid,
                ownerName = s.getString("owner-name") ?: "Player",
                gridIndex = gridIdx,
                originX = s.getInt("origin.x"),
                originY = s.getInt("origin.y"),
                originZ = s.getInt("origin.z"),
                guests = guests,
                lastVisitedMs = s.getLong("last-visited-ms", System.currentTimeMillis()),
                machines = machines
            )
            instances[inst.instanceKey()] = inst
        }
    }

    private fun saveInstances() {
        val yaml = YamlConfiguration()
        yaml.set("next-grid-index", nextGridIndex)
        for ((key, inst) in instances) {
            val safeKey = key.replace(":", "__")
            val p = "instances.$safeKey"
            yaml.set("$p.property-id", inst.propertyId)
            yaml.set("$p.owner-uuid", inst.ownerUuid.toString())
            yaml.set("$p.owner-name", inst.ownerName)
            yaml.set("$p.grid-index", inst.gridIndex)
            yaml.set("$p.origin.x", inst.originX)
            yaml.set("$p.origin.y", inst.originY)
            yaml.set("$p.origin.z", inst.originZ)
            yaml.set("$p.guests", inst.guests.map { it.toString() })
            yaml.set("$p.last-visited-ms", inst.lastVisitedMs)
            for ((mk, md) in inst.machines) {
                yaml.set("$p.machines.$mk.type", md.type)
                yaml.set("$p.machines.$mk.level", md.level)
                yaml.set("$p.machines.$mk.last-updated-ms", md.lastUpdatedMs)
                yaml.set("$p.machines.$mk.progress", md.progress)
            }
        }
        runCatching { yaml.save(instancesFile) }
    }
}
