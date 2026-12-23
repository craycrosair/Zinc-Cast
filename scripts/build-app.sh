#!/usr/bin/env bash
# Builds the optimized Zinc Cast APK for your own phone on a Debian-family x86_64 PC (Kali, Debian, Ubuntu).
#
#   scripts/build-app.sh           check the tools, offer to install what is missing, build
#   scripts/build-app.sh --check   only say what is missing
#   scripts/build-app.sh --all     also for emulators on a PC; phones don't need the bigger file
#
# scripts/build-release.sh, which makes the signed version for Google Play, uses three more:
#   --setup           install what is missing, build nothing
#   --store [-P…]     build the store version, unsigned, for every processor; passes -P… to Gradle
#   --java-home       print where JDK 21 is
#
# From nothing on a new PC, and again later to bring that folder up to date and build:
#   [ -d ~/zinc-cast-build ] || git clone https://github.com/craycrosair/zinc-cast.git ~/zinc-cast-build; cd ~/zinc-cast-build && git fetch origin && git switch claude/project-thread-h5xdis && git pull --ff-only && scripts/build-app.sh
#
# The pull only moves forward: if it would overwrite an edit of yours, git stops and says so, and
# nothing is changed or built. Once this branch is merged, leave out the "git switch" part.
#
# It asks before installing anything, and Google's SDK licences are shown for you to answer.
# It never regenerates the UniFFI bindings, never changes tracked files and never uninstalls or deletes.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
gradle_file="$root/android/app/build.gradle.kts"
ndk_version="$(sed -n 's/.*ndkVersion = "\(.*\)".*/\1/p' "$gradle_file")"
platform="android-$(sed -n 's/.*compileSdk = \([0-9]*\).*/\1/p' "$gradle_file")"
build_tools=36.0.0 # the version AGP 9.3 uses by default
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
# Google's command-line tools; only used when the SDK has no sdkmanager yet.
cmdline_tools_url=https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip

mode=personal
abis=(arm64-v8a armeabi-v7a) # every Android phone
case "${1:-}" in
    "") ;;
    --check|--setup|--java-home) mode="${1#--}" ;;
    --all) abis+=(x86_64 x86) ;;
    --store) mode=store; abis+=(x86_64 x86) ;;
    *) echo "Usage: scripts/build-app.sh [--check|--all]" >&2; exit 2 ;;
esac

die() { echo; echo "Stopped: $*" >&2; exit 1; }
step() { echo; echo "== $*"; }

ask() {
    [ -t 0 ] || die "$1 needs your answer. Run the command in a terminal."
    local reply
    read -r -p "$1 [y/N] " reply
    [[ "$reply" =~ ^[Yy]$ ]]
}

[ "$(uname -s)-$(uname -m)" = Linux-x86_64 ] || die "this script supports 64-bit Intel/AMD Linux only."
[ "$(id -u)" -ne 0 ] || [ -n "${CI:-}" ] || die "run it as your normal user, not as root."

java_home() {
    local d
    for d in "${JAVA_HOME:-}" /usr/lib/jvm/java-21-openjdk-amd64 /usr/lib/jvm/java-21-openjdk; do
        [ -n "$d" ] && [ -x "$d/bin/javac" ] || continue
        "$d/bin/javac" -version 2>&1 | grep -q '^javac 21\.' && { echo "$d"; return; }
    done
    return 1
}
if [ "$mode" = java-home ]; then java_home; exit; fi
sdkmanager() { local s="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"; [ -x "$s" ] && echo "$s"; }

# ---- what is missing
apt_missing=()
java_home >/dev/null || apt_missing+=(openjdk-21-jdk-headless)
command -v rustup >/dev/null || [ -x "$HOME/.cargo/bin/rustup" ] || apt_missing+=(rustup)
command -v cc >/dev/null || apt_missing+=(gcc libc6-dev) # Rust build scripts run on this PC
for tool in curl unzip make; do command -v "$tool" >/dev/null || apt_missing+=("$tool"); done
if [ "$mode" = setup ] || [ "$mode" = store ]; then command -v python3 >/dev/null || apt_missing+=(python3); fi
command -v xz >/dev/null || apt_missing+=(xz-utils) # FFmpeg's source archive

