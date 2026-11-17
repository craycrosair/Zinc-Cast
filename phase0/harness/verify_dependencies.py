#!/usr/bin/env python3
import urllib.request
import json
import ssl
import sys

ctx = ssl.create_default_context()

pub_packages = [
    "flutter_inappwebview",
    "webview_flutter",
    "drift",
    "sqlite3",
    "media_kit",
    "media_kit_video",
    "media_kit_libs_video",
    "video_player",
    "background_downloader",
    "permission_handler",
    "xml",
    "flutter_secure_storage",
    "pigeon",
    "flutter_riverpod",
    "flutter_bloc",
    "flutter_rust_bridge"
]

crates = [
    "flutter_rust_bridge",
    "rupnp",
    "ssdp-client",
    "axum",
    "hyper"
]

results = {"pub": {}, "crates": {}}

print("=== Querying pub.dev API ===")
for pkg in pub_packages:
    url = f"https://pub.dev/api/packages/{pkg}"
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0 (Zinc-Cast-P0-05)"})
        with urllib.request.urlopen(req, timeout=15, context=ctx) as resp:
            data = json.loads(resp.read().decode())
            latest = data.get("latest", {})
            pubspec = latest.get("pubspec", {})
            env = pubspec.get("environment", {})
            
            # Check for prerelease versions
            versions = [v.get("version") for v in data.get("versions", [])]
            latest_version = latest.get("version")
            
            results["pub"][pkg] = {
                "latest_stable": latest_version,
                "published": latest.get("published"),
                "license": pubspec.get("license", "See pub.dev / repo"),
                "repository": pubspec.get("repository", pubspec.get("homepage", "N/A")),
                "flutter_env": env.get("flutter", "any"),
                "sdk_env": env.get("sdk", "any"),
                "all_versions_count": len(versions)
            }
            print(f"  [pub.dev] {pkg}: {latest_version} (Published: {latest.get('published')[:10]})")
    except Exception as e:
        print(f"  [pub.dev] {pkg}: ERROR: {e}")
        results["pub"][pkg] = {"error": str(e)}

print("\n=== Querying crates.io API ===")
for crt in crates:
    url = f"https://crates.io/api/v1/crates/{crt}"
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "Zinc-Cast-Verifier (admin@zinc-cast.local)"})
        with urllib.request.urlopen(req, timeout=15, context=ctx) as resp:
            data = json.loads(resp.read().decode())
            crate_info = data.get("crate", {})
            max_version = crate_info.get("max_version")
            max_stable = crate_info.get("max_stable_version")
            
            results["crates"][crt] = {
                "max_version": max_version,
                "max_stable": max_stable,
                "updated_at": crate_info.get("updated_at"),
                "repository": crate_info.get("repository"),
                "description": crate_info.get("description", "")[:100]
            }
            print(f"  [crates.io] {crt}: stable {max_stable} (max {max_version}, updated: {crate_info.get('updated_at')[:10]})")
    except Exception as e:
        print(f"  [crates.io] {crt}: ERROR: {e}")
        results["crates"][crt] = {"error": str(e)}

with open("/home/kali/zc/phase0/evidence/P0-05/dependency_verification.json", "w") as f:
    json.dump(results, f, indent=2)

print("\nSaved verification data to /home/kali/zc/phase0/evidence/P0-05/dependency_verification.json")

