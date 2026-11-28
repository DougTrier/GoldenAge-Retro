# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0
"""Compile the reviewed version1 genre catalog; never approve or package a draft."""
import argparse
from contextlib import closing
import hashlib
import json
import os
from pathlib import Path
import shutil
import sqlite3
import sys
import tempfile
import xml.etree.ElementTree as ET

APPLICATION_ID = 1195463507
INPUT_LIMIT = 512 * 1024
PACK_LIMIT = 1024 * 1024
LOCALES = frozenset(('en', 'ja', 'zh-Hans', 'zh-Hant', 'es'))
IDS = frozenset(('action beat-em-up hack-and-slash adventure point-and-click action-adventure visual-novel '
                'fighting platform shooter shoot-em-up first-person-shooter light-gun run-and-gun racing '
                'kart-racing sports football american-football basketball baseball golf tennis hockey wrestling '
                'boxing skating role-playing action-rpg tactical-rpg dungeon-crawler strategy real-time-strategy '
                'turn-based-strategy puzzle simulation flight life-sim music pinball board-card casino party '
                'educational compilation').split())
PARENTS = {child: parent for parent, children in {
    'action': 'beat-em-up hack-and-slash', 'adventure': 'point-and-click action-adventure visual-novel',
    'shooter': 'shoot-em-up first-person-shooter light-gun run-and-gun', 'racing': 'kart-racing',
    'sports': 'football american-football basketball baseball golf tennis hockey wrestling boxing skating',
    'role-playing': 'action-rpg tactical-rpg dungeon-crawler', 'strategy': 'real-time-strategy turn-based-strategy',
    'simulation': 'flight life-sim', 'board-card': 'casino',
}.items() for child in children.split()}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(text):
    return hashlib.sha256(text.encode('utf-8')).hexdigest()


def read_json(path):
    """Bound actual input bytes, rejecting duplicate JSON fields before interpretation."""
    def unique(pairs):
        result = {}
        for key, value in pairs:
            require(key not in result, 'Duplicate JSON field')
            result[key] = value
        return result
    with Path(path).open('rb') as stream:
        data = stream.read(INPUT_LIMIT + 1)
    require(len(data) <= INPUT_LIMIT, 'Input exceeds512KiB')
    return json.loads(data.decode('utf-8'), object_pairs_hook=unique)


def label(text):
    require(type(text) is str and bool(text.strip()), 'Empty or nontext label')
    require(len(text.encode('utf-8')) <= 1024, 'Label exceeds1024 UTF-8 bytes')
    require(not any(ord(c) < 32 or 127 <= ord(c) <= 159 for c in text), 'Control character in label')
    require('%' not in text and '\\' not in text, 'Format or escape character in noun label')
    return text


def rows(catalog, reviews):
    """Exact content/review hashes, not the presence of a locale, authorize shipping a row."""
    for data in (catalog, reviews):
        require(type(data) is dict and type(data.get('format')) is int and data['format'] == 1,
                'Unsupported input format')
    require(set(catalog) == {'copyright', 'license', 'format', 'catalog_version', 'advertised_languages',
                            'entries', 'translations'}, 'Unknown/missing catalog field')
    require(set(reviews) == {'copyright', 'license', 'format', 'approved'}, 'Unknown/missing review field')
    require(type(catalog.get('catalog_version')) is int and catalog['catalog_version'] == 1,
            'Unsupported genre catalog')
    entries = catalog.get('entries')
    require(type(entries) is list and len(entries) == 45, 'Exactly45 catalog entries required')
    english = {}
    identities = set()
    for entry in entries:
        require(type(entry) is dict and set(entry) == {'id', 'key', 'parent', 'english'}, 'Malformed catalog row')
        identity, key = entry['id'], entry['key']
        require(type(identity) is str and identity in IDS and identity not in identities, 'Unknown/duplicate genre ID')
        require(key == 'genre_label_' + identity.replace('-', '_') and key not in english, 'Wrong/duplicate key')
        require(entry['parent'] == PARENTS.get(identity), 'Changed canonical genre parent')
        identities.add(identity)
        english[key] = label(entry['english'])
    require(identities == IDS, 'Missing canonical genre')
    texts = {(key, 'en'): text for key, text in english.items()}
    drafts = catalog.get('translations', [])
    require(type(drafts) is list and len(drafts) <= 180, 'Malformed/oversized translation list')
    for entry in drafts:
        require(type(entry) is dict and set(entry) == {'key', 'locale', 'text'}, 'Malformed translation row')
        key, locale = entry['key'], entry['locale']
        require(type(key) is str and key in english, 'Foreign translation key')
        require(type(locale) is str and locale in LOCALES and locale != 'en', 'Unknown translation locale')
        require((key, locale) not in texts, 'Duplicate translation')
        texts[key, locale] = label(entry['text'])
    approved = reviews.get('approved')
    require(type(approved) is list and 45 <= len(approved) <= 225, 'Malformed review inventory')
    result = {}
    for record in approved:
        fields = {'key', 'locale', 'source_sha', 'text_sha', 'reviewer', 'evidence'}
        require(type(record) is dict and set(record) == fields, 'Malformed review record')
        require(type(record['key']) is str and type(record['locale']) is str, 'Malformed review identity')
        pair = (record['key'], record['locale'])
        require(pair in texts and pair not in result, 'Foreign or duplicate review')
        require(all(type(record[n]) is str and 0 < len(record[n]) <= 256 for n in ('reviewer', 'evidence')),
                'Missing review provenance')
        text = texts[pair]
        require(record['source_sha'] == digest(english[pair[0]]) and record['text_sha'] == digest(text),
                'Stale source/text approval')
        result[pair] = (pair[0], pair[1], text, record['source_sha'], record['text_sha'], 'approved')
    advertised = catalog.get('advertised_languages')
    require(type(advertised) is list and advertised and len(advertised) <= 5
            and all(type(tag) is str and tag in LOCALES for tag in advertised)
            and len(advertised) == len(set(advertised)) and 'en' in advertised,
            'Invalid advertised languages')
    for locale in advertised:
        require(all((key, locale) in result for key in english), 'Incomplete advertised language')
    return [result[pair] for pair in sorted(result)], english


