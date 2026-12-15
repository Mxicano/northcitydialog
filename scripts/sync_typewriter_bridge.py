#!/usr/bin/env python3
"""
Inspects the exact Typewriter 0.8.0 + BasicExtension JARs on Gradle's compileClasspath
using `javap`, then generates a 100% API-matched TypewriterBridge.kt before :compileKotlin runs.
"""
import os
import pathlib
import re
import subprocess
import zipfile


def run(cmd: list[str], check: bool = False) -> tuple[int, str]:
    proc = subprocess.run(cmd, text=True, capture_output=True)
    out = proc.stdout + ("\n" + proc.stderr if proc.stderr else "")
    if check and proc.returncode != 0:
        print(out)
        raise SystemExit(f"Command failed ({proc.returncode}): {' '.join(cmd)}")
    return proc.returncode, out


def split_top_level(text: str, sep: str = ",") -> list[str]:
    parts, buf = [], []
    depth = 0
    for ch in text:
        if ch == "<":
            depth += 1
        elif ch == ">":
            depth = max(0, depth - 1)
        if ch == sep and depth == 0:
            item = "".join(buf).strip()
            if item:
                parts.append(item)
            buf = []
        else:
            buf.append(ch)
    tail = "".join(buf).strip()
    if tail:
        parts.append(tail)
    return parts


def java_type_to_kotlin(jtype: str) -> str:
    t = jtype.strip()
    if not t:
        return "Any"
    t = re.sub(r"\?\s+extends\s+", "", t)
    t = re.sub(r"\?\s+super\s+", "", t)
    if t == "?":
        return "*"

    if "<" in t and t.endswith(">"):
        idx = t.index("<")
        outer = java_type_to_kotlin(t[:idx])
        inner_raw = t[idx + 1 : -1]
        inners = [java_type_to_kotlin(p) for p in split_top_level(inner_raw)]
        return f"{outer}<{', '.join(inners)}>"

    mapping = {
        "java.util.List": "List",
        "java.util.Collection": "Collection",
        "java.util.Set": "Set",
        "java.lang.String": "String",
        "java.lang.Object": "Any",
        "java.lang.Boolean": "Boolean",
        "java.lang.Integer": "Int",
        "java.lang.Long": "Long",
        "int": "Int",
        "long": "Long",
        "boolean": "Boolean",
        "double": "Double",
        "float": "Float",
        "void": "Unit",
    }
    if t in mapping:
        return mapping[t]
    return t.replace("$", ".")


def get_compile_classpath_jars() -> list[pathlib.Path]:
    rc, out = run(["gradle", "printTypewriterClasspath", "--no-daemon"])
    # Auto-fix Kotlin version if KSP reports a different required Kotlin version
    m_ksp = re.search(r"downgrade kotlin-gradle-plugin to ([0-9.]+)", out)
    if m_ksp:
        req_kotlin = m_ksp.group(1)
        print(f"Detected KSP required Kotlin version: {req_kotlin}. Updating build.gradle.kts...")
        gfile = pathlib.Path("build.gradle.kts")
        gtext = gfile.read_text(encoding="utf-8")
        gtext = re.sub(r'(kotlin\("jvm"\)\s+version\s+")[^"]+(")', rf'\g<1>{req_kotlin}\g<2>', gtext)
        gfile.write_text(gtext, encoding="utf-8")
        rc, out = run(["gradle", "printTypewriterClasspath", "--no-daemon"])

    if rc != 0:
        print(out)
        raise SystemExit("Failed to run gradle printTypewriterClasspath")

    jars = []
    for line in out.splitlines():
        if line.startswith("CP_JAR="):
            p = pathlib.Path(line.split("=", 1)[1].strip())
            if p.exists() and p.suffix == ".jar":
                jars.append(p)
    return jars


