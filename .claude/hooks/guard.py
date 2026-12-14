#!/usr/bin/env python3
"""Zinc Cast PreToolUse guard (Claude Code). Second layer after settings.json deny rules.
Exit 2 + one stderr line = block. Exit 0 = continue to normal permission rules. Silent otherwise.
Limits (stated, not hidden): regex checks on Bash text cannot see what an arbitrary script or
interpreter does at run time; they stop direct and common wrapped forms only."""
import json
import os
import re
import sys

ROOT = os.path.realpath(os.environ.get("CLAUDE_PROJECT_DIR") or os.getcwd())
STATE = os.path.join(os.path.expanduser(os.environ.get("ZC_HOME", "~/ZincCast-Setup")), "state")
HOME = os.path.realpath(os.path.expanduser("~"))
PROTECTED = (".git", ".android", "android/app/src/main/jniLibs", "android/app/src/generated",
             "rust/bindings", "zinccast-release.apk", "zinccast-release.apk.idsig",
             "android/local.properties", "android/gradle/wrapper")
# Credential locations (absolute, resolved). Matched for file tools and as text in Bash commands.
SECRET_DIRS = tuple(os.path.join(HOME, p) for p in (
    ".gemini", ".config/antigravity", ".ssh", ".gnupg", ".android", ".local/share/keyrings",
    ".config/google-chrome", ".mozilla"))
SECRET_FILES = (os.path.join(HOME, ".claude", ".credentials.json"),)
SECRET_TEXT = re.compile(r"antigravity-oauth-token|plugin-secrets\.json|\.credentials\.json|"
                         r"(^|[\s'\"=:/~])\.?(ssh|gnupg)/|/\.ssh\b|/\.gnupg\b|\.local/share/keyrings|"
                         r"google-chrome|\.mozilla|adbkey|\.config/antigravity|\.gemini/antigravity-cli/"
                         r"(antigravity-oauth-token|settings\.json)|\.git-credentials|\.netrc")
SEP = r"(?:^|&&|\|\||[;&|(\n`]|\$\()\s*"
WRAP = r"(?:(?:env(?:\s+\S+=\S+)*|nice|nohup|time|exec|timeout\s+\S+|xargs(?:\s+-\S+)*)\s+)*"
SHELL = r"(?:(?:ba|z|da|k)?sh\s+(?:-\S+\s+)*)?"
TOK = r"""(?:"[^"]*?|'[^']*?|[^\s;&|]*?)"""
GIT = re.compile(SEP + WRAP + r"\S*\bgit\s+(?:-[Cc]\s+\S+\s+|--\S+\s+)*(reset|clean|checkout|restore|stash|"
                 r"rebase|commit|push|rm|switch|merge|apply|am|cherry-pick|filter-branch|gc)\b")
SCRIPT = re.compile(SEP + WRAP + SHELL + TOK + r"(build\.sh|gen-bindings\.sh|uniffi-bindgen)\b")
BINDGEN = re.compile(r"--bin[\s=]+uniffi-bindgen|--features[\s=]+\S*bindgen")
OTHER = re.compile(SEP + WRAP + r"(sudo|keytool\s+-genkey(?:pair)?|apksigner\s+sign)\b")
PACKAGE = re.compile(r"gradlew\S*\s.*\b(assemble\w*|bundle\w*|install\w*|package(?:Debug|Release)\w*)\b")
AGY = re.compile(SEP + WRAP + r"\S*/?agy\b(?!-)")
ZC = r"(?:~|/home/kali)/ZincCast-Setup/bin/zc"


def block(msg):
    print(f"zc-guard: {msg}", file=sys.stderr)
    sys.exit(2)


def writer():
    try:
        with open(os.path.join(STATE, "WRITER"), encoding="utf-8") as f:
            return (f.read().split() or ["none"])[0]
    except OSError:
        return "none"


def under(path, roots):
    return any(path == r or path.startswith(r + os.sep) for r in roots)


def main():
    data = json.load(sys.stdin)
    tool, ti = data.get("tool_name", ""), data.get("tool_input") or {}

    if tool == "Bash":
        cmd = ti.get("command", "")
        if SECRET_TEXT.search(cmd):
            block("command references a credential location (token, keys, keyrings, browser profile)")
        if m := GIT.search(cmd):
            block(f"'git {m.group(1)}' is prohibited in this repository (AGENTS.md rule 1)")
        if SCRIPT.search(cmd) or BINDGEN.search(cmd):
            block("build.sh / gen-bindings.sh / uniffi-bindgen need explicit user approval (AGENTS.md rule 3)")
        if m := OTHER.search(cmd):
            block(f"'{m.group(1)}' is prohibited for agents")
        if PACKAGE.search(cmd) and not (os.path.exists(os.path.join(ROOT, ".android", "debug.keystore"))
                                        or os.path.exists(os.path.join(STATE, "KEYSTORE_DECISION"))):
            block("APK packaging would generate a new debug keystore; the user must record the keystore decision first")
        if "jniLibs" in cmd and re.search(r"\b(rm|mv|cp|rsync|tee|install|cargo\s+ndk)\b|>", cmd):
            block("android/app/src/main/jniLibs is protected (AGENTS.md rule 7)")
        if AGY.search(cmd) and not re.search(ZC + r"\s+agy-run\b", cmd):
            block("agy may only be launched via ~/ZincCast-Setup/bin/zc agy-run (hardened sandbox)")
        if "ZincCast-Setup/state" in cmd and not re.match(r"\s*" + ZC + r"\s", cmd):
            block("the writer lock/state may only be changed via ~/ZincCast-Setup/bin/zc")
        return 0

    path = ti.get("file_path") or ti.get("notebook_path") or ti.get("path") or ""
    if not path:
        return 0
    real = os.path.realpath(os.path.expanduser(path))
    if under(real, SECRET_DIRS) or real in SECRET_FILES:
        block("credential location: access denied to Claude (token, keys, keyrings, browser profiles)")
    if under(real, (os.path.join(ROOT, ".android"),)):
        block("repository signing material (.android/) is not accessible (AGENTS.md rule 4)")
    if tool in ("Edit", "Write", "MultiEdit", "NotebookEdit"):
        if under(real, (os.path.realpath(STATE),)):
            block("the writer lock/state may only be changed via ~/ZincCast-Setup/bin/zc")
        if under(real, (ROOT,)):
            rel = os.path.relpath(real, ROOT)
            for p in PROTECTED:
                if rel == p or rel.startswith(p + os.sep):
                    block(f"{p} is protected (AGENTS.md rules 3-4)")
            if writer() != "claude":
                block("repository is write-locked: writer lock owner is not 'claude' (one-writer rule)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
