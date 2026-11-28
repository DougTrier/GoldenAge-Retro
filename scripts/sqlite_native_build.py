# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Build the pinned source-derived SQLite module, confined to its Gradle build directory.

Raw upstream inputs retain their own authorship/licences. Only reviewed Android-only modifiers
and failed-open handle closes are generated; no downloaded binary or personal material is used.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import subprocess

ROOT = Path(__file__).resolve().parents[1]
MODULE = ROOT / "core/sqlite"
UPSTREAM = MODULE / "upstream"
BUILD = MODULE / "build"
SOURCE_ID = "2026-07-24 19:02:57 bf7c7f30031888f4e796e429ab3978879485813aaca6f641c7b33e4e09459bcc"
SOURCE_SHA3 = "67f423e9ebbbdc473cbc4772c872ee6b89f31fde4ed0279a5c25d5f65c043a16"
NDK_VERSION = "30.0.16248370"
TARGETS = (("arm64-v8a", "aarch64-linux-android"), ("armeabi-v7a", "armv7a-linux-androideabi"),
           ("x86", "i686-linux-android"), ("x86_64", "x86_64-linux-android"))
FLAGS = (
    "-DHAVE_USLEEP=1", "-DSQLITE_DEFAULT_AUTOVACUUM=1", "-DSQLITE_DEFAULT_MEMSTATUS=0",
    "-DSQLITE_DEFAULT_WAL_SYNCHRONOUS=1", "-DSQLITE_ENABLE_COLUMN_METADATA", "-DSQLITE_ENABLE_FTS3",
    "-DSQLITE_ENABLE_FTS3_PARENTHESIS", "-DSQLITE_ENABLE_FTS4", "-DSQLITE_ENABLE_FTS5",
    "-DSQLITE_ENABLE_JSON1", "-DSQLITE_ENABLE_MATH_FUNCTIONS", "-DSQLITE_ENABLE_NORMALIZE",
    "-DSQLITE_ENABLE_RTREE", "-DSQLITE_ENABLE_STAT4", "-DSQLITE_HAVE_ISNAN", "-DSQLITE_OMIT_BUILTIN_TEST",
    "-DSQLITE_OMIT_DEPRECATED", "-DSQLITE_OMIT_PROGRESS_CALLBACK", "-DSQLITE_OMIT_SHARED_CACHE",
    "-DSQLITE_SECURE_DELETE", "-DSQLITE_TEMP_STORE=3", "-DSQLITE_THREADSAFE=2",
)
DRIVER_FILES = (
    "BundledSQLite.jvmAndAndroid.kt", "BundledSQLiteConnection.jvmAndAndroid.kt",
    "BundledSQLiteDriver.jvmAndAndroid.kt", "BundledSQLiteStatement.jvmAndAndroid.kt",
    "NativeLibraryLoader.android.kt", "BundledSQLite.kt", "FastNative.android.kt",
)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def owned_output(path):
    """Every write stays under this module's disposable Gradle output, including resolved symlinks."""
    path = Path(path).resolve()
    if not path.is_relative_to(BUILD.resolve()) or path == BUILD.resolve():
        raise ValueError("SQLITE_OUTPUT_OUTSIDE_MODULE_BUILD")
    path.mkdir(parents=True, exist_ok=True)
    return path


def pinned_sources(module=None):
    """Refuse changed/missing/extra public input before any generation or compiler invocation."""
    location = MODULE if module is None else Path(module)
    upstream = UPSTREAM if module is None else location / "upstream"
    with (location / "source-pins.json").open("rb") as stream:
        data = stream.read(64 * 1024 + 1)
    if len(data) > 64 * 1024:
        raise ValueError("SQLITE_PIN_MANIFEST_TOO_LARGE")
    pin = json.loads(data)
    expected = {"androidx/" + name for name in DRIVER_FILES}
    expected.update("androidx/" + name for name in ("sqlite_bindings.cpp", "LICENSE.txt", "rules.keep", "sqlite-bundled-android-2.7.1.pom"))
    expected.update("sqlite/" + name for name in ("sqlite3.c", "sqlite3.h", "sqlite3ext.h"))
    if (pin["component"] != ":core:sqlite" or pin["sqlite_version"] != "3.53.4"
            or pin["source_id"] != SOURCE_ID or pin["ndk"] != NDK_VERSION or pin["minimum_api"] != 30):
        raise ValueError("SQLITE_PIN_IDENTITY")
    found = set()
    for item in pin["files"]:
        if not item["path"].startswith("core/sqlite/upstream/"):
            raise ValueError("SQLITE_PIN_PATH")
        relative = item["path"].removeprefix("core/sqlite/upstream/")
        if relative not in expected or relative in found:
            raise ValueError("SQLITE_PIN_PATH")
        path = upstream / relative
        if path.is_symlink() or not path.resolve().is_relative_to(upstream.resolve()):
            raise ValueError("SQLITE_PIN_LINK")
        if path.stat().st_size > 16 * 1024 * 1024:
            raise ValueError("SQLITE_PUBLIC_SOURCE_BOUND")
        body = path.read_bytes().replace(b"\r\n", b"\n")
        if hashlib.sha256(body).hexdigest() != item["sha256"]:
            raise ValueError("SQLITE_PIN_MISMATCH " + relative)
        found.add(relative)
    if found != expected:
        raise ValueError("SQLITE_PIN_INCOMPLETE")
    source = (upstream / "sqlite/sqlite3.c").read_bytes().replace(b"\r\n", b"\n")
    if hashlib.sha3_256(source).hexdigest() != SOURCE_SHA3:
        raise ValueError("SQLITE_PUBLISHER_SOURCE_MISMATCH")
    return pin


