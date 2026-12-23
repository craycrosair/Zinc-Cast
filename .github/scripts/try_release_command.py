"""Tries scripts/build-release.sh the way a person would, on a pseudo-terminal, with a throwaway key
and a random password that exists only for this run. Checks that the password never shows on the
screen, in a process list, in a process environment or in a file, and that an existing key is never changed.

Usage: try_release_command.py [--quick] <folder of the project>   (--quick: key questions only)
"""
import hashlib
import os
import pathlib
import pty
import re
import secrets
import subprocess
import sys
import threading
import time

HOME = pathlib.Path.home()
KEY = HOME / "zinc-cast-keys/zinc-cast-upload.p12"
LICENCE = re.compile(rb"[Aa]ccept\?|licen[sc]es? not accepted")
quick = "--quick" in sys.argv
project = pathlib.Path(sys.argv[-1]).resolve()
password = "Try " + secrets.token_urlsafe(18) + " $'\"\\"  # with the signs that shells trip over
wrong = "wrong-" + secrets.token_urlsafe(12)
failures = []
seen_in_processes = set()


def watch(stop):
    secret = password.encode()
    while not stop.is_set():
        for p in pathlib.Path("/proc").glob("[0-9]*"):
            for name in ("cmdline", "environ"):
                try:
                    if secret in (p / name).read_bytes() and int(p.name) != os.getpid():
                        seen_in_processes.add(name)
                except OSError:
                    pass
        time.sleep(0.02)


def run(title, answers, expect_code, expect_text):
    """answers: (question, answer) in the order they must come; a question may also be one of ALWAYS."""
    print(f"\n######## {title}", flush=True)
    pid, fd = pty.fork()
    if pid == 0:
        os.chdir(project)
        os.execv("scripts/build-release.sh", ["scripts/build-release.sh"])
    output, tail, waiting = b"", b"", list(answers)
    while True:
        try:
            data = os.read(fd, 65536)
        except OSError:
            break
        if not data:
            break
        sys.stdout.buffer.write(data)
        sys.stdout.buffer.flush()
        output += data
        tail = (tail + data)[-600:]
        if LICENCE.search(tail):
            print("\nStopped: a licence question is the owner's to answer.")
            sys.exit(3)
        if waiting and re.search(waiting[0][0].encode() + rb"[^\n]*$", tail):
            time.sleep(0.3)  # the hidden question switches the echo off first
            os.write(fd, waiting.pop(0)[1].encode() + b"\n")
            tail = b""
        elif re.search(rb"with apt[^\n]*\[y/N\] $|command-line tools[^\n]*\[y/N\] $|\[Y/n\] ?$", tail):
            os.write(fd, b"y\n")
            tail = b""
    code = os.waitstatus_to_exitcode(os.waitpid(pid, 0)[1])
    if code != expect_code:
        failures.append(f"{title}: ended with {code}, not {expect_code}")
    if waiting:
        failures.append(f"{title}: never asked {waiting[0][0]!r}")
    if expect_text.encode() not in output:
        failures.append(f"{title}: didn't say {expect_text!r}")
    for secret in (password, wrong):
        if secret.encode() in output:
            failures.append(f"{title}: a password was shown")


def key_owner():
    java = subprocess.run(["scripts/build-app.sh", "--java-home"], cwd=project, capture_output=True, text=True, check=True).stdout.strip()
    out = subprocess.run([f"{java}/bin/keytool", "-J-Duser.language=en", "-list", "-v", "-keystore", KEY, "-storepass:file", "/dev/stdin"],
                         input=password, capture_output=True, text=True).stdout
    return re.search(r"^Owner: (.*)$", out, re.M)[1]


def digest():
    return hashlib.sha256(KEY.read_bytes()).hexdigest() if KEY.exists() else None


# What the questions before the key get. The page exists; it only has to open.
PAGE = "https://policies.google.com/privacy"
WHO = [("Developer name", "Test & Owner"), ("Support email", "not an address"), ("Support email", "help@example.com"),
       ("Its web address", "http://example.com"), ("Its web address", PAGE)]
SAME = [("Developer name", ""), ("Support email", ""), ("Its web address", "")]  # Enter keeps the last answers

stop = threading.Event()
threading.Thread(target=watch, args=(stop,), daemon=True).start()