sdk_missing=()
[ -d "$ANDROID_HOME/platforms/$platform" ] || sdk_missing+=("platforms;$platform")
[ -d "$ANDROID_HOME/build-tools/$build_tools" ] || sdk_missing+=("build-tools;$build_tools")
[ -d "$ANDROID_HOME/ndk/$ndk_version" ] || sdk_missing+=("ndk;$ndk_version")

step "Tools"
echo "Repository:   $root ($(git -C "$root" rev-parse --short HEAD 2>/dev/null || echo 'no git'))"
echo "Android SDK:  $ANDROID_HOME"
echo "From apt:     ${apt_missing[*]:-nothing missing}"
echo "From the SDK: ${sdk_missing[*]:-nothing missing}"
if [ "$mode" = check ]; then
    [ ${#apt_missing[@]} -eq 0 ] && [ ${#sdk_missing[@]} -eq 0 ]
    exit
fi

free_gb="$(df -Pk "$root" | awk 'NR==2 {print int($4 / 1048576)}')"
[ "$free_gb" -ge 10 ] || die "about 10 GB of free disk space is needed here; $free_gb GB is left."

# ---- install, only after a yes
if [ ${#apt_missing[@]} -gt 0 ]; then
    ask "Install ${apt_missing[*]} with apt (asks for your sudo password)?" ||
        die "missing: ${apt_missing[*]}. To install them: sudo apt install ${apt_missing[*]}"
    sudo apt-get update
    sudo apt-get install "${apt_missing[@]}"
fi
JAVA_HOME="$(java_home)" || die "JDK 21 was not found after installing. Set JAVA_HOME to it and run this again."
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$HOME/.cargo/bin:$PATH"

if [ ${#sdk_missing[@]} -gt 0 ]; then
    if [ -z "$(sdkmanager)" ]; then
        ask "Download Google's Android command-line tools into $ANDROID_HOME?" ||
            die "the Android SDK command-line tools are missing."
        tmp="$(mktemp -d)"
        curl -fL --proto '=https' -o "$tmp/tools.zip" "$cmdline_tools_url"
        unzip -q "$tmp/tools.zip" -d "$tmp"
        mkdir -p "$ANDROID_HOME/cmdline-tools"
        [ ! -e "$ANDROID_HOME/cmdline-tools/latest" ] ||
            die "$ANDROID_HOME/cmdline-tools/latest exists but has no sdkmanager. Move it away and run this again."
        mv "$tmp/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
        rm -rf "$tmp"
    fi
    step "Android SDK packages: ${sdk_missing[*]}"
    echo "Google may show its licences now. Read them and answer yourself."
    "$(sdkmanager)" --sdk_root="$ANDROID_HOME" "${sdk_missing[@]}"
    for p in "${sdk_missing[@]}"; do
        [ -d "$ANDROID_HOME/${p//;//}" ] || die "$p was not installed (was its licence declined?)."
    done
fi

if [ "$mode" = setup ]; then exit; fi

# ---- build
step "Rust toolchain (pinned in rust/rust-toolchain.toml)"
(cd "$root/rust" && { rustup toolchain install || rustup show active-toolchain; } && rustc --version)

step "Native libraries for ${#abis[@]} CPU types (the first build takes a while)"
if [ "$mode" = store ]; then store=(--store); else store=(); fi
"$root/scripts/build-native.sh" "${store[@]}" "${abis[@]}"

step "Android app"
# gradle.properties names a folder on the old machine; use this user's normal Android folder, where
# Gradle keeps (or creates) the debug signing key.
mkdir -p "$HOME/.android"
if [ "$mode" = store ]; then
    python3 -I "$root/scripts/store_licences.py" -DANDROID_USER_HOME="$HOME/.android"
    (cd "$root/android" && ./gradlew -DANDROID_USER_HOME="$HOME/.android" "${@:2}" bundleRelease assembleRelease)
    exit
fi
(cd "$root/android" && ./gradlew -DANDROID_USER_HOME="$HOME/.android" -PzincAbis="$(IFS=,; echo "${abis[*]}")" assemblePersonal)

apk="$root/android/app/build/outputs/apk/personal/app-personal.apk"
[ -f "$apk" ] || die "Gradle finished but $apk is missing."
echo
echo "Done: $apk ($(du -m "$apk" | cut -f1) MB)"
echo "It installs over the Zinc Cast (debug) you already have and keeps its playlists and settings."
echo "SHA-256: $(sha256sum "$apk" | cut -d' ' -f1)"