def index_typewriter_classes(jars: list[pathlib.Path]) -> tuple[dict[str, list[str]], list[pathlib.Path]]:
    class_index: dict[str, list[str]] = {}
    tw_jars: list[pathlib.Path] = []

    for jar in jars:
        has_tw = False
        try:
            with zipfile.ZipFile(jar, "r") as zf:
                for name in zf.namelist():
                    if not name.endswith(".class"):
                        continue
                    if not name.startswith("com/typewritermc/"):
                        continue
                    has_tw = True
                    base = name[:-6]
                    if re.search(r"\$\d+", base):
                        continue
                    fqcn = base.replace("/", ".")
                    simple = fqcn.rsplit(".", 1)[-1]
                    class_index.setdefault(simple, []).append(fqcn)
                    if "$" in simple:
                        nested_simple = simple.rsplit("$", 1)[-1]
                        class_index.setdefault(nested_simple, []).append(fqcn)
        except Exception as e:
            print(f"Warn: could not inspect {jar.name}: {e}")
        if has_tw:
            tw_jars.append(jar)

    return class_index, tw_jars


def javap(cp: str, fqcn: str, verbose: bool = False) -> str:
    cmd = ["javap", "-cp", cp, "-p"]
    if verbose:
        cmd.append("-v")
    cmd.append(fqcn)
    rc, out = run(cmd)
    if rc != 0:
        print(f"Warn: javap failed for {fqcn}: {out.strip()}")
        return ""
    return out


def pick_class(index: dict[str, list[str]], simple_name: str, prefer_substrings: list[str] | None = None) -> str | None:
    cands = index.get(simple_name, [])
    if not cands:
        for k, vals in index.items():
            if k.lower() == simple_name.lower():
                cands = vals
                break
    if not cands:
        return None
    if len(cands) == 1:
        return cands[0]
    if prefer_substrings:
        for pref in prefer_substrings:
            for c in cands:
                if pref in c:
                    return c
    top = [c for c in cands if "$" not in c]
    return top[0] if top else cands[0]


def parse_dialogue_messenger(javap_out: str, entry_type_placeholder: str) -> dict:
    info = {
        "ctor_params": [],
        "has_init": False,
        "has_dispose": False,
        "has_end": False,
        "tick_params": None,
        "triggers_return": None,
        "has_state_setter": False,
        "state_is_abstract": False,
        "has_finish_method": False,
        "has_cancel_method": False,
        "state_type_fqcn": None,
        "interaction_context_fqcn": None,
        "is_player_val": False,
        "is_context_val": False,
        "is_entry_val": False,
    }

    lines = [l.strip() for l in javap_out.splitlines()]

    for line in lines:
        m = re.match(r"^(?:public|protected)\s+[\w.$]*DialogueMessenger\(([^)]*)\);", line)
        if m:
            raw_params = split_top_level(m.group(1))
            parsed = []
            for idx, ptype in enumerate(raw_params):
                kt = java_type_to_kotlin(ptype)
                if "Player" in ptype:
                    parsed.append(("player", "org.bukkit.entity.Player"))
                elif "InteractionContext" in ptype:
                    info["interaction_context_fqcn"] = ptype.replace("$", ".")
                    parsed.append(("context", kt))
                elif "DialogueEntry" in ptype or ptype in ("T", "E", "java.lang.Object"):
                    parsed.append(("entry", entry_type_placeholder))
                else:
                    parsed.append((f"arg{idx}", kt))
            info["ctor_params"] = parsed
            break

    for line in lines:
        if re.search(r"\bvoid init\(\);", line) and "final " not in line:
            info["has_init"] = True
        if re.search(r"\bvoid dispose\(\);", line) and "final " not in line:
            info["has_dispose"] = True
        if re.search(r"\bvoid end\(\);", line) and "final " not in line:
            info["has_end"] = True
        if re.search(r"\bvoid finish\(\);", line):
            info["has_finish_method"] = True
        if re.search(r"\bvoid cancel\(\);", line):
            info["has_cancel_method"] = True

        m_tick = re.search(r"\bvoid tick\(([^)]*)\);", line)
        if m_tick and "final " not in line:
            raw_tp = split_top_level(m_tick.group(1))
            tp_list = []
            for idx, ptype in enumerate(raw_tp):
                kt = java_type_to_kotlin(ptype)
                pname = "context" if "Context" in kt else ("cycle" if kt == "Int" else f"arg{idx}")
                tp_list.append((pname, kt))
            info["tick_params"] = tp_list

        m_trig = re.match(r"^(?:public|protected)\s+(?:abstract\s+)?(java\.util\.List(?:<.*>)?)\s+getTriggers\(\);", line)
        if m_trig and "final " not in line:
            info["triggers_return"] = java_type_to_kotlin(m_trig.group(1))

        m_state = re.search(r"\bsetState\(([^)]+)\);", line)
        if m_state:
            info["has_state_setter"] = True
            info["state_type_fqcn"] = m_state.group(1).strip().replace("$", ".")

        if re.search(r"\babstract\s+[\w.$]+\s+getState\(\);", line):
            info["state_is_abstract"] = True

        if re.search(r"\bgetPlayer\(\);", line):
            info["is_player_val"] = True
        if re.search(r"\bgetContext\(\);", line):
            info["is_context_val"] = True
        if re.search(r"\bgetEntry\(\);", line):
            info["is_entry_val"] = True

    return info


