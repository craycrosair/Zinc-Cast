"""Prints counts from one check's output. Usage: summarize_checks.py rust LOG | unit BUILD_DIR | lint BUILD_DIR | device LOG"""
import collections
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET


def rust(path):
    totals = collections.Counter()
    if os.path.exists(path):
        with open(path, encoding="utf-8", errors="replace") as f:
            for line in f:
                m = re.search(r"test result: \w+\. (\d+) passed; (\d+) failed; (\d+) ignored", line)
                if m:
                    totals.update(passed=int(m[1]), failed=int(m[2]), ignored=int(m[3]))
    print("Rust:", dict(totals) or "no results")


def junit(build):
    totals = collections.Counter()
    failed = []
    for path in glob.glob(f"{build}/test-results/testDebugUnitTest/*.xml"):
        suite = ET.parse(path).getroot()
        totals["suites"] += 1
        for key in ("tests", "failures", "errors", "skipped"):
            totals[key] += int(suite.get(key, 0))
        for case in suite.iter("testcase"):
            for problem in list(case.findall("failure")) + list(case.findall("error")):
                failed.append(f"{case.get('classname')}.{case.get('name')}: {(problem.get('message') or '')[:300]}")
    print("Android unit tests:", dict(totals) or "no results")
    for line in failed:
        print("  FAILED", line)


def lint(build):
    path = f"{build}/reports/lint-results-debug.xml"
    if not os.path.exists(path):
        print("Lint: no results")
        return
    issues = ET.parse(path).getroot().findall("issue")
    print("Lint:", dict(collections.Counter(i.get("severity") for i in issues)) or "no issues")
    for (severity, name), n in sorted(collections.Counter((i.get("severity"), i.get("id")) for i in issues).items()):
        print(f"  {severity} {name}: {n}")


def device(path):
    """`am instrument -r` output: one status block per finished test."""
    results, name, stack, in_stack = [], None, [], False
    if os.path.exists(path):
        with open(path, encoding="utf-8", errors="replace") as f:
            for line in f:
                line = line.rstrip("\n")
                if line.startswith("INSTRUMENTATION_STATUS: test="):
                    name = line.split("=", 1)[1]
                if line.startswith("INSTRUMENTATION_STATUS: stack="):
                    stack, in_stack = [line.split("=", 1)[1]], True
                    continue
                if line.startswith("INSTRUMENTATION_STATUS_CODE:"):
                    code = int(line.split(":")[1])
                    if code != 1:
                        results.append((name, code, stack))
                    stack, in_stack = [], False
                elif line.startswith("INSTRUMENTATION_"):
                    in_stack = False
                elif in_stack:
                    stack.append(line)
    failed = [r for r in results if r[1] in (-1, -2)]
    print("Emulator tests:", {"tests": len(results), "failed": len(failed)} if results else "no results")
    for name, code, stack in results:
        print(f"  {'PASS' if code == 0 else 'FAIL' if code in (-1, -2) else 'SKIP'} {name}")
    for name, _, stack in failed:
        print(f"  {name}: {' | '.join(stack[:2])[:500]}")


{"rust": rust, "unit": junit, "lint": lint, "device": device}[sys.argv[1]](sys.argv[2])
