#!/usr/bin/env python3
"""Collects every version's jar into release/ and writes release/builds.json, the list
MC OS reads to install the jar made for an instance's Minecraft version and loader:

  {"mod_version": "1.1.0", "builds": [{"minecraft": "26.3", "loader": "fabric",
    "files": [{"name": "NAME-1.1.0+26.3-fabric.jar", "sha512": "..."}],
    "modrinth_requires": ["P7dR8mSH"]}],
   "side": "client"}   (client, server or both)

Usage: collect_release.py MOD_VERSION [MODRINTH_PROJECT_ID ...]  (Fabric API is P7dR8mSH)
"""
import hashlib
import json
import re
import shutil
import sys
import zipfile
from pathlib import Path

version = sys.argv[1]
requires = sys.argv[2:]
out = Path("release")
shutil.rmtree(out, ignore_errors=True)
out.mkdir()

name = re.compile(r"^(?P<mod>.+)-" + re.escape(version) + r"\+(?P<mc>[^-]+)-(?P<loader>[a-z]+)\.jar$")
builds = {}
for jar in sorted(Path("versions").glob("*/build/libs/*.jar")):
    m = name.match(jar.name)
    if not m:
        continue  # -sources.jar and the like
    shutil.copy2(jar, out / jar.name)
    build = builds.setdefault((m["mc"], m["loader"]), {
        "minecraft": m["mc"], "loader": m["loader"], "files": [], "modrinth_requires": requires})
    build["files"].append({"name": jar.name, "sha512": hashlib.sha512(jar.read_bytes()).hexdigest()})


def side_of(jars) -> str:
    """Where the mod is meant to run: "client" (players' games only, e.g. keybinds), "server"
    (servers only) or "both". Read from each jar's fabric.mod.json "environment"; MC OS Server
    only offers "server" and "both" mods, and the launcher's game instances skip "server" ones."""
    sides = set()
    for jar in jars:
        try:
            with zipfile.ZipFile(jar) as z:
                env = json.loads(z.read("fabric.mod.json")).get("environment", "*")
        except (KeyError, ValueError, zipfile.BadZipFile):
            env = "*"
        sides.add({"client": "client", "server": "server"}.get(env, "both"))
    return sides.pop() if len(sides) == 1 else "both"


if not builds:
    sys.exit("no jars found under versions/*/build/libs")

def key(b):
    return [int(p) if p.isdigit() else p for p in re.split(r"[.-]", b["minecraft"])]

manifest = {"mod_version": version, "side": side_of(sorted(out.glob("*.jar"))), "builds": sorted(builds.values(), key=key, reverse=True)}
(out / "builds.json").write_text(json.dumps(manifest, indent=2) + "\n")
print(f"{len(builds)} builds: " + ", ".join(b["minecraft"] for b in manifest["builds"]))