def parse_messenger_state_enum(javap_out: str) -> dict:
    constants = re.findall(r"public static final [\w.$]+ (\w+);", javap_out)
    running = next((c for c in constants if "RUN" in c or "ACTIVE" in c), constants[0] if constants else "RUNNING")
    finished = next((c for c in constants if "FINISH" in c or "DONE" in c or "COMPLETE" in c), "FINISHED")
    cancelled = next((c for c in constants if "CANCEL" in c), "CANCELLED")
    return {"all": constants, "running": running, "finished": finished, "cancelled": cancelled}


def parse_messenger_annotation(javap_verbose: str, javap_plain: str) -> dict:
    methods = []
    for line in javap_plain.splitlines():
        m = re.search(r"public abstract\s+([\w.$<>?\[\] ]+?)\s+(\w+)\(\);", line)
        if m:
            methods.append((m.group(2), m.group(1).strip()))

    has_default = set()
    current_method = None
    for line in javap_verbose.splitlines():
        m = re.match(r"^\s*public abstract\s+.+?\s+(\w+)\(\);", line)
        if m:
            current_method = m.group(1)
        elif "AnnotationDefault:" in line and current_method:
            has_default.add(current_method)

    return {"methods": methods, "has_default": has_default}


def parse_initializable(javap_out: str) -> dict:
    init_suspend = bool(re.search(r"\binitialize\([^)]*Continuation", javap_out))
    shut_suspend = bool(re.search(r"\bshutdown\([^)]*Continuation", javap_out))
    has_shutdown = "shutdown(" in javap_out
    return {
        "init_suspend": init_suspend,
        "shut_suspend": shut_suspend,
        "has_shutdown": has_shutdown,
    }


def build_messenger_annotation_code(
    ann_fqcn: str,
    entry_fqcn: str,
    ann_info: dict,
    filter_fqcn: str | None,
) -> str:
    args = []
    methods = ann_info["methods"]
    has_default = ann_info["has_default"]

    for mname, mtype in methods:
        is_required = mname not in has_default
        if mname in ("value", "entry", "dialogue"):
            prefix = "" if mname == "value" else f"{mname} = "
            args.append(f"{prefix}{entry_fqcn}::class")
        elif mname == "priority":
            args.append("priority = 10")
        elif "Filter" in mtype and is_required and filter_fqcn:
            args.append(f"{mname} = {filter_fqcn}::class")
        elif is_required:
            if "int" in mtype:
                args.append(f"{mname} = 10")
            elif "boolean" in mtype:
                args.append(f"{mname} = true")
            elif "String" in mtype:
                args.append(f'{mname} = "northcity"')
            elif "Class" in mtype and filter_fqcn:
                args.append(f"{mname} = {filter_fqcn}::class")

    if not args:
        args.append(f"{entry_fqcn}::class")
    return f"@{ann_fqcn}({', '.join(args)})"


