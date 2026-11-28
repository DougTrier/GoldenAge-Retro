# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0
"""Materialize a source-bound Android genre package; never overwrite damaged outputs."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import sys
import tempfile

from genre_strings import compile_catalog, require


def materialize(catalog, reviews, compiler, output):
    """Gradle owns a content-addressed directory; existing bytes must match fresh generation."""
    require(Path(compiler).resolve() == Path(compile_catalog.__code__.co_filename).resolve(),
            'Compiler identity must bind the executed source')
    paths = [Path(catalog), Path(reviews), Path(compiler), Path(__file__)]
    identity = hashlib.sha256(b''.join(hashlib.sha256(p.read_bytes()).digest() for p in paths)).hexdigest()
    output = Path(output)
    require(output.name == identity, 'Output must use exact source identity')
    # Gradle creates its declared output directory before Exec. Publish a fresh child inside
    # that empty container; never remove/replace a prior publication to accommodate Gradle.
    require(not output.is_symlink(), 'Linked generated container')
    if output.exists():
        require(output.is_dir() and all(p.name == 'published' for p in output.iterdir()), 'Foreign generated container')
    output = output / 'published'
    output.parent.mkdir(parents=True, exist_ok=True)
    stage = Path(tempfile.mkdtemp(prefix='.genre-android-', dir=output.parent))
    try:
        package = stage / 'package'
        manifest = compile_catalog(catalog, reviews, package)
        (stage / 'assets').mkdir()
        (stage / 'res' / 'values').mkdir(parents=True)
        java = stage / 'java' / 'com' / 'goldenageretro' / 'launcher'
        java.mkdir(parents=True)
        shutil.move(package / 'genre-strings.sqlite', stage / 'assets' / 'genre-strings.sqlite')
        shutil.move(package / 'genre-strings.xml', stage / 'res' / 'values' / 'genre-strings.xml')
        # Generated, build-bound hash is independent of the writable private cache copy.
        locales = ', '.join(json.dumps(tag) for tag in manifest['advertised_languages'])
        source_hashes = ''.join(f'    values.put({json.dumps(key)}, {json.dumps(value)});\n'
                                for key, value in sorted(manifest['english'].items()))
        (java / 'GenreStringIdentity.java').write_text(
            '// Generated from reviewed catalogs. Do not edit.\n'
            'package com.goldenageretro.launcher;\n'
            'final class GenreStringIdentity {\n'
            f'  static final String SHA256 = "{manifest["database_sha256"]}";\n'
            '  static final java.util.Set<String> LANGUAGES = java.util.Collections.unmodifiableSet(\n'
            f'      new java.util.LinkedHashSet<>(java.util.Arrays.asList({locales})));\n'
            '  static final java.util.Map<String,String> ENGLISH_SHA256;\n'
            '  static {\n'
            '    java.util.Map<String,String> values = new java.util.LinkedHashMap<>();\n'
            + source_hashes +
            '    ENGLISH_SHA256 = java.util.Collections.unmodifiableMap(values);\n'
            '  }\n'
            '  private GenreStringIdentity() {}\n}\n', encoding='utf-8')
        (stage / 'source.json').write_text(json.dumps(dict(source_sha256=identity, **manifest),
                                                    sort_keys=True, indent=2)+'\n', encoding='utf-8')
        shutil.rmtree(package)  # Only this adapter's freshly generated compiler stage.
        expected = {p.relative_to(stage).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()
                    for p in stage.rglob('*') if p.is_file()}
        if output.exists():
            require(not output.is_symlink() and output.is_dir(), 'Foreign generated output')
            actual = {}
            for p in output.rglob('*'):
                require(not p.is_symlink(), 'Linked generated output')
                if p.is_file():
                    require(p.stat().st_size <= 1024 * 1024, 'Oversized generated output')
                    actual[p.relative_to(output).as_posix()] = hashlib.sha256(p.read_bytes()).hexdigest()
            require(actual == expected, 'Changed generated output retained; clean owned build output explicitly')
        else:
            os.rename(stage, output)
        return dict(source_sha256=identity, files=expected)
    finally:
        if stage.exists():
            primary = sys.exc_info()[1]
            try:
                require(not stage.is_symlink() and stage.resolve().parent == output.parent.resolve(),
                        'Changed staging ownership')
                shutil.rmtree(stage)
            except Exception as cleanup:
                if primary is None:
                    raise
                primary.add_note('Owned Android stage cleanup failed: '+type(cleanup).__name__)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('catalog', 'reviews', 'compiler', 'output'):
        parser.add_argument('--'+name, type=Path, required=True)
    args = parser.parse_args()
    print(json.dumps(materialize(args.catalog, args.reviews, args.compiler, args.output), sort_keys=True))


if __name__ == '__main__':
    main()