run("New key: a short password and a typo are asked again; no backup, no build", WHO + [
    ("already have an upload key", "n"), ("Make it\\?", "y"),
    ("New password", "short"), ("New password", password), ("same password again", wrong),
    ("New password", password), ("same password again", password),
    ("first and last name", 'Test, "Zinc" = Owner'), ("Organizational unit", ""), ("Organization \\[", ""), ("City", "Kochi"),
    ("State", ""), ("Country code", "India"), ("Country code", "in"), ("saved the password", "n")], 1, "The key stays where it is")
first = digest()
if first is None:
    failures.append("no key was made")
elif (owner := key_owner()) != r'CN="Test, \"Zinc\" = Owner", OU=Individual, O=Individual Developer, L=Kochi, C=IN':
    failures.append(f"the key carries other details: {owner}")
elif KEY.stat().st_mode & 0o377 or KEY.parent.stat().st_mode & 0o077:
    failures.append("others can read the key or its folder, or the key can be written to")

run("Wrong password three times", SAME + [("Key file", "")] + [("Password of this key file", wrong)] * 3, 1, "three wrong passwords")
inside = project / "my.p12"
inside.write_bytes(KEY.read_bytes())
run("A key inside the project is refused", SAME + [("Key file", str(inside))], 1, "inside the project folder")
inside.unlink()

if not quick:
    run("Build with the existing key", SAME + [
        ("Key file", ""), ("Password of this key file", wrong), ("Password of this key file", password)], 0, "Done. Version")

if digest() != first:
    failures.append("the key file changed")
stop.set()
if seen_in_processes:
    failures.append(f"the password was in a process's {sorted(seen_in_processes)}")
for folder in (HOME, project, pathlib.Path("/tmp")):
    for path in folder.rglob("*"):
        try:
            if path.is_file() and not path.is_symlink() and path.stat().st_size < 50_000_000 and password.encode() in path.read_bytes():
                failures.append(f"the password is in {path}")
        except OSError:
            pass

handover = os.environ.get("HANDOVER")  # the emulator job continues with the signed files
if handover and not quick:
    built = sorted(p for p in (HOME / "zinc-cast-release").iterdir() if p.is_dir())[-1]
    page = (built / "privacy-policy.html").read_text()
    if "{{" in page or "Test &amp; Owner" not in page or "help@example.com" not in page:
        failures.append("the privacy policy page isn't filled in")
    print("\n".join(f"{p.stat().st_size:>10}  {p.name}" for p in sorted(built.iterdir())))
    for p in built.iterdir():
        (pathlib.Path(handover) / p.name).write_bytes(p.read_bytes())
    # What Play would make of the bundle for the emulator: Gradle has bundletool in its cache already.
    secret = pathlib.Path(handover) / "password"
    secret.write_text(password)
    spec = HOME / "device.json"
    spec.write_text('{"supportedAbis": ["x86_64"], "supportedLocales": ["en-US"], "screenDensity": 420, "sdkVersion": 35}')
    newest = {}  # one version of each library, as Gradle would choose
    for jar in (HOME / ".gradle/caches/modules-2/files-2.1").glob("*/*/*/*/*.jar"):
        group, name, version = jar.parts[-5:-2]
        rank = ("android" not in version, [int(n) for n in re.findall(r"\d+", version)])
        if "sources" not in jar.name and rank > newest.get((group, name), (((False, []), None)))[0]:
            newest[group, name] = (rank, str(jar))
    jars = [jar for _, jar in newest.values()]
    java = subprocess.run(["scripts/build-app.sh", "--java-home"], cwd=project, capture_output=True, text=True, check=True).stdout.strip()
    sdk = pathlib.Path(os.environ.get("ANDROID_HOME", HOME / "Android/Sdk"))
    subprocess.run([f"{java}/bin/java", "-cp", ":".join(jars), "com.android.tools.build.bundletool.BundleToolMain", "build-apks",
                    f"--bundle={next(built.glob('*.aab'))}", f"--output={handover}/from-bundle.apks", f"--device-spec={spec}",
                    f"--aapt2={sdk}/build-tools/36.0.0/aapt2", f"--ks={KEY}", "--ks-key-alias=upload", f"--ks-pass=file:{secret}"], check=True)
    secret.unlink()

print("\n" + ("\n".join(["FAILED"] + failures) if failures else "All checks of the release command passed."))
sys.exit(1 if failures else 0)
