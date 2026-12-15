# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Build the first-party GoldenAge Vinyl Engine native library, confined to its Gradle build directory.

Every compiled byte comes from this repository's own Apache-2.0 sources under core/vinyl/src/main/cpp
and the pinned NDK. The only runtime libraries are the platform's own libaaudio, libm, libdl and libc;
no C++ runtime, third-party source or downloaded binary is linked.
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
MODULE = ROOT / "core/vinyl"
SOURCE = MODULE / "src/main/cpp"
BUILD = MODULE / "build"
COMPONENT = ":core:vinyl"
LIBRARY = "libvinylJni.so"
NDK_VERSION = "30.0.16248370"
MINIMUM_API = 30
TARGETS = (("arm64-v8a", "aarch64-linux-android"), ("armeabi-v7a", "armv7a-linux-androideabi"),
           ("x86", "i686-linux-android"), ("x86_64", "x86_64-linux-android"))
UNITS = ("vinyl_engine.cpp", "vinyl_jni.cpp")
HEADERS = ("vinyl_engine.h",)
FLAGS = (
    "-std=c++17", "-O2", "-fPIC", "-fno-exceptions", "-fno-rtti", "-fno-threadsafe-statics",
    "-fvisibility=hidden", "-ffp-contract=off", "-fno-fast-math", "-Wall", "-Wextra", "-Werror",
)
LINK = (
    "-shared", "-nostdlib++", "-Wl,-z,max-page-size=16384", "-Wl,-z,common-page-size=16384",
    "-Wl,-z,defs", "-Wl,--build-id=none", "-Wl,-soname," + LIBRARY,
)
LIBRARIES = ("-laaudio", "-latomic", "-lm", "-ldl")
ALLOWED_NEEDED = {"libaaudio.so", "libm.so", "libdl.so", "libc.so"}
PASS = "PASS_PINNED_FOUR_ABI_NATIVE_BUILD"


def digest(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def source_hashes(module=None):
    """Line-ending-normalised identity of exactly the reviewed inputs; an extra or missing file is refused."""
    directory = SOURCE if module is None else Path(module) / "src/main/cpp"
    expected = set(UNITS) | set(HEADERS)
    found = {path.name for path in directory.iterdir()}
    if found != expected:
        raise ValueError("VINYL_SOURCE_MEMBERSHIP")
    hashes = {}
    for name in sorted(expected):
        path = directory / name
        if path.is_symlink() or not path.resolve().is_relative_to(directory.resolve()):
            raise ValueError("VINYL_SOURCE_LINK")
        if path.stat().st_size > 1024 * 1024:
            raise ValueError("VINYL_SOURCE_BOUND")
        hashes[name] = hashlib.sha256(path.read_bytes().replace(b"\r\n", b"\n")).hexdigest()
    return hashes


def script_hash(path=None):
    """This script's identity, independent of the checkout's line endings."""
    body = Path(__file__ if path is None else path).read_bytes().replace(b"\r\n", b"\n")
    return hashlib.sha256(body).hexdigest()


def owned_output(path):
    """Every write stays under this module's disposable Gradle output, including resolved symlinks."""
    path = Path(path).resolve()
    if not path.is_relative_to(BUILD.resolve()) or path == BUILD.resolve():
        raise ValueError("VINYL_OUTPUT_OUTSIDE_MODULE_BUILD")
    path.mkdir(parents=True, exist_ok=True)
    return path


def toolchain(ndk):
    ndk = Path(ndk).resolve()
    properties = (ndk / "source.properties").read_text(encoding="utf-8")
    if "Pkg.Revision = " + NDK_VERSION not in properties.splitlines():
        raise ValueError("VINYL_WRONG_NDK")
    host = "windows-x86_64" if os.name == "nt" else ("darwin-x86_64" if platform.system() == "Darwin" else "linux-x86_64")
    return ndk / "toolchains/llvm/prebuilt" / host / "bin"


def tool(binary, name):
    return binary / (name + (".exe" if os.name == "nt" else ""))


def invoke(argv, log, records):
    done = subprocess.run([str(x) for x in argv], capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=180)
    log.write_text(done.stdout + done.stderr, encoding="utf-8")
    records.append({"argv": [Path(str(x)).name if Path(str(x)).is_absolute() else str(x) for x in argv],
                    "exit": done.returncode, "log": log.name})
    if done.returncode != 0:
        raise RuntimeError("VINYL_COMPILER_EXIT " + str(done.returncode) + " " + log.name)
    return done.stdout


def validate_elf(headers):
    """16 KiB load alignment, no C++ runtime, no symbol table or debug data, platform libraries only."""
    values = re.findall(r"^\s*LOAD\s+.*\s(0x[0-9a-fA-F]+)\s*$", headers, re.M)
    if not values or any(int(value, 16) < 16384 for value in values):
        raise ValueError("VINYL_ELF_ALIGNMENT")
    if "libc++" in headers or ".debug_" in headers or re.search(r"\s\.symtab\s", headers):
        raise ValueError("VINYL_UNREVIEWED_RUNTIME_OR_SYMBOLS")
    needed = set(re.findall(r"\(NEEDED\)\s+Shared library: \[([^\]]+)\]", headers))
    if not needed or not needed <= ALLOWED_NEEDED:
        raise ValueError("VINYL_UNREVIEWED_NEEDED_LIBRARY")
    return values


def compile_abi(binary, output, abi, triple, records):
    objects = owned_output(BUILD / "vinyl-objects" / abi)
    published = owned_output(output / abi)
    target = "--target=" + triple + str(MINIMUM_API)
    compiled = []
    for unit in UNITS:
        item = objects / (Path(unit).stem + ".o")
        invoke([tool(binary, "clang++"), target, *FLAGS, "-I", SOURCE, "-c", SOURCE / unit, "-o", item],
               objects / (Path(unit).stem + ".log"), records)
        compiled.append(item)
    full = objects / LIBRARY
    invoke([tool(binary, "clang++"), target, *LINK, *compiled, *LIBRARIES, "-o", full], objects / "link.log", records)
    library = published / LIBRARY
    invoke([tool(binary, "llvm-strip"), "--strip-unneeded", full, "-o", library], objects / "strip.log", records)
    headers = invoke([tool(binary, "llvm-readelf"), "-l", "-d", "-S", library], objects / "elf.log", records)
    return {"abi": abi, "minimum_api": MINIMUM_API, "library_sha256": digest(library), "bytes": library.stat().st_size,
            "load_alignment": validate_elf(headers)}


def build(output, ndk):
    binary = toolchain(ndk)
    records = []
    result = {"schema": 1, "status": "ERROR", "component": COMPONENT, "ndk": NDK_VERSION,
              "sources": source_hashes(), "build_script_sha256": script_hash(),
              "flags": list(FLAGS), "link": list(LINK), "libraries_linked": list(LIBRARIES),
              "commands": records, "libraries": []}
    try:
        invoke([tool(binary, "clang"), "--version"], output / "compiler-version.log", records)
        result["compiler_sha256"] = digest(tool(binary, "clang"))
        for abi, triple in TARGETS:
            result["libraries"].append(compile_abi(binary, output, abi, triple, records))
        result["status"] = PASS
    except Exception as error:
        result["error"] = str(error)
        raise
    finally:
        (output / "native-build.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("build",))
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--ndk", type=Path, required=True)
    args = parser.parse_args(argv)
    build(owned_output(args.output), args.ndk)
    print("PASS — GoldenAge Vinyl Engine native build")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