def generate_bridge_kt(
    init_fqcn: str,
    init_info: dict,
    singleton_fqcn: str,
    messenger_ann_fqcn: str,
    ann_info: dict,
    filter_fqcn: str | None,
    dialogue_messenger_fqcn: str,
    dm_info: dict,
    state_fqcn: str,
    state_info: dict,
    spoken_entry_fqcn: str | None,
    option_entry_fqcn: str | None,
) -> str:
    init_mod = "suspend " if init_info["init_suspend"] else ""
    shut_mod = "suspend " if init_info["shut_suspend"] else ""

    shutdown_block = ""
    if init_info["has_shutdown"]:
        shutdown_block = f"""
    override {shut_mod}fun shutdown() {{
        command?.cleanupAll()
        DialogManager.shutdown()
        hostPlugin?.logger?.info("[NorthCityDialog] Shut down cleanly.")
    }}"""

    def render_messenger_class(class_name: str, entry_fqcn: str, is_option: bool) -> str:
        ann_line = build_messenger_annotation_code(messenger_ann_fqcn, entry_fqcn, ann_info, filter_fqcn)

        ctor_params = dm_info["ctor_params"]
        if not ctor_params:
            ic = dm_info["interaction_context_fqcn"] or "com.typewritermc.core.interaction.InteractionContext"
            ctor_params = [
                ("player", "org.bukkit.entity.Player"),
                ("context", ic),
                ("entry", entry_fqcn),
            ]

        ctor_decl_parts = []
        super_call_parts = []
        for pname, ptype in ctor_params:
            actual_type = entry_fqcn if ptype == "__ENTRY__" else ptype
            if pname == "player" and not dm_info["is_player_val"]:
                ctor_decl_parts.append(f"private val localPlayer: {actual_type}")
                super_call_parts.append("localPlayer")
            elif pname == "context" and not dm_info["is_context_val"]:
                ctor_decl_parts.append(f"private val localContext: {actual_type}")
                super_call_parts.append("localContext")
            elif pname == "entry" and not dm_info["is_entry_val"]:
                ctor_decl_parts.append(f"private val localEntry: {actual_type}")
                super_call_parts.append("localEntry")
            else:
                ctor_decl_parts.append(f"{pname}: {actual_type}")
                super_call_parts.append(pname)

        p_ref = "player" if dm_info["is_player_val"] else "localPlayer"
        c_ref = "context" if dm_info["is_context_val"] else "localContext"
        e_ref = "entry" if dm_info["is_entry_val"] else "localEntry"

        ctor_decl = ",\n    ".join(ctor_decl_parts)
        super_args = ", ".join(super_call_parts)

        running_enum = f"{state_fqcn}.{state_info['running']}"
        finished_enum = f"{state_fqcn}.{state_info['finished']}"
        cancelled_enum = f"{state_fqcn}.{state_info['cancelled']}"

        state_decl = ""
        if dm_info["state_is_abstract"]:
            state_decl = f"    override var state: {state_fqcn} = {running_enum}\n"

        if dm_info["has_state_setter"] or dm_info["state_is_abstract"]:
            finish_stmt = f"state = {finished_enum}"
            cancel_stmt = f"state = {cancelled_enum}"
        else:
            finish_stmt = "finish()" if dm_info["has_finish_method"] else f"state = {finished_enum}"
            cancel_stmt = "cancel()" if dm_info["has_cancel_method"] else f"state = {cancelled_enum}"

        triggers_block = ""
        if is_option and dm_info["triggers_return"]:
            t_ret = dm_info["triggers_return"]
            triggers_block = f"""
    @Suppress("UNCHECKED_CAST")
    override val triggers: {t_ret}
        get() {{
            val opt = usableOptions.getOrNull(chosenIndex) ?: return emptyList()
            return TypewriterEntryAdapter.extractOptionTriggers(opt) as {t_ret}
        }}
"""

        init_override = "override " if dm_info["has_init"] else ""
        super_init_line = "        super.init()\n" if dm_info["has_init"] else ""

        if is_option:
            body_init = f"""        val speaker = TypewriterEntryAdapter.extractSpeakerName({e_ref}, {p_ref}, {c_ref})
        val theme = DialogConfig.themeForSpeaker(speaker)

        usableOptions = TypewriterEntryAdapter.extractUsableOptions({e_ref}, {p_ref}, {c_ref})
        val labels = usableOptions.map {{ TypewriterEntryAdapter.extractOptionLabel(it, {p_ref}, {c_ref}) }}

        session = DialogSession(
            player = {p_ref},
            theme = theme,
            rawSpeakerName = speaker,
            rawText = TypewriterEntryAdapter.extractText({e_ref}, {p_ref}, {c_ref}),
            rawOptions = labels,
            origin = {p_ref}.location.clone(),
            onSelectOption = {{ idx ->
                chosenIndex = idx
                {finish_stmt}
            }},
            onAdvance = {{ {finish_stmt} }},
            onCancel = {{ {cancel_stmt} }}
        ).also {{ DialogManager.start(it) }}"""
            extra_fields = """    private var usableOptions: List<Any> = emptyList()
    private var chosenIndex: Int = -1
"""
        else:
            body_init = f"""        val speaker = TypewriterEntryAdapter.extractSpeakerName({e_ref}, {p_ref}, {c_ref})
        val theme = DialogConfig.themeForSpeaker(speaker)

        session = DialogSession(
            player = {p_ref},
            theme = theme,
            rawSpeakerName = speaker,
            rawText = TypewriterEntryAdapter.extractText({e_ref}, {p_ref}, {c_ref}),
            rawOptions = emptyList(),
            origin = {p_ref}.location.clone(),
            onSelectOption = {{}},
            onAdvance = {{ {finish_stmt} }},
            onCancel = {{ {cancel_stmt} }}
        ).also {{ DialogManager.start(it) }}"""
            extra_fields = ""

        if dm_info["tick_params"] is not None:
            t_params = ", ".join(f"{n}: {t}" for n, t in dm_info["tick_params"])
            tick_block = f"""
    override fun tick({t_params}) {{
        if (state != {running_enum}) return
        session?.tick()
    }}"""
        else:
            tick_block = ""

        dispose_block = ""
        if dm_info["has_dispose"]:
            dispose_block = f"""
    override fun dispose() {{
        super.dispose()
        DialogManager.end({p_ref}.uniqueId, expectedSession = session, clearVisuals = true)
    }}"""
        elif dm_info["has_end"]:
            dispose_block = f"""
    override fun end() {{
        super.end()
        DialogManager.end({p_ref}.uniqueId, expectedSession = session, clearVisuals = true)
    }}"""

        return f"""
{ann_line}
class {class_name}(
    {ctor_decl}
) : {dialogue_messenger_fqcn}<{entry_fqcn}>({super_args}) {{

{state_decl}    private var session: DialogSession? = null
{extra_fields}{triggers_block}
    {init_override}fun init() {{
{super_init_line}{body_init}
    }}{tick_block}{dispose_block}
}}
"""

    messengers_code = ""
    if spoken_entry_fqcn:
        messengers_code += render_messenger_class("NorthCitySpokenMessenger", spoken_entry_fqcn, is_option=False)
    if option_entry_fqcn:
        messengers_code += render_messenger_class("NorthCityOptionMessenger", option_entry_fqcn, is_option=True)

    return f"""package com.northcity.dialog.typewriter

import com.northcity.dialog.command.NorthCityCommand
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.DialogSession
import org.bukkit.Bukkit
import org.bukkit.plugin.Plugin

@{singleton_fqcn}
object NorthCityDialogInitializer : {init_fqcn} {{
    private var command: NorthCityCommand? = null
    private var hostPlugin: Plugin? = null

    override {init_mod}fun initialize() {{
        val plugin = Bukkit.getPluginManager().getPlugin("Typewriter")
            ?: Bukkit.getPluginManager().plugins.first()
        hostPlugin = plugin

        DialogConfig.load(plugin)
        DialogManager.register(plugin)

        if (command == null) {{
            val cmd = NorthCityCommand(plugin)
            command = cmd
            runCatching {{
                Bukkit.getCommandMap().register("northcitydialog", cmd)
            }}
        }}
        plugin.logger.info("[NorthCityDialog] Initialized v2.1.0 successfully! Use /ncdialog test to preview the HUD.")
    }}{shutdown_block}
}}
{messengers_code}"""


