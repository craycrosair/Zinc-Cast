"""Prints counts from one check's output. Usage: summarize_checks.py rust LOG | unit BUILD_DIR | lint BUILD_DIR"""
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


{"rust": rust, "unit": junit, "lint": lint}[sys.argv[1]](sys.argv[2])
