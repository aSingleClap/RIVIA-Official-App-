#!/usr/bin/env python3
"""Checks the refs in the Pipeline map (app/src/main/assets/pipeline/pipeline_map.json) and fixes moved lines.

Each ref names a file, a 1-based line and a "symbol": a literal piece of the code on that line. For every ref this
prints one of: ok, moved (the symbol sits on another line now), missing_symbol, missing_file, or unchecked (that
repo wasn't given). It also runs the same privacy scan as PipelineMapTest.

  python3 tools/pipeline_refs.py --app . --hub-git ~/rivia-hub-work --hub-ref origin/main --bin ~/bin
  python3 tools/pipeline_refs.py --app . --hub ~/rivia-hub-work --fix-lines
  python3 tools/pipeline_refs.py --app . --set-tablet-commit 95bcf11

--fix-lines moves each "moved" ref to the occurrence nearest its old line and writes the asset back in the canonical
format (2-space indent, UTF-8, key order kept, trailing newline). Exit code 1 on any missing ref, any moved ref without
--fix-lines, or a privacy problem; else 0. Standard library only, no network.
"""
import argparse
import json
import os
import re
import subprocess
import sys

ASSET = os.path.join("app", "src", "main", "assets", "pipeline", "pipeline_map.json")
APP_SRC = os.path.join("app", "src", "main", "java", "com", "example")

# Same list as PipelineMapTest. The owner's first name is kept here so the asset never needs it.
OWNER_FIRST_NAME = "jordan"
BANNED = [
    OWNER_FIRST_NAME, "@gmail", "~/.rivia", ".rivia/", "admin_token", "app-token", "token.json", "tell-grok",
    "trycloudflare", "cfargotunnel", ".ts.net", "tailscale", "aiza", "bearer ey", "mailbox",
    "fear", "scared", "afraid", "terrified",
]
ALLOWED_HTTPS = ("generativelanguage.googleapis.com", "api.elevenlabs.io")
IPV4 = re.compile(r"\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b")
PLACEHOLDER = re.compile(r"\[\[(\d+)]]")


def privacy_problems(text):
    """Problems in the whole asset text, as plain strings (empty list when clean)."""
    low = text.lower()
    out = ["privacy: contains %r" % b for b in BANNED if b in low]
    for m in IPV4.finditer(low):
        out.append("privacy: looks like an IP address: %s" % m.group(0))
    if "http://" in low:
        out.append("privacy: contains http://")
    for m in re.finditer(r"https://", low):
        rest = low[m.end():]
        if not rest.startswith(ALLOWED_HTTPS):
            out.append("privacy: https:// before a host that isn't allowed: %s" % rest[:40])
    return out


def dump(data):
    return json.dumps(data, indent=2, ensure_ascii=False) + "\n"


class Sources:
    def __init__(self, app, hub_git, hub_ref, hub, bin_dir):
        self.app, self.hub_git, self.hub_ref, self.hub, self.bin_dir = app, hub_git, hub_ref, hub, bin_dir
        self.cache = {}

    def lines(self, repo, path):
        """List of lines, None for a missing file, or "unchecked" when that repo wasn't given."""
        key = (repo, path)
        if key not in self.cache:
            self.cache[key] = self._read(repo, path)
        return self.cache[key]

    def _read_file(self, full):
        if not os.path.isfile(full):
            return None
        with open(full, encoding="utf-8", errors="replace") as f:
            return f.read().split("\n")

    def _read(self, repo, path):
        if ".." in path.split("/") or path.startswith("/"):
            return None
        if repo == "app":
            return self._read_file(os.path.join(self.app, APP_SRC, path))
        if repo == "tablet":
            if self.hub_git and self.hub_ref:
                r = subprocess.run(["git", "-C", self.hub_git, "show", "%s:tablet/%s" % (self.hub_ref, path)],
                                   capture_output=True, text=True, encoding="utf-8", errors="replace")
                return r.stdout.split("\n") if r.returncode == 0 else None
            if self.hub:
                return self._read_file(os.path.join(self.hub, "tablet", path))
            return "unchecked"
        if repo == "bin":
            if self.bin_dir:
                return self._read_file(os.path.join(self.bin_dir, path))
            return "unchecked"
        return None


