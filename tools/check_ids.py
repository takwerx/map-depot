#!/usr/bin/env python3
"""Check that the ids an MDM list can name still exist in the depot catalog.

An admin who sets mapdepot.provision to "terrain:US-CA basemap:usgs-topo" depends
on those ids staying put. A unit test cannot see the live catalog, so this
script compares it with docs/stable-ids.txt (ops #2527).

  python3 -I tools/check_ids.py            # fetch the live catalog, compare
  python3 -I tools/check_ids.py --file catalog.json
  python3 -I tools/check_ids.py --update   # add ids that are new (never removes)

Exit 0: every listed id is still in the catalog. Exit 1: one or more vanished
(an id that must go gets a release note and a line moved to the
"# retired" section by hand, never silently). Exit 2: could not read the catalog.
"""
import json
import sys
import urllib.request
from pathlib import Path

DEFAULT_URL = "https://mapdepot.takwerx.org/catalog.json"
SNAPSHOT = Path(__file__).resolve().parent.parent / "docs" / "stable-ids.txt"


def catalog_ids(doc):
    ids = set()
    for r in (doc.get("elevation") or {}).get("regions", []):
        ids.add("terrain:" + r["id"])
    for section in ("basemaps", "basemapsKeyed"):
        for s in (doc.get(section) or {}).get("sources", []):
            ids.add("basemap:" + s["id"])
    return ids


def snapshot_ids():
    live, retired, section = set(), set(), "live"
    for line in SNAPSHOT.read_text().splitlines():
        t = line.strip()
        if t.startswith("# retired"):
            section = "retired"
        if not t or t.startswith("#"):
            continue
        (live if section == "live" else retired).add(t)
    return live, retired


def main(argv):
    update = "--update" in argv
    try:
        if "--file" in argv:
            doc = json.loads(Path(argv[argv.index("--file") + 1]).read_text())
        else:
            # The depot's CDN refuses Python's default user agent (HTTP 403).
            req = urllib.request.Request(
                DEFAULT_URL, headers={"User-Agent": "MapDepot-check-ids/1"})
            with urllib.request.urlopen(req, timeout=30) as r:
                doc = json.loads(r.read().decode("utf-8"))
        have = catalog_ids(doc)
    except Exception as e:  # noqa: BLE001 - report any read failure plainly
        print("could not read the catalog: %s" % e)
        return 2
    live, retired = snapshot_ids()
    gone = sorted(live - have)
    new = sorted(have - live - retired)
    for i in gone:
        print("VANISHED: " + i)
    for i in new:
        print("new: " + i)
    if update and new:
        text = SNAPSHOT.read_text().rstrip("\n").split("\n# retired")
        head = text[0].rstrip("\n") + "\n" + "\n".join(new) + "\n"
        tail = ("\n# retired" + text[1]) if len(text) > 1 else ""
        SNAPSHOT.write_text((head + tail).rstrip("\n") + "\n")
        print("added %d new id(s) to %s" % (len(new), SNAPSHOT))
    print("%d listed, %d vanished, %d new" % (len(live), len(gone), len(new)))
    return 1 if gone else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
