# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Class A check: the exported surface of the shipping app, against its reviewed list.

The source manifest is not the surface an attacker sees. Dependencies inject components into
the merged manifest that the project never declared: the release merge here carries an exported
`ProfileInstallReceiver` from androidx.profileinstaller, guarded by the signature|privileged
DUMP permission, which appears nowhere in `app/src/main/AndroidManifest.xml`. It is acceptable
and documented — but it was never reviewed, and an unreviewed exported component is one a
penetration test finds before its owner does.

This compares the merged release manifest against `config/manifest-surface.json`: every exported
component must be listed, listed components must keep the guard they were reviewed with, the
application must keep its backup and cleartext attributes, and it must never ship debuggable.

Navigation and configuration only. It reads a build artifact and a reviewed list; it decides
nothing about whether a reviewed guard is sufficient, and it cannot see runtime registration.
"""
import argparse
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ElementTree

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[1]
SURFACE = "config/manifest-surface.json"
ANDROID = "{http://schemas.android.com/apk/res/android}"
COMPONENTS = ("activity", "activity-alias", "service", "receiver", "provider")


def load(root):
    path = root / SURFACE
    if not path.exists():
        return None, f"Missing reviewed surface: {SURFACE}"
    try:
        return json.loads(path.read_text(encoding="utf-8-sig")), None
    except json.JSONDecodeError as error:
        return None, f"Malformed {SURFACE}: {error}"


TOOLS = "{http://schemas.android.com/tools}"
KNOWN_INJECTED_APP_ATTRIBUTES = {
    ANDROID + "appComponentFactory": "androidx.core.app.CoreComponentFactory",
    ANDROID + "extractNativeLibs": "false",
}


def format_attr_name(attr):
    if attr.startswith(ANDROID):
        return "android:" + attr[len(ANDROID):]
    if attr.startswith(TOOLS):
        return "tools:" + attr[len(TOOLS):]
    return attr


def observed_filters(node):
    """Each intent filter as its sorted actions, categories, and any data element at all.

    A data element is recorded rather than described: scheme, host, path and mime type are all
    ways of saying "this component accepts something a stranger chose", which is the property
    that matters for an unguarded entry point.
    """
    found = []
    for element in node.iter("intent-filter"):
        found.append({
            "actions": sorted(a.get(ANDROID + "name") or "" for a in element.iter("action")),
            "categories": sorted(c.get(ANDROID + "name") or "" for c in element.iter("category")),
            "data": sorted(
                "|".join(f"{k.split('}')[-1]}={v}" for k, v in sorted(d.attrib.items()))
                for d in element.iter("data")),
        })
    return sorted(found, key=lambda item: (item["actions"], item["categories"], item["data"]))


def staleness(root, manifest, reviewed=None):
    """Refuses a merged artifact that does not reflect what the source manifest declares.

    A merged manifest is a build output, and checking a stale one reports the surface of a
    build nobody ships -- the same failure as reading a stale log: green, about the wrong thing.

    The check is content-driven (not timestamp-driven): reformatting or touching source without
    semantic changes continues to pass. Content freshness compares:
    1. Requested and declared permissions, including additions, removals, attribute changes,
       and attribute removals.
    2. Application attributes, including values, additions, and non-injected removals.
    3. Components (activities, services, receivers, providers), their attributes (exported,
       guards, etc.), attribute removals, and their intent filters.
    4. Exact package matching for known packages, with unique unambiguous suffix matching only
       for legacy disposable fixtures where no package is declared.
    5. Refusal of missing names, duplicates, ambiguous definitions, and malformed filters.
    6. Refusal of source placeholders and merger directives (tools:node, tools:replace) that
       cannot be statically proven fresh without build-bound provenance.
    7. Unresolved placeholders (${...}) or residual merger directives in merged output.
    Dependency-injected components and permissions documented in reviewed surface are preserved
    without free-text heuristics.
    """
    source = root / "app/src/main/AndroidManifest.xml"
    if not source.exists():
        return ["Source manifest is missing; nothing to compare the merged output against"]
    manifest_path = Path(manifest)
    if not manifest_path.exists():
        return [f"Merged manifest is missing: {manifest_path}"]
    try:
        source_root = ElementTree.parse(source).getroot()
    except ElementTree.ParseError as error:
        return [f"Unparseable source manifest while checking freshness: {error}"]
    try:
        merged_root = ElementTree.parse(manifest_path).getroot()
    except ElementTree.ParseError as error:
        return [f"Unparseable merged manifest while checking freshness: {error}"]

    source_app = source_root.find("application")
    merged_app = merged_root.find("application")
    if source_app is None or merged_app is None:
        return ["A manifest has no <application> while checking freshness"]

    # The only first-party Android dependency with its own shipping manifest today.
    # Read its exact declarations; reviewed permission capability alone cannot prove origin/freshness.
    dependency = root / "bbs/android/src/main/AndroidManifest.xml"
    owned_namespaces = set()
    if dependency.exists():
        namespace_file = root / "bbs/android/build.gradle.kts"
        if not namespace_file.is_file():
            return ["Missing BBS namespace authority; rebuild-bound provenance required"]
        match = re.search(r'namespace\s*=\s*"([^"]+)"', namespace_file.read_text(encoding="utf-8"))
        if not match:
            return ["Ambiguous BBS namespace authority; rebuild-bound provenance required"]
        namespace = match.group(1)
        owned_namespaces.add(namespace)
        try:
            dependency_root = ElementTree.parse(dependency).getroot()
        except ElementTree.ParseError as error:
            return [f"Unparseable BBS source manifest: {error}"]
        dependency_app = dependency_root.find("application")
        if dependency_app is None or dependency_app.attrib:
            return ["Unsupported BBS application merge; build-bound provenance required"]
        for node in dependency_root:
            if node is dependency_app:
                for child in node:
                    if child.tag in COMPONENTS:
                        raw = child.get(ANDROID + "name", "")
                        if raw.startswith("."):
                            child.set(ANDROID + "name", namespace + raw)
                        elif raw and "." not in raw:
                            child.set(ANDROID + "name", namespace + "." + raw)
                    source_app.append(child)
            else:
                source_root.append(node)

    found = []

    # 1. Detect unresolved placeholders and merger directives in source and merged manifests
    for elem in source_root.iter():
        for k, v in elem.attrib.items():
            if k.startswith(TOOLS):
                found.append(f"Source manifest contains merger directive: {format_attr_name(k)}={v!r}. Content projection cannot prove freshness without build-bound provenance.")
            if isinstance(v, str) and "${" in v and "}" in v:
                found.append(f"Source manifest contains unresolved placeholder: {v!r}. Content projection cannot prove freshness without build-bound provenance.")
        if elem.text and "${" in elem.text and "}" in elem.text:
            found.append(f"Source manifest contains unresolved placeholder in text: {elem.text.strip()!r}. Content projection cannot prove freshness without build-bound provenance.")

    for elem in merged_root.iter():
        for k, v in elem.attrib.items():
            if k.startswith(TOOLS):
                found.append(f"Merged manifest contains unresolved merger directive: {format_attr_name(k)}={v!r}")
            if isinstance(v, str) and "${" in v and "}" in v:
                found.append(f"Merged manifest contains unresolved placeholder: {v!r}")
        if elem.text and "${" in elem.text and "}" in elem.text:
            found.append(f"Merged manifest contains unresolved placeholder in text: {elem.text.strip()!r}")

    # Determine application package
    pkg = source_root.get("package") or merged_root.get("package")
    if not pkg:
        gradle_file = root / "app/build.gradle.kts"
        if gradle_file.exists():
            match = re.search(r'namespace\s*=\s*"([^"]+)"', gradle_file.read_text(encoding="utf-8"))
            if match:
                pkg = match.group(1)

    def resolve_component_name(raw_name):
        if not raw_name:
            return raw_name
        if pkg:
            if raw_name.startswith("."):
                return pkg + raw_name
            if "." not in raw_name:
                return f"{pkg}.{raw_name}"
        return raw_name

    # Determine reviewed authority
    if reviewed is None:
        reviewed, _ = load(root)
    reviewed_exported_names = set()
    injected_permissions = set()
    if reviewed:
        reviewed_exported_names = {entry["name"] for entry in reviewed.get("exported", [])}
    if pkg:
        injected_permissions.add(f"{pkg}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        owned_namespaces.add(pkg)

    # 2. Permissions freshness
    source_uses = {}
    for kind in ("uses-permission", "uses-permission-sdk-23"):
        for node in source_root.iter(kind):
            name = node.get(ANDROID + "name")
            if not name:
                found.append(f"Source declares <{kind}> with missing android:name")
                continue
            if name in source_uses:
                found.append(f"Duplicate <{kind}> declaration in source manifest: {name}")
                continue
            attrs = {k: v for k, v in node.attrib.items() if k != ANDROID + "name"}
            source_uses[name] = {"kind": kind, "attrs": attrs}

    source_perms = {}
    for node in source_root.iter("permission"):
        name = node.get(ANDROID + "name")
        if not name:
            found.append("Source declares <permission> with missing android:name")
            continue
        if name in source_perms:
            found.append(f"Duplicate <permission> declaration in source manifest: {name}")
            continue
        attrs = {k: v for k, v in node.attrib.items() if k != ANDROID + "name"}
        source_perms[name] = attrs

    merged_uses = {}
    for kind in ("uses-permission", "uses-permission-sdk-23"):
        for node in merged_root.iter(kind):
            name = node.get(ANDROID + "name")
            if not name:
                found.append(f"Merged output declares <{kind}> with missing android:name")
                continue
            if name in merged_uses:
                found.append(f"Duplicate <{kind}> in merged output: {name}")
                continue
            attrs = {k: v for k, v in node.attrib.items() if k != ANDROID + "name"}
            merged_uses[name] = {"kind": kind, "attrs": attrs}

    merged_perms = {}
    for node in merged_root.iter("permission"):
        name = node.get(ANDROID + "name")
        if not name:
            found.append("Merged output declares <permission> with missing android:name")
            continue
        if name in merged_perms:
            found.append(f"Duplicate <permission> in merged output: {name}")
            continue
        attrs = {k: v for k, v in node.attrib.items() if k != ANDROID + "name"}
        merged_perms[name] = attrs

    for name, data in sorted(source_uses.items()):
        if name not in merged_uses:
            found.append(f"Source requests permission {name}, absent from merged output")
        else:
            merged_data = merged_uses[name]
            if data["kind"] != merged_data["kind"]:
                found.append(f"Source requests {name} via {data['kind']}, but merged has {merged_data['kind']}")
            for ak, av in sorted(data["attrs"].items()):
                if ak not in merged_data["attrs"]:
                    found.append(f"Source requests {name} with {format_attr_name(ak)}={av!r}, absent from merged output")
                elif merged_data["attrs"][ak] != av:
                    found.append(f"Source requests {name} with {format_attr_name(ak)}={av!r}, but merged output has {merged_data['attrs'][ak]!r}")
            for ak, av in sorted(merged_data["attrs"].items()):
                if ak not in data["attrs"]:
                    found.append(f"Merged output retains permission {name} attribute {format_attr_name(ak)}={av!r}, removed or absent from source manifest")

    for name, attrs in sorted(source_perms.items()):
        if name not in merged_perms:
            found.append(f"Source declares permission {name}, absent from merged output")
        else:
            merged_attrs = merged_perms[name]
            for ak, av in sorted(attrs.items()):
                if ak not in merged_attrs:
                    found.append(f"Source declares permission {name} with {format_attr_name(ak)}={av!r}, absent from merged output")
                elif merged_attrs[ak] != av:
                    found.append(f"Source declares permission {name} with {format_attr_name(ak)}={av!r}, but merged output has {merged_attrs[ak]!r}")
            for ak, av in sorted(merged_attrs.items()):
                if ak not in attrs:
                    found.append(f"Merged output retains declared permission {name} attribute {format_attr_name(ak)}={av!r}, removed or absent from source manifest")

    for name in sorted(merged_uses):
        if name not in source_uses and name not in injected_permissions:
            found.append(f"Merged output requests permission {name}, absent from source manifest (removed or unmerged)")

    for name in sorted(merged_perms):
        if name not in source_perms and name not in injected_permissions:
            found.append(f"Merged output declares permission {name}, absent from source manifest (removed or unmerged)")

    # 3. Application attributes freshness
    source_app_attrs = dict(source_app.attrib)
    merged_app_attrs = dict(merged_app.attrib)

    for ak, av in sorted(source_app_attrs.items()):
        if ak not in merged_app_attrs:
            found.append(f"Source declares <application> attribute {format_attr_name(ak)}, absent from merged output")
        elif merged_app_attrs[ak] != av:
            found.append(f"Source declares <application> {format_attr_name(ak)}={av!r}, but merged output has {merged_app_attrs[ak]!r}")

    for ak, av in sorted(merged_app_attrs.items()):
        if ak not in source_app_attrs and KNOWN_INJECTED_APP_ATTRIBUTES.get(ak) != av:
            found.append(f"Merged output has <application> attribute {format_attr_name(ak)}={av!r}, absent from source manifest (removed or unmerged)")

    # 4. Components and Intent Filters freshness
    source_components = {}
    for kind in COMPONENTS:
        for node in source_app.iter(kind):
            raw_name = node.get(ANDROID + "name")
            if not raw_name:
                found.append(f"Source declares <{kind}> with missing android:name")
                continue
            resolved = resolve_component_name(raw_name)
            if resolved in source_components:
                found.append(f"Duplicate <{kind}> declaration in source manifest: {raw_name}")
                continue
            for element in node.iter("intent-filter"):
                for a in element.iter("action"):
                    if not a.get(ANDROID + "name"):
                        found.append(f"Malformed intent filter in {raw_name}: <action> missing android:name")
                for c in element.iter("category"):
                    if not c.get(ANDROID + "name"):
                        found.append(f"Malformed intent filter in {raw_name}: <category> missing android:name")
            attrs = {k: v for k, v in node.attrib.items() if k != ANDROID + "name"}
            filters = observed_filters(node)
            source_components[resolved] = {
                "kind": kind,
                "raw_name": raw_name,
                "node": node,
                "attrs": attrs,
                "filters": filters
            }

    merged_components = {}
    for kind in COMPONENTS:
        for node in merged_app.iter(kind):
            raw_name = node.get(ANDROID + "name")
            if not raw_name:
                found.append(f"Merged output declares <{kind}> with missing android:name")
                continue
            resolved = resolve_component_name(raw_name)
            if resolved in merged_components:
                found.append(f"Duplicate <{kind}> in merged output: {raw_name}")
                continue
            for element in node.iter("intent-filter"):
                for a in element.iter("action"):
                    if not a.get(ANDROID + "name"):
                        found.append(f"Malformed intent filter in {raw_name}: <action> missing android:name")
                for c in element.iter("category"):
                    if not c.get(ANDROID + "name"):
                        found.append(f"Malformed intent filter in {raw_name}: <category> missing android:name")
            attrs = {k: v for k, v in node.attrib.items() if k != ANDROID + "name"}
            filters = observed_filters(node)
            merged_components[resolved] = {
                "kind": kind,
                "raw_name": raw_name,
                "node": node,
                "attrs": attrs,
                "filters": filters
            }

    for resolved, s_info in sorted(source_components.items()):
        if resolved in merged_components:
            m_res = resolved
        elif not pkg:
            candidates = [k for k in merged_components if k.endswith(s_info["raw_name"])]
            if len(candidates) == 1:
                m_res = candidates[0]
            elif len(candidates) > 1:
                found.append(f"Ambiguous component match for {s_info['kind']} {s_info['raw_name']} in merged output: {candidates}")
                continue
            else:
                found.append(f"Source declares {s_info['kind']} {s_info['raw_name']}, absent from the merged output")
                continue
        else:
            found.append(f"Source declares {s_info['kind']} {s_info['raw_name']}, absent from the merged output")
            continue

        m_info = merged_components[m_res]
        if s_info["kind"] != m_info["kind"]:
            found.append(f"Source declares {s_info['raw_name']} as {s_info['kind']}, but merged output has {m_info['kind']}")

        for ak, av in sorted(s_info["attrs"].items()):
            m_val = m_info["attrs"].get(ak)
            if ak not in m_info["attrs"]:
                found.append(f"Source declares {s_info['kind']} {s_info['raw_name']} attribute {format_attr_name(ak)}={av!r}, absent from merged output")
            elif m_val != av:
                found.append(f"Source declares {s_info['kind']} {s_info['raw_name']} {format_attr_name(ak)}={av!r}, but merged output has {m_val!r}")

        for ak, av in sorted(m_info["attrs"].items()):
            if ak not in s_info["attrs"]:
                found.append(f"Merged output retains {s_info['kind']} {s_info['raw_name']} attribute {format_attr_name(ak)}={av!r}, removed or absent from source manifest")

        if s_info["filters"] != m_info["filters"]:
            found.append(f"Source declares intent filters for {s_info['kind']} {s_info['raw_name']} that differ from merged output")

    for m_res, m_info in sorted(merged_components.items()):
        if m_res not in source_components:
            if not pkg:
                continue
            if any(m_res.startswith(namespace + ".") for namespace in owned_namespaces):
                found.append(f"Merged output contains {m_info['kind']} {m_info['raw_name']}, absent from source manifest (removed or unmerged)")
            elif m_res not in reviewed_exported_names and m_info["attrs"].get(ANDROID + "exported") != "false":
                found.append(f"Merged output contains unreviewed external {m_info['kind']} {m_info['raw_name']}")

    if found:
        found.append("Reassemble the release variant; the merged artifact predates the source.")
    return found


def permission_findings(root_element, reviewed):
    """Every permission the shipping app requests or declares, against the reviewed list.

    This was a hole worth recording: `config/manifest-surface.json` carried a
    `reviewed_permissions` key from the day it was written, and **nothing read it**. A claimed
    property that no check enforces is the shape of defect this project treats as real, and
    permissions are precisely what IMP-17.03 names.

    The property being held is strong and easy to lose: the app requests **exactly the platform
    permissions in `reviewed_permissions`** -- nine at baseline 493 (RECORD_AUDIO, FOREGROUND_SERVICE,
    FOREGROUND_SERVICE_DATA_SYNC, POST_NOTIFICATIONS, INTERNET, FOREGROUND_SERVICE_SPECIAL_USE,
    ACCESS_NETWORK_STATE, ACCESS_LOCAL_NETWORK and MANAGE_EXTERNAL_STORAGE), each approved by Doug
    for one stated purpose recorded beside it. Baseline 495 adds a tenth, REQUEST_INSTALL_PACKAGES,
    for Doug's Check for updates decision; root review of its entry is part of that baseline's acceptance. Baseline 590
    adds an eleventh, REQUEST_DELETE_PACKAGES, for the Apps page's Uninstall (Android's own confirmation). Baseline
    601 adds FOREGROUND_SERVICE_MEDIA_PROJECTION for a recording the person started with Android's consent. Baseline
    1070 adds NEARBY_WIFI_DEVICES (never for location) and CHANGE_WIFI_STATE for Share Goldenage's hotspot on Android
    13+, asked for only at Make a hotspot; still no location. Baseline 1161 adds REORDER_TASKS: on Play, the Library's
    own task comes forward without Android 11's recents route (INV-851). When this was written there was one, RECORD_AUDIO;
    the count is deliberately not the rule, the reviewed list is. Its one declared permission is
    generated by the Android Gradle plugin, guards its own runtime-registered receivers, and is
    `signature`-protected, so only a build signed with the same key can hold it. A single
    unreviewed `<uses-permission>` -- added in source, or injected by a dependency into the merged
    manifest where no source file would show it -- changes what this app can do to a user's
    library, and would otherwise ship with every existing test still green.
    """
    allowed = {entry["name"]: entry for entry in reviewed.get("reviewed_permissions", [])}
    found = []
    requested, declared = set(), set()

    for kind in ("uses-permission", "uses-permission-sdk-23"):
        for node in root_element.iter(kind):
            name = node.get(ANDROID + "name")
            requested.add(name)
            entry = allowed.get(name)
            if entry is None:
                found.append(f"Unreviewed permission requested: {name}")
            elif not entry.get("requested"):
                found.append(f"{name} is requested, reviewed as declared but not requested")

    for node in root_element.iter("permission"):
        name = node.get(ANDROID + "name")
        declared.add(name)
        entry = allowed.get(name)
        if entry is None:
            found.append(f"Unreviewed permission declared: {name}")
            continue
        level = node.get(ANDROID + "protectionLevel")
        if level != entry.get("protection_level"):
            found.append(f"Permission {name} is protectionLevel {level!r}, "
                         f"reviewed as {entry.get('protection_level')!r}")

    for name, entry in sorted(allowed.items()):
        if entry.get("requested") and name not in requested:
            found.append(f"Reviewed permission is no longer requested: {name}. "
                         "Remove it from the list rather than leaving it claimed.")
        if entry.get("declared") and name not in declared:
            found.append(f"Reviewed permission is no longer declared: {name}. "
                         "Remove it from the list rather than leaving it claimed.")
    return found


def filter_findings(kind, name, node, entry):
    """A guard is not the surface. An unguarded component is safe only for what it accepts."""
    if "filters" not in entry:
        return [f"Exported {kind} {name} has no reviewed intent filters; "
                "record what it accepts, not only how it is guarded"]
    for element in node.iter("intent-filter"):
        for a in element.iter("action"):
            if not a.get(ANDROID + "name"):
                return [f"Exported {kind} {name} has malformed intent filter: <action> missing android:name"]
        for c in element.iter("category"):
            if not c.get(ANDROID + "name"):
                return [f"Exported {kind} {name} has malformed intent filter: <category> missing android:name"]
    reviewed = sorted(
        ({"actions": sorted(f.get("actions", [])), "categories": sorted(f.get("categories", [])),
          "data": sorted(f.get("data", []))} for f in entry["filters"]),
        key=lambda item: (item["actions"], item["categories"], item["data"]))
    observed = observed_filters(node)
    if observed == reviewed:
        return []
    found = [f"Exported {kind} {name} accepts filters that differ from the reviewed set"]
    for item in observed:
        if item not in reviewed:
            found.append(f"  unreviewed: actions={item['actions']} "
                         f"categories={item['categories']} data={item['data']}")
    for item in reviewed:
        if item not in observed:
            found.append(f"  reviewed but absent: actions={item['actions']}")
    return found


DEVICE_TEST = "app/src/androidTest/java/com/goldenageretro/launcher/CapabilityObservationTest.kt"


def device_test_findings(root, reviewed):
    """INV-281: the device test that reads the INSTALLED app's permissions allows exactly the reviewed list. Found
    2026-09-29: INTERNET entered the list with ScreenScraper and the BBS added two more, but the device test's own set
    was never updated, so it failed on every run for two days while this check stayed green."""
    path = root / DEVICE_TEST
    if not path.exists():
        return [f"Device permission test missing: {DEVICE_TEST}"]
    source = path.read_text(encoding="utf-8")
    block = re.search(r"val approved = setOf\((.*?)\)\n", source, re.S)
    if block is None:
        return [f"{DEVICE_TEST}: no `val approved = setOf(...)` to compare"]
    named = set(re.findall(r'"([A-Za-z0-9_.]+)"', block.group(1)))
    named |= {"android.permission." + n for n in re.findall(r"android\.Manifest\.permission\.([A-Z0-9_]+)", block.group(1))}
    expected = {e["name"] for e in reviewed.get("reviewed_permissions", [])
                if not e["name"].endswith("DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")}
    found = [f"Reviewed permission missing from the device test's approved set: {n}" for n in sorted(expected - named)]
    found += [f"Device test approves a permission that is not reviewed: {n}" for n in sorted(named - expected)]
    return found


def rotation_findings(application):
    """Check both Compose hosts, including the non-exported companion display."""
    found = []
    for host in ("MainActivity", "CompanionActivity"):
        name = f"com.goldenageretro.launcher.{host}"
        nodes = [node for node in application.findall("activity") if node.get(ANDROID + "name") == name]
        if len(nodes) != 1:
            found.append(f"Screen rotation requires exactly one {name} in the merged release manifest")
            continue
        handled = set(nodes[0].get(ANDROID + "configChanges", "").split("|"))
        missing = sorted({"orientation", "screenSize"} - handled)
        if missing:
            found.append(f"{host} must handle screen rotation. Missing configChanges: {', '.join(missing)}")
    return found


def findings(root):
    """Returns (status, findings). BLOCKED when the artifact or the list is unavailable."""
    reviewed, problem = load(root)
    if problem:
        return "BLOCKED", [problem]
    source_found = device_test_findings(root, reviewed)
    if source_found:
        return "FAIL", source_found
    manifest = root / reviewed["merged_release_manifest"]
    if not manifest.exists():
        return "BLOCKED", [
            f"Merged release manifest not built: {reviewed['merged_release_manifest']}. "
            "Assemble the release variant first; the source manifest is not the shipping surface."]
    stale = staleness(root, manifest, reviewed=reviewed)
    if stale:
        return "BLOCKED", stale
    try:
        tree = ElementTree.parse(manifest)
    except ElementTree.ParseError as error:
        return "BLOCKED", [f"Unparseable merged manifest: {error}"]

    found = []
    # Permissions sit at the manifest root, not inside <application>.
    found.extend(permission_findings(tree.getroot(), reviewed))
    application = tree.getroot().find("application")
    if application is None:
        return "BLOCKED", ["Merged manifest has no <application>"]
    found.extend(rotation_findings(application))

    for name, expected in reviewed.get("required_application_attributes", {}).items():
        actual = application.get(name.replace("android:", ANDROID))
        if actual != expected:
            found.append(f"<application> {name} is {actual!r}, reviewed as {expected!r}")
    for name in reviewed.get("forbidden_application_attributes", []):
        if application.get(name.replace("android:", ANDROID)) is not None:
            found.append(f"<application> must not ship {name}")

    allowed = {entry["name"]: entry for entry in reviewed.get("exported", [])}
    seen = set()
    for kind in COMPONENTS:
        for node in application.iter(kind):
            if node.get(ANDROID + "exported") != "true":
                continue
            name = node.get(ANDROID + "name")
            seen.add(name)
            entry = allowed.get(name)
            if entry is None:
                found.append(f"Unreviewed exported {kind}: {name}")
                continue
            guard = node.get(ANDROID + "permission")
            expected = None if entry["guard"] == "none" else entry["guard"]
            if guard != expected:
                found.append(
                    f"Exported {kind} {name} is guarded by {guard!r}, reviewed as {expected!r}")
            if entry["kind"] != kind:
                found.append(f"{name} is a {kind}, reviewed as a {entry['kind']}")
            found.extend(filter_findings(kind, name, node, entry))

    for name in sorted(set(allowed) - seen):
        found.append(f"Reviewed exported component is no longer present: {name}. "
                     "Remove it from the list rather than leaving it claimed.")
    return ("PASS" if not found else "FAIL"), found


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--json", action="store_true", help="Emit the schema1 record")
    args = parser.parse_args(argv)
    status, found = findings(ROOT)

    if args.json:
        print(json.dumps({"schema": 1, "status": status, "findings": found,
                          "limits": "Configuration only; it cannot see runtime registration."}, indent=2))
    else:
        print(f"{status} — merged release manifest against {SURFACE}")
        for item in found:
            print(f"  {item}")
        print("\nLimits: configuration only. It compares a built artifact against a reviewed list "
              "and decides nothing about whether a reviewed guard is sufficient. Components "
              "registered at runtime are invisible to it.")
    return {"PASS": 0, "FAIL": 1, "BLOCKED": 3}[status]


if __name__ == "__main__":
    sys.exit(main())
