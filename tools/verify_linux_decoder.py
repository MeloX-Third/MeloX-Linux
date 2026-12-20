#!/usr/bin/env python3
"""Verify the Linux desktop audio dependency before and after jpackage (no network)."""
import argparse
import hashlib
import json
import re
import struct
import sys
import zipfile
from pathlib import Path

PREFIX = "decoder/"
RESOURCE = PREFIX + "ffmpeg"
MANIFEST = PREFIX + "manifest.json"

def spec(doc):
    row = doc["ffmpeg"]
    if (row.get("magic") != "ELF" or type(row.get("size")) is not int or row["size"] < 64
            or not re.fullmatch(r"[0-9a-f]{64}", str(row.get("sha256", "")))):
        raise ValueError("invalid ffmpeg entry in decoder/manifest.json")
    return row["size"], row["sha256"]

def verify_stream(fp, expected, label):
    first = fp.read(64)
    if first.startswith(b"version https://git-lfs.github.com/spec/v1"):
        raise ValueError(f"{label}: unresolved Git LFS pointer; hydrate the repository's tracked decoder before packaging")
    if (len(first) != 64 or first[:6] != b"\x7fELF\x02\x01" or struct.unpack_from("<H", first, 18)[0] != 62):
        raise ValueError(f"{label}: expected an x86-64 little-endian ELF decoder")
    h = hashlib.sha256(first)
    size = len(first)
    for block in iter(lambda: fp.read(1024 * 1024), b""):
        h.update(block)
        size += len(block)
    if (size, h.hexdigest()) != expected:
        raise ValueError(f"{label}: decoder size or SHA-256 does not match the repository manifest")
    return {"member": RESOURCE, "bytes": size, "sha256": h.hexdigest()}

def verify_source(root):
    directory = root / "desktop/src/main/resources/decoder"
    expect = spec(json.loads((directory / "manifest.json").read_bytes()))
    with (directory / "ffmpeg").open("rb") as f:
        return expect, verify_stream(f, expect, "repository")

def verify_artifact(path, expected):
    # jpackage Linux places the application classpath under lib/app; don't
    # accidentally pass because a source checkout or an adjacent SDK has FFmpeg.
    if path.is_dir():
        jars = sorted((path / "lib/app").rglob("*.jar"))
    elif path.is_file() and path.suffix.lower() == ".jar":
        jars = [path]
    else:
        raise ValueError("artifact is not a jpackage image or JAR")
    hits = []
    for jar in jars:
        with zipfile.ZipFile(jar) as z:
            members = z.namelist()
            if RESOURCE not in members:
                continue
            if members.count(RESOURCE) != 1 or members.count(MANIFEST) != 1:
                raise ValueError(f"{jar.name}: decoder or manifest member missing/duplicated")
            with z.open(MANIFEST) as f:
                if spec(json.load(f)) != expected:
                    raise ValueError(f"{jar.name}: embedded manifest disagrees with repository")
            with z.open(RESOURCE) as f:
                hit = verify_stream(f, expected, jar.name+"!/"+RESOURCE)
            hits.append({"jar": jar.name, **hit})
    if len(hits) != 1:
        raise ValueError(f"expected exactly one packaged Linux decoder; found {len(hits)}")
    return hits[0]

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--artifact", type=Path, help="jpackage image directory, or individual application JAR")
    args = parser.parse_args()
    try:
        expected, source = verify_source(args.root)
        result = {"source": source}
        if args.artifact is not None:
            result["packaged"] = verify_artifact(args.artifact, expected)
    except (OSError, ValueError, KeyError, TypeError, zipfile.BadZipFile) as e:
        print("Linux decoder verification failed:", e, file=sys.stderr)
        return 1
    print(json.dumps(result, sort_keys=True))
    return 0

if __name__ == "__main__":
    sys.exit(main())