def main() -> None:
    jars = get_compile_classpath_jars()
    print(f"Resolved {len(jars)} compileClasspath JARs.")
    cp = os.pathsep.join(str(j) for j in jars)

    index, tw_jars = index_typewriter_classes(jars)
    print("Typewriter JARs on compileClasspath:")
    for tj in tw_jars:
        print("  -", tj.name)

    init_fqcn = pick_class(index, "Initializable", ["core.extension"])
    singleton_fqcn = pick_class(index, "Singleton", ["core.extension.annotations", "annotations"])
    messenger_ann_fqcn = pick_class(index, "Messenger", ["annotations"])
    dialogue_messenger_fqcn = pick_class(index, "DialogueMessenger", ["dialogue", "messenger", "entry"])
    state_fqcn = pick_class(index, "MessengerState", ["dialogue", "messenger", "entry"])
    spoken_fqcn = pick_class(index, "SpokenDialogueEntry", ["basic", "dialogue", "entries"])
    option_fqcn = pick_class(index, "OptionDialogueEntry", ["basic", "dialogue", "entries"])
    filter_fqcn = (
        pick_class(index, "JavaMessengerFilter", ["dialogue", "messenger"])
        or pick_class(index, "EmptyMessengerFilter", ["dialogue", "messenger"])
        or pick_class(index, "DefaultMessengerFilter", ["dialogue", "messenger"])
        or pick_class(index, "MessengerFilter", ["dialogue", "messenger"])
    )

    print("Discovered Typewriter API classes:")
    for label, val in [
        ("Initializable", init_fqcn),
        ("Singleton", singleton_fqcn),
        ("Messenger (annotation)", messenger_ann_fqcn),
        ("DialogueMessenger", dialogue_messenger_fqcn),
        ("MessengerState", state_fqcn),
        ("SpokenDialogueEntry", spoken_fqcn),
        ("OptionDialogueEntry", option_fqcn),
        ("MessengerFilter", filter_fqcn),
    ]:
        print(f"  {label:24s} -> {val}")

    missing = [k for k, v in [
        ("Initializable", init_fqcn),
        ("Singleton", singleton_fqcn),
        ("Messenger", messenger_ann_fqcn),
        ("DialogueMessenger", dialogue_messenger_fqcn),
        ("MessengerState", state_fqcn),
    ] if not v]

    if missing:
        print("Relevant dialogue/messenger classes found in JARs:")
        for simple, fqcns in sorted(index.items()):
            if any(k in simple.lower() for k in ["dialog", "messeng", "spoken", "option", "init", "single"]):
                print(f"  {simple}: {fqcns}")
        raise SystemExit(f"Missing required Typewriter API classes: {missing}")

    init_javap = javap(cp, init_fqcn)
    dm_javap = javap(cp, dialogue_messenger_fqcn)
    state_javap = javap(cp, state_fqcn)
    ann_plain = javap(cp, messenger_ann_fqcn)
    ann_verbose = javap(cp, messenger_ann_fqcn, verbose=True)

    print("\n--- javap Initializable ---\n" + init_javap)
    print("\n--- javap DialogueMessenger ---\n" + dm_javap)
    print("\n--- javap MessengerState ---\n" + state_javap)
    print("\n--- javap @Messenger ---\n" + ann_plain)

    # Also log BasicExtension's built-in spoken/option messengers if present (super useful diagnostic)
    for simple, fqcns in sorted(index.items()):
        if "messenger" in simple.lower() and ("spoken" in simple.lower() or "option" in simple.lower()):
            for f in fqcns[:2]:
                print(f"\n--- javap reference {f} ---\n" + javap(cp, f))

    init_info = parse_initializable(init_javap)
    dm_info = parse_dialogue_messenger(dm_javap, "__ENTRY__")
    state_info = parse_messenger_state_enum(state_javap)
    ann_info = parse_messenger_annotation(ann_verbose, ann_plain)

    if dm_info["state_type_fqcn"]:
        state_fqcn = dm_info["state_type_fqcn"]

    print("Parsed DialogueMessenger metadata:", dm_info)
    print("Parsed MessengerState constants:", state_info)
    print("Parsed @Messenger annotation:", ann_info)
    print("Parsed Initializable metadata:", init_info)

    bridge_kt = generate_bridge_kt(
        init_fqcn=init_fqcn,
        init_info=init_info,
        singleton_fqcn=singleton_fqcn,
        messenger_ann_fqcn=messenger_ann_fqcn,
        ann_info=ann_info,
        filter_fqcn=filter_fqcn,
        dialogue_messenger_fqcn=dialogue_messenger_fqcn,
        dm_info=dm_info,
        state_fqcn=state_fqcn,
        state_info=state_info,
        spoken_entry_fqcn=spoken_fqcn,
        option_entry_fqcn=option_fqcn,
    )

    out_path = pathlib.Path("src/main/kotlin/com/northcity/dialog/typewriter/TypewriterBridge.kt")
    out_path.write_text(bridge_kt, encoding="utf-8")
    print(f"\nGenerated exact TypewriterBridge.kt ({len(bridge_kt)} bytes) at {out_path}")
    print("========== Generated TypewriterBridge.kt ==========")
    print(bridge_kt)
    print("===================================================")


if __name__ == "__main__":
    main()
