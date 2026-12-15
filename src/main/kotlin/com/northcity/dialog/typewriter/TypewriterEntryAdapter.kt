package com.northcity.dialog.typewriter

import org.bukkit.entity.Player

/**
 * Version-safe adapter for reading speaker name, text, options, criteria, and triggers
 * from Typewriter 0.8.x dialogue entries without fragile Kotlin extension imports.
 */
object TypewriterEntryAdapter {

    fun extractSpeakerName(entry: Any, player: Player, context: Any): String {
        // 1. Direct getter: entry.speakerDisplayName
        invokeNoArg(entry, "getSpeakerDisplayName")?.let { raw ->
            resolveVar(raw, player, context)?.takeIf { it.isNotBlank() }?.let { return it }
        }

        // 2. entry.speaker (Ref<SpeakerEntry> or SpeakerEntry) -> displayName / name
        val speakerRef = invokeNoArg(entry, "getSpeaker")
        val speakerObj = unwrapRef(speakerRef)
        if (speakerObj != null) {
            invokeNoArg(speakerObj, "getDisplayName")?.let { raw ->
                resolveVar(raw, player, context)?.takeIf { it.isNotBlank() }?.let { return it }
            }
            invokeNoArg(speakerObj, "getName")?.let { raw ->
                resolveVar(raw, player, context)?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }

        // 3. Fallback: entry.name
        invokeNoArg(entry, "getName")?.let { raw ->
            resolveVar(raw, player, context)?.takeIf { it.isNotBlank() }?.let { return it }
        }

        return "NPC"
    }

    fun extractText(entry: Any, player: Player, context: Any): String {
        val raw = invokeNoArg(entry, "getText")
            ?: invokeNoArg(entry, "getFormattedText")
            ?: return "..."
        return resolveVar(raw, player, context)?.takeIf { it.isNotBlank() } ?: "..."
    }

    fun extractUsableOptions(entry: Any, player: Player, context: Any): List<Any> {
        val rawOptions = invokeNoArg(entry, "getOptions") as? List<*> ?: return emptyList()
        return rawOptions.filterNotNull().filter { option ->
            matchesOptionCriteria(option, player, context)
        }
    }

    fun extractOptionLabel(option: Any, player: Player, context: Any): String {
        val raw = invokeNoArg(option, "getText")
            ?: invokeNoArg(option, "getDisplayName")
            ?: return "Continue"
        return resolveVar(raw, player, context)?.takeIf { it.isNotBlank() } ?: "Continue"
    }

    fun extractOptionTriggers(option: Any): List<Any> {
        val raw = invokeNoArg(option, "getTriggers") as? List<*> ?: return emptyList()
        return raw.filterNotNull()
    }

    private fun matchesOptionCriteria(option: Any, player: Player, context: Any): Boolean {
        val criteriaList = invokeNoArg(option, "getCriteria") as? List<*> ?: return true
        if (criteriaList.isEmpty()) return true

        for (criterion in criteriaList) {
            if (criterion == null) continue
            val matched = invokeMatches(criterion, player, context)
            if (matched == false) return false
        }
        return true
    }

    private fun invokeMatches(criterion: Any, player: Player, context: Any): Boolean? {
        // Try member methods: matches(player, context) or matches(player)
        for (m in criterion.javaClass.methods) {
            if (m.name != "matches") continue
            val pts = m.parameterTypes
            if (pts.size == 2 && pts[0].isAssignableFrom(player.javaClass) && pts[1].isAssignableFrom(context.javaClass)) {
                return runCatching { m.invoke(criterion, player, context) as? Boolean }.getOrNull()
            }
            if (pts.size == 1 && pts[0].isAssignableFrom(player.javaClass)) {
                return runCatching { m.invoke(criterion, player) as? Boolean }.getOrNull()
            }
        }
        return true
    }

    private fun unwrapRef(obj: Any?): Any? {
        if (obj == null) return null
        val clsName = obj.javaClass.name
        if (clsName.endsWith(".Ref") || clsName.endsWith("Ref")) {
            return invokeNoArg(obj, "get") ?: invokeNoArg(obj, "getEntry")
        }
        return obj
    }

    private fun resolveVar(obj: Any?, player: Player, context: Any): String? {
        if (obj == null) return null
        if (obj is String) return obj

        val methods = obj.javaClass.methods

        // 1. Var.get(player, context)
        for (m in methods) {
            if (m.name == "get" && m.parameterCount == 2) {
                val pts = m.parameterTypes
                if (pts[0].isAssignableFrom(player.javaClass) && pts[1].isAssignableFrom(context.javaClass)) {
                    val res = runCatching { m.invoke(obj, player, context) }.getOrNull()
                    if (res != null) return res.toString()
                }
            }
        }

        // 2. Var.get(player)
        for (m in methods) {
            if (m.name == "get" && m.parameterCount == 1 && m.parameterTypes[0].isAssignableFrom(player.javaClass)) {
                val res = runCatching { m.invoke(obj, player) }.getOrNull()
                if (res != null) return res.toString()
            }
        }

        // 3. Var.get() or getValue()
        invokeNoArg(obj, "get")?.let { return it.toString() }
        invokeNoArg(obj, "getValue")?.let { return it.toString() }

        return obj.toString()
    }

    private fun invokeNoArg(target: Any, methodName: String): Any? {
        return runCatching {
            val m = target.javaClass.methods.firstOrNull { it.name == methodName && it.parameterCount == 0 }
                ?: return null
            m.invoke(target)
        }.getOrNull()
    }
}