def android_source(name, text):
    """Only mechanical platform modifiers/duplicate expect annotation are removed; APIs stay fixed."""
    if name == "BundledSQLite.kt":
        marker = "/** The flags constant that can be used with [BundledSQLiteDriver.open]. */"
        if text.count(marker) != 1:
            raise ValueError("SQLITE_ANDROID_CONSTANTS_MARKER")
        text = text.split(marker)[0]
    else:
        text = re.sub(r"\bactual (?=(?:annotation|class|object|typealias|override|val|fun)\b)", "", text)
    if re.search(r"\b(?:actual|expect)\s+(?:annotation|class|object|typealias|override|val|fun)\b", text):
        raise ValueError("SQLITE_ANDROID_ADAPTATION_INCOMPLETE")
    return text + "\n// Goldenage Retro Android-only adaptation: platform modifiers only; original authorship retained.\n"


def closed_failed_open(text):
    """Close native handles that cannot be returned to the caller; keep original exception behavior."""
    start = text.index("static jlong JNICALL nativeOpen(")
    end = text.index("static jboolean JNICALL nativeInTransaction(", start)
    block = text[start:end]
    needle = "        throwSQLiteException(env, rc, nullptr);\n        return 0;"
    if block.count(needle) != 3:
        raise ValueError("SQLITE_NATIVE_OPEN_ERROR_PATH_COUNT")
    replacement = "        throwSQLiteException(env, rc, nullptr);\n        sqlite3_close_v2(db);\n        return 0;"
    block = block.replace(needle, replacement)
    return text[:start] + block + text[end:] + "\n// Goldenage Retro modification: failed nativeOpen handles close on all three error exits.\n"


def prepared_sources(upstream=None):
    """Derive the exact reviewed source bytes independently of existing generated output."""
    expected = {}
    upstream = UPSTREAM if upstream is None else Path(upstream)
    for name in DRIVER_FILES:
        text = (upstream / "androidx" / name).read_text(encoding="utf-8")
        expected["kotlin/" + name] = android_source(name, text).encode("utf-8")
    raw = (upstream / "androidx/sqlite_bindings.cpp").read_text(encoding="utf-8")
    expected["jni/sqlite_bindings.cpp"] = closed_failed_open(raw).encode("utf-8")
    return expected


def prepare(output):
    pinned_sources()
    owned_output(output / "kotlin")
    owned_output(output / "jni")
    for name, body in prepared_sources().items():
        (output / name).write_bytes(body)


def verify_prepared():
    """Reject altered or additional generated compiler inputs before invoking the native toolchain."""
    directory = BUILD / "generated/sqlite-sources"
    expected = prepared_sources()
    found = {str(path.relative_to(directory)).replace("\\", "/")
             for path in directory.rglob("*") if path.is_file()}
    if found != set(expected):
        raise ValueError("SQLITE_GENERATED_SOURCE_MEMBERSHIP")
    for name, body in expected.items():
        path = directory / name
        if path.is_symlink() or not path.resolve().is_relative_to(directory.resolve()):
            raise ValueError("SQLITE_GENERATED_SOURCE_LINK")
        if path.read_bytes() != body:
            raise ValueError("SQLITE_GENERATED_SOURCE_MISMATCH " + name)
    return {name: hashlib.sha256(body).hexdigest() for name, body in expected.items()}


def toolchain(ndk):
    ndk = Path(ndk).resolve()
    properties = (ndk / "source.properties").read_text(encoding="utf-8")
    if "Pkg.Revision = " + NDK_VERSION not in properties.splitlines():
        raise ValueError("SQLITE_WRONG_NDK")
    host = "windows-x86_64" if os.name == "nt" else ("darwin-x86_64" if platform.system() == "Darwin" else "linux-x86_64")
    return ndk / "toolchains/llvm/prebuilt" / host / "bin"


def tool(binary, name):
    return binary / (name + (".exe" if os.name == "nt" else ""))


def invoke(argv, log, records):
    done = subprocess.run([str(x) for x in argv], capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=180)
    log.write_text(done.stdout + done.stderr, encoding="utf-8")
    records.append({"argv": [str(x) for x in argv], "exit": done.returncode, "log": str(log), "log_sha256": digest(log)})
    if done.returncode != 0:
        raise RuntimeError("SQLITE_COMPILER_EXIT " + str(done.returncode) + " " + log.name)
    return done.stdout