def compile_catalog(catalog_path, review_path, output):
    """Publish a fresh complete directory only; refusal never replaces an existing artifact."""
    catalog, reviews = read_json(catalog_path), read_json(review_path)
    approved, english = rows(catalog, reviews)
    output = Path(output)
    require(not output.exists(), 'Output already exists; retained unchanged')
    output.parent.mkdir(parents=True, exist_ok=True)
    stage = Path(tempfile.mkdtemp(prefix='.genre-strings-', dir=output.parent))
    try:
        database = stage / 'genre-strings.sqlite'
        with closing(sqlite3.connect(database)) as connection:
            connection.executescript(f'''PRAGMA page_size=4096; PRAGMA journal_mode=DELETE;
                PRAGMA application_id={APPLICATION_ID}; PRAGMA user_version=1;
                CREATE TABLE metadata(format INTEGER NOT NULL, catalog INTEGER NOT NULL);
                INSERT INTO metadata VALUES(1,1);
                CREATE TABLE strings(key TEXT NOT NULL, locale TEXT NOT NULL, text TEXT NOT NULL,
                source_sha TEXT NOT NULL, text_sha TEXT NOT NULL, review_state TEXT NOT NULL,
                PRIMARY KEY(key,locale)) WITHOUT ROWID;''')
            connection.executemany('INSERT INTO strings VALUES(?,?,?,?,?,?)', approved)
            connection.commit()
            require(connection.execute('PRAGMA integrity_check').fetchall() == [('ok',)], 'Invalid generated database')
            require(connection.execute('SELECT COUNT(*) FROM strings').fetchone()[0] == len(approved), 'Lost string rows')
        require(database.stat().st_size <= PACK_LIMIT, 'Database exceeds1MiB')
        resources = ET.Element('resources')
        for key, text in sorted(english.items()):
            # Android's apostrophe escape is source syntax only; SQLite retains literal visible text.
            ET.SubElement(resources, 'string', name=key).text = text.replace("'", "\\'")
        ET.indent(resources)
        (stage / 'genre-strings.xml').write_bytes(ET.tostring(resources, encoding='utf-8', xml_declaration=True))
        manifest = dict(format=1, catalog=1, rows=len(approved), database_sha256=hashlib.sha256(database.read_bytes()).hexdigest(),
                        english={key: digest(text) for key, text in sorted(english.items())},
                        advertised_languages=catalog['advertised_languages'])
        (stage / 'manifest.json').write_text(json.dumps(manifest, sort_keys=True, indent=2)+'\n', encoding='utf-8')
        require(not output.exists(), 'Output appeared during generation; retained unchanged')
        os.rename(stage, output)
        return manifest
    finally:
        if stage.exists():
            primary = sys.exc_info()[1]
            try:
                require(not stage.is_symlink() and stage.resolve().parent == output.parent.resolve()
                        and stage.name.startswith('.genre-strings-'), 'Changed staging ownership; preserve')
                shutil.rmtree(stage)
            except Exception as cleanup:
                if primary is None:
                    raise
                primary.add_note('Owned staging cleanup failed: ' + type(cleanup).__name__)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--catalog', type=Path, required=True)
    parser.add_argument('--reviews', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    result = compile_catalog(args.catalog, args.reviews, args.output)
    print(json.dumps(dict(status='GENRE_PACKAGE_COMPILED_NOT_RUNTIME_QUALIFICATION', **result), sort_keys=True))


if __name__ == '__main__':
    main()