def check_ref(src, ref):
    """(status, new_line) for one ref."""
    lines = src.lines(ref.get("repo"), ref.get("path", ""))
    if lines == "unchecked":
        return "unchecked", None
    if lines is None:
        return "missing_file", None
    symbol, line = ref.get("symbol", ""), int(ref.get("line", 0))
    if not symbol:
        return "missing_symbol", None
    if 1 <= line <= len(lines) and symbol in lines[line - 1]:
        return "ok", line
    hits = [i + 1 for i, text in enumerate(lines) if symbol in text]
    if not hits:
        return "missing_symbol", None
    return "moved", min(hits, key=lambda n: (abs(n - line), n))


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--app", required=True, help="app repo root")
    p.add_argument("--hub-git", help="rivia-hub git repo, read with git show")
    p.add_argument("--hub-ref", help="ref in --hub-git, e.g. origin/main")
    p.add_argument("--hub", help="rivia-hub checkout (read from its tablet/ folder)")
    p.add_argument("--bin", dest="bin_dir", help="folder holding the bin files")
    p.add_argument("--fix-lines", action="store_true", help="rewrite moved lines and save the asset")
    p.add_argument("--set-tablet-commit", help="write meta.tablet_commit (7 hex characters)")
    a = p.parse_args(argv)

    asset_path = os.path.join(a.app, ASSET)
    with open(asset_path, encoding="utf-8") as f:
        raw = f.read()
    data = json.loads(raw)
    src = Sources(a.app, a.hub_git, a.hub_ref, a.hub, a.bin_dir)

    counts = {"ok": 0, "moved": 0, "missing": 0, "unchecked": 0}
    problems = 0
    changed = False
    for node in data.get("nodes", []):
        refs = node.get("refs", [])
        for i, ref in enumerate(refs, 1):
            status, new_line = check_ref(src, ref)
            where = "%s ref %d (%s %s:%s, %r)" % (node.get("id"), i, ref.get("repo"), ref.get("path"),
                                                 ref.get("line"), ref.get("symbol"))
            if status == "ok":
                counts["ok"] += 1
            elif status == "unchecked":
                counts["unchecked"] += 1
                print("unchecked: %s" % where)
            elif status == "moved":
                counts["moved"] += 1
                print("moved: %s -> line %d%s" % (where, new_line, " (fixed)" if a.fix_lines else ""))
                if a.fix_lines:
                    ref["line"] = new_line
                    changed = True
            else:
                counts["missing"] += 1
                print("%s: %s" % (status, where))
        for field in ("text", "fallback"):
            dev = (node.get(field) or {}).get("developer", "")
            for m in PLACEHOLDER.finditer(dev):
                n = int(m.group(1))
                if not 1 <= n <= len(refs):
                    problems += 1
                    print("placeholder: %s %s [[%d]] but the node has %d refs" % (
                        node.get("id"), field, n, len(refs)))

    for problem in privacy_problems(raw):
        problems += 1
        print(problem)

    if a.set_tablet_commit is not None:
        if re.fullmatch(r"[0-9a-f]{7}", a.set_tablet_commit):
            data.setdefault("meta", {})["tablet_commit"] = a.set_tablet_commit
            changed = True
        else:
            problems += 1
            print("set-tablet-commit: %r is not 7 lowercase hex characters" % a.set_tablet_commit)

    if changed:
        with open(asset_path, "w", encoding="utf-8", newline="\n") as f:
            f.write(dump(data))
        print("wrote %s" % asset_path)

    print("refs: %d ok, %d moved, %d missing, %d unchecked" % (
        counts["ok"], counts["moved"], counts["missing"], counts["unchecked"]))
    bad = counts["missing"] > 0 or (counts["moved"] > 0 and not a.fix_lines) or problems > 0
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