def validate_elf(headers):
    values = re.findall(r"^\s*LOAD\s+.*\s(0x[0-9a-fA-F]+)\s*$", headers, re.M)
    if not values or any(int(value, 16) < 16384 for value in values):
        raise ValueError("SQLITE_ELF_ALIGNMENT")
    if "libc++" in headers or ".debug_" in headers or re.search(r"\s\.symtab\s", headers):
        raise ValueError("SQLITE_UNREVIEWED_RUNTIME_OR_SYMBOLS")
    return values


def compile_abi(binary, output, abi, triple, records):
    objects = owned_output(BUILD / "sqlite-objects" / abi)
    published = owned_output(output / abi)
    target = "--target=" + triple + "30"
    source = UPSTREAM / "sqlite"
    native = BUILD / "generated/sqlite-sources/jni/sqlite_bindings.cpp"
    invoke([tool(binary, "clang"), target, "-Oz", "-fPIC", *FLAGS, "-c", source / "sqlite3.c", "-o", objects / "sqlite3.o"], objects / "sqlite.log", records)
    invoke([tool(binary, "clang++"), target, "-Oz", "-fPIC", "-I", source, "-c", native, "-o", objects / "jni.o"], objects / "jni.log", records)
    full = objects / "libsqliteJni.so"
    invoke([tool(binary, "clang++"), target, "-shared", "-nostdlib++", "-Wl,-z,max-page-size=16384", "-Wl,-z,common-page-size=16384", "-Wl,-soname,libsqliteJni.so", objects / "sqlite3.o", objects / "jni.o", "-latomic", "-lm", "-ldl", "-o", full], objects / "link.log", records)
    library = published / "libsqliteJni.so"
    invoke([tool(binary, "llvm-strip"), "--strip-unneeded", full, "-o", library], objects / "strip.log", records)
    headers = invoke([tool(binary, "llvm-readelf"), "-l", "-d", "-S", library], objects / "elf.log", records)
    return {"abi": abi, "minimum_api": 30, "library_sha256": digest(library), "bytes": library.stat().st_size,
            "unstripped_sha256": digest(full), "load_alignment": validate_elf(headers)}


def build(output, ndk):
    pin = pinned_sources()
    generated = verify_prepared()
    binary = toolchain(ndk)
    records = []
    result = {"schema": 1, "status": "ERROR", "component": ":core:sqlite", "source_pins_sha256": digest(MODULE / "source-pins.json"),
              "build_script_sha256": digest(Path(__file__)),
              "source_id": pin["source_id"], "generated_sources": generated,
              "flags": list(FLAGS), "commands": records, "libraries": []}
    try:
        invoke([tool(binary, "clang"), "--version"], output / "compiler-version.log", records)
        result["compiler_sha256"] = digest(tool(binary, "clang"))
        for abi, triple in TARGETS:
            result["libraries"].append(compile_abi(binary, output, abi, triple, records))
        result["status"] = "PASS_PINNED_FOUR_ABI_NATIVE_BUILD"
    except Exception as error:
        result["error"] = str(error)
        raise
    finally:
        (output / "native-build.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")


def build_test_observer(output, ndk):
    """Link a test-only observer against the independently hashed production engine, never a second copy."""
    pinned_sources()
    generated = verify_prepared()
    binary = toolchain(ndk)
    native = BUILD / "generated/sqlite-jni"
    report = json.loads((native / "native-build.json").read_text(encoding="utf-8"))
    if (report["status"] != "PASS_PINNED_FOUR_ABI_NATIVE_BUILD"
            or report["source_pins_sha256"] != digest(MODULE / "source-pins.json")
            or report["generated_sources"] != generated or report["flags"] != list(FLAGS)):
        raise ValueError("SQLITE_OBSERVER_ENGINE_BINDING")
    source = MODULE / "src/androidTest/cpp/allocation_observer.cpp"
    records = []
    for (abi, triple), library in zip(TARGETS, report["libraries"], strict=True):
        if library["abi"] != abi or digest(native / abi / "libsqliteJni.so") != library["library_sha256"]:
            raise ValueError("SQLITE_OBSERVER_ENGINE_PAYLOAD")
        directory = owned_output(output / abi)
        invoke([tool(binary, "clang++"), "--target=" + triple + "30", "-Oz", "-fPIC", "-shared",
                "-nostdlib++", "-Wl,-z,max-page-size=16384", "-Wl,-z,common-page-size=16384",
                "-Wl,-z,defs", "-I", UPSTREAM / "sqlite", source, "-L", native / abi, "-lsqliteJni",
                "-o", directory / "libsqliteAllocationTest.so"], directory / "link.log", records)
    result = {"status": "PASS_SAME_ENGINE_TEST_OBSERVER_BUILD", "source_sha256": digest(source),
              "engine_report_sha256": digest(native / "native-build.json"), "commands": records}
    (output / "observer-build.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("prepare", "build", "test-observer"))
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--ndk", type=Path)
    args = parser.parse_args(argv)
    output = owned_output(args.output)
    if args.mode == "prepare":
        prepare(output)
    else:
        if args.ndk is None:
            parser.error("build requires --ndk")
        if args.mode == "build":
            build(output, args.ndk)
        else:
            build_test_observer(output, args.ndk)
    print("PASS — SQLite " + args.mode + " source-derived output")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
