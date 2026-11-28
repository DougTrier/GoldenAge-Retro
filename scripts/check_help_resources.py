# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Class A: bounded offline validation of the two bundled Help catalogue inputs.

No network, repairs, downloads or editorial/compatibility approval. The app's existing
preBuild gate invokes this before copying exactly these two files into generated assets.
"""
import argparse
from datetime import date
import json
from pathlib import Path
import re
from urllib.parse import unquote, urlsplit

MAX_BYTES = 262144
MAX_RESOURCES = 128
ID = re.compile(r"[a-z][a-z0-9_-]{0,79}\Z")
TAG = re.compile(r"[a-z0-9][a-z0-9_-]{0,79}\Z")
RESOURCE_KEYS = {"id", "title", "description", "category", "related_categories", "resource_type", "provider", "url",
                 "device_tags", "system_tags", "skill_level", "source_type", "last_verified", "last_checked",
                 "review_interval_days", "status", "notes", "user_note"}


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "duplicate JSON key")
        result[key] = value
    return result


def read(root, name, limit):
    path = root / "docs/help-resources" / name
    require(not path.is_symlink() and not path.parent.is_symlink() and path.resolve().is_relative_to(root.resolve()),
            "catalogue input must be a regular workspace file")
    with path.open("rb") as stream:
        raw = stream.read(limit + 1)
    require(len(raw) <= limit, "catalogue input exceeds byte limit")
    result = json.loads(raw.decode("utf-8", errors="strict"), object_pairs_hook=unique_object,
                        parse_constant=lambda _: require(False, "non-finite JSON number"))
    stack = [(result, 0)]
    nodes = 0
    while stack:
        item, depth = stack.pop()
        nodes += 1
        require(depth <= 8 and nodes <= 8192, "catalogue tree exceeds bounds")
        if type(item) is dict:
            require(len(item) <= 32 and all(len(key) <= 80 for key in item), "JSON object exceeds bounds")
            stack.extend((value, depth + 1) for value in item.values())
        elif type(item) is list:
            require(len(item) <= MAX_RESOURCES, "JSON array exceeds bounds")
            stack.extend((value, depth + 1) for value in item)
    return result


def text(value, maximum, blank=False):
    require(type(value) is str, "expected text")
    require(len(value.encode("utf-16-le", errors="strict")) // 2 <= maximum and (blank or value.strip()),
            "text outside bounds")
    require(not any(ord(char) < 32 or 127 <= ord(char) <= 159 for char in value), "control character in text")
    return value


def strings(value, count, maximum, token=False):
    require(type(value) is list and len(value) <= count, "invalid text array")
    for item in value:
        text(item, maximum)
        require(not token or TAG.fullmatch(item), "invalid stable tag")
    require(len(value) == len(set(value)), "duplicate array value")
    return value


def integer(value, minimum, maximum):
    require(type(value) is int and minimum <= value <= maximum, "integer outside bounds")


def host(value):
    require(value == value.lower() and "." in value, "invalid approved host")
    for part in value.split("."):
        require(re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?", part), "invalid approved host")


def address(value, approved):
    text(value, 2048)
    require(all(32 < ord(char) < 127 and char != "\\" for char in value), "URL must be printable ASCII")
    require(not any(char in value for char in '<>"{}|^`'), "invalid URI character")
    require(not re.search(r"%(?![0-9a-fA-F]{2})", value), "malformed URL escape")
    parsed = urlsplit(value)
    require("[" not in parsed.path and "]" not in parsed.path, "invalid URI path character")
    require(parsed.scheme.lower() == "https" and parsed.hostname in approved and parsed.username is None and
            parsed.password is None and not parsed.fragment and "#" not in value and parsed.port in (None, 443),
            "unapproved URL destination")
    layer = value
    while True:
        require("obtainium:" not in layer.lower(), "nested action is not a resource")
        decoded = unquote(layer, encoding="latin-1")
        if decoded == layer:
            return
        layer = decoded


def review_date(value):
    if value is not None:
        require(type(value) is str and re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}", value), "invalid review date")
        date.fromisoformat(value)


def resource(row, categories, approved):
    require(type(row) is dict and row.keys() == RESOURCE_KEYS, "unexpected resource fields")
    require(ID.fullmatch(text(row["id"], 80)), "invalid resource ID")
    text(row["title"], 256)
    text(row["description"], 512)
    text(row["provider"], 128)
    text(row["notes"], 2048, blank=True)
    text(row["user_note"], 512, blank=True)
    require(row["category"] in categories, "unknown category")
    related = strings(row["related_categories"], 32, 80)
    require(all(item in categories and item != row["category"] for item in related), "unknown related category")
    strings(row["device_tags"], 16, 80, token=True)
    strings(row["system_tags"], 16, 80, token=True)
    require(row["resource_type"] in {"written_guide", "video", "official_documentation", "community", "pdf"}, "unknown type")
    require(row["source_type"] in {"official", "independent", "community"}, "unknown source kind")
    require(row["skill_level"] in {"beginner", "intermediate", "advanced"}, "unknown skill level")
    require(row["status"] in {"active", "review", "retired"}, "unknown status")
    require(type(row["review_interval_days"]) is int and row["review_interval_days"] in (90, 180), "invalid review interval")
    review_date(row["last_verified"])
    review_date(row["last_checked"])
    require(row["status"] != "active" or row["last_verified"] is not None, "active resource lacks verification date")
    address(row["url"], approved)


def validate(catalog, category_file):
    require(type(category_file) is dict and category_file.keys() == {"schema", "categories", "devices"}, "invalid category file")
    integer(category_file["schema"], 1, 1)
    categories = category_file["categories"]
    require(type(categories) is list and 1 <= len(categories) <= 32, "invalid category count")
    for row in categories:
        require(type(row) is dict and row.keys() == {"id", "title", "description", "order"}, "invalid category")
        require(ID.fullmatch(text(row["id"], 80)), "invalid category ID")
        text(row["title"], 256)
        text(row["description"], 512)
        integer(row["order"], 1, 32)
    ids = {row["id"] for row in categories}
    require(len(ids) == len(categories) and len({row["order"] for row in categories}) == len(categories), "duplicate category")
    devices = category_file["devices"]
    require(type(devices) is list and len(devices) <= 64, "invalid device labels")
    for row in devices:
        require(type(row) is dict and row.keys() == {"id", "title", "group"}, "invalid device label")
        require(ID.fullmatch(text(row["id"], 80)), "invalid device tag")
        text(row["title"], 256)
        require(row["group"] in {"testbed", "phone-tv", "more"}, "invalid device group")
    device_ids = {row["id"] for row in devices}
    require(len(device_ids) == len(devices), "duplicate device label")
    require(type(catalog) is dict and catalog.keys() == {"schema", "revision", "approved_hosts", "resources"}, "invalid catalogue")
    integer(catalog["schema"], 1, 1)
    integer(catalog["revision"], 1, 2147483647)
    approved = strings(catalog["approved_hosts"], 64, 253)
    require(approved, "no approved hosts")
    for item in approved:
        host(item)
    resources = catalog["resources"]
    require(type(resources) is list and 1 <= len(resources) <= MAX_RESOURCES, "invalid resource count")
    for row in resources:
        resource(row, ids, approved)
        require(all(tag in device_ids or tag == "android" for tag in row["device_tags"]), "device tag lacks a display label")
    require(len({row["id"] for row in resources}) == len(resources), "duplicate resource ID")
    require(len({row["url"] for row in resources}) == len(resources), "duplicate resource URL")
    return len(categories), len(resources)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    args = parser.parse_args(argv)
    try:
        counts = validate(read(args.root, "catalog.json", MAX_BYTES), read(args.root, "categories.json", 16384))
    except (ValueError, UnicodeError, TypeError, KeyError, RecursionError) as error:
        print("FAIL Help catalogue: " + str(error))
        return 1
    except OSError as error:
        print("ERROR Help catalogue: " + type(error).__name__)
        return 2
    print(f"PASS Help catalogue: {counts[0]} categories, {counts[1]} resources; offline schema only, no viewer/network approval")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
