#!/usr/bin/env bash
# Builds Zinc Cast for Google Play on a Debian-family x86_64 PC (Kali, Debian, Ubuntu):
#   - a signed app bundle (.aab), the file Play Console takes
#   - a signed .apk of the same app, to try on your own phone first
#
#   scripts/build-release.sh
#
# All questions come first; the long build then runs alone. It asks for your upload key and its
# password, or makes a new key when you have none. An existing key file is never changed.
#
# The password stays in this script's memory. It is typed hidden, and handed to Java's signing tools
# through a pipe, so it isn't in a file, a log, the shell history, the process list or Gradle.
# Google keeps the real app signing key (Play App Signing); the key here only proves an upload is yours.
set -euo pipefail
set +x # never trace: a trace would print the password
umask 077
ulimit -c 0 # no memory dump on a crash

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
default_key="$HOME/zinc-cast-keys/zinc-cast-upload.p12"
out_root="$HOME/zinc-cast-release"
sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
build_tools="$sdk/build-tools/36.0.0"

trap '[ ! -t 0 ] || stty echo' EXIT
die() { echo; echo "Stopped: $*" >&2; exit 1; }
step() { echo; echo "== $*"; }
ask() {
    local reply
    read -r -p "$1 [y/N] " reply
    [[ "$reply" =~ ^[Yy]$ ]]
}
# hidden <variable> <question>
hidden() {
    IFS= read -r -s -p "$2" "$1"
    echo
}

[ $# -eq 0 ] || die "this command takes no options. It asks for what it needs; never put a password on a command line."
[ -t 0 ] || die "run it in a terminal, because it asks for your key's password."

# ---- tools
"$root/scripts/build-app.sh" --setup
JAVA_HOME="$("$root/scripts/build-app.sh" --java-home)" || die "JDK 21 was not found."
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
java_tool() {
    local tool="$1"
    shift
    "$JAVA_HOME/bin/$tool" -J-Duser.language=en -J-Duser.timezone=UTC "$@"
}

# ---- version
property() { sed -n "s/^$1=//p" "$root/android/version.properties" | tr -d ' \r'; }
version="$(property VERSION_NAME)"
build="$(property VERSION_BUILD)"
IFS=. read -r major minor patch <<<"${version%%-*}"
code=$((major * 1000000 + minor * 10000 + patch * 100 + build)) # as in android/app/build.gradle.kts

step "What will be built"
echo "Version:  $version (version code $code)"
echo "Source:   $(git -C "$root" rev-parse --short HEAD) on $(git -C "$root" rev-parse --abbrev-ref HEAD)"
if compgen -G "$out_root/*_${code}_*" >/dev/null; then
    echo "You built version code $code before. Play takes each code once: if that build was uploaded, this one will be refused."
    ask "Build it again anyway?" || die "nothing was built."
fi
if [ -n "$(git -C "$root" status --porcelain --untracked-files=no)" ]; then
    echo "These files have edits that aren't in the project's history. They would go into the release:"
    git -C "$root" status --short --untracked-files=no
    ask "Build with them?" || die "nothing was built."
fi

# ---- the key
password=
key_password=
key_file=
key_alias=
cert_sha256=

# What is in the key file, or keytool's complaint.
list_key() { java_tool keytool -list -v -keystore "$key_file" -storepass:file <(printf '%s\n' "$password") 2>&1; }

# Whether $key_password opens the private key: signs a throwaway request with it.
key_opens() {
    java_tool keytool -certreq -alias "$key_alias" -keystore "$key_file" \
        -storepass:file <(printf '%s\n' "$password") -keypass:file <(printf '%s\n' "$key_password") >/dev/null 2>&1
}

# Refuses keys that Play refuses, before the long build.
check_key() {
    local info until
    info="$(java_tool keytool -list -v -alias "$key_alias" -keystore "$key_file" -storepass:file <(printf '%s\n' "$password") 2>/dev/null)"
    if grep -q '^Owner: .*CN=Android Debug' <<<"$info"; then die "this is a debug key. Play refuses it."; fi
    until="$(sed -n 's/^Valid from: .* until: //p' <<<"$info" | head -n 1)"
    [ "$(date -d "$until" +%s)" -gt "$(date -d 2033-10-23 +%s)" ] ||
        die "this key runs out on $until. Play needs one that is valid after 22 October 2033."
    grep -Eq '^Subject Public Key Algorithm: (2048|3072|4096)-bit RSA' <<<"$info" ||
        die "Play needs an RSA key of 2048 bits or more for uploads."
    cert_sha256="$(sed -n 's/^[[:space:]]*SHA256: //p' <<<"$info" | head -n 1)"
}

use_key() {
    local listing entries tries
    for tries in 1 2 3; do
        hidden password "Password of this key file (nothing shows while you type): "
        if listing="$(list_key)"; then break; fi
        case "$listing" in
            *"password was incorrect"*|*"tampered with"*|*"at least 6 characters"*) echo "That password doesn't open it." ;;
            *) die "this file can't be read as a key: $(head -n 1 <<<"$listing")" ;;
        esac
        [ "$tries" -lt 3 ] || die "three wrong passwords. Nothing was built."
    done
    entries="$(awk '/^Alias name: /{sub(/^Alias name: /, ""); a = $0} /^Entry type: PrivateKeyEntry/{print a}' <<<"$listing")"
    [ -n "$entries" ] || die "there is no signing key in this file."
    if [ "$(wc -l <<<"$entries")" -eq 1 ]; then
        key_alias="$entries"
    else
        echo "This file holds several keys:"
        echo "$entries"
        read -r -p "Which one is for Zinc Cast? " key_alias
        grep -qxF -- "$key_alias" <<<"$entries" || die "there is no key named $key_alias."
    fi
    key_password="$password"
    if ! key_opens; then
        hidden key_password "Password of the key \"$key_alias\" itself: "
        key_opens || die "that password doesn't open the key."
    fi
    check_key
}

make_key() {
    local again name dn new
    mkdir -p "$(dirname "$key_file")"
    echo
    echo "Choose a password of at least 12 characters and save it in a password manager now."
    echo "Nobody can read it back later: not from the key, not from this script."
    while :; do
        hidden password "New password (nothing shows while you type): "
        if [ ${#password} -lt 12 ]; then
            echo "That is shorter than 12 characters."
            continue
        fi
        # Java's tools don't agree on other letters, and a key that one of them can't open is lost.
        if LC_ALL=C grep -q '[^ -~]' <<<"$password"; then
            echo "Use only plain English letters, digits, signs and spaces."
            continue
        fi
        hidden again "The same password again: "
        [ "$password" != "$again" ] || break
        echo "The two weren't the same."
    done
    again=
    echo "The key carries a name that others can read, such as your developer name."
    read -r -p "Name for the key [Zinc Cast]: " name
    dn="CN=$(sed 's/[\\,+"<>;=#]/\\&/g' <<<"${name:-Zinc Cast}")"
    key_alias=upload
    # Made under a new name first. Linking it to its real name fails when that name is taken, so an
    # existing file can't be replaced.
    new="$key_file.new.$$"
    [ ! -e "$new" ] || die "$new exists already. It was not touched."
    java_tool keytool -genkeypair -keystore "$new" -storetype PKCS12 -alias "$key_alias" \
        -keyalg RSA -keysize 4096 -sigalg SHA256withRSA -validity 10950 -dname "$dn" \
        -storepass:file <(printf '%s\n' "$password") || die "the key could not be made."
    ln "$new" "$key_file" || die "$key_file exists already. It was not touched; the new key is $new."
    unlink "$new"
    chmod 400 "$key_file"
    key_password="$password"
    key_opens || die "the new key can't be opened again. Don't use $key_file."
    check_key
    echo
    echo "Your new upload key: $key_file"
    echo "BACK IT UP NOW: copy that file to a USB stick or another safe place, and keep the password somewhere else."
    echo "Never put it in the project folder, on GitHub, in a chat or in a mail."
    ask "Have you saved the password and a copy of the key?" ||
        die "do that first, then run this again. The key stays where it is."
}

step "Your upload key"
make_new=false
if [ -e "$default_key" ]; then
    read -r -e -p "Key file [$default_key]: " key_file
    key_file="${key_file:-$default_key}"
elif ask "Do you already have an upload key for Zinc Cast?"; then
    read -r -e -p "Key file: " key_file
    [ -n "$key_file" ] || die "no key file was given."
else
    echo "A new one will be made at $default_key."
    ask "Make it?" || die "no key, so nothing was built."
    key_file="$default_key"
    make_new=true
fi
key_file="$(realpath -m -- "${key_file/#\~/$HOME}")"
case "$key_file" in
    "$root"/*) die "that is inside the project folder, where it could end up on GitHub. Move it out first." ;;
esac
if $make_new; then
    make_key
else
    [ -f "$key_file" ] || die "there is no file $key_file."
    use_key
fi
echo "Key \"$key_alias\", certificate SHA-256: $cert_sha256"

# ---- build, unsigned
"$root/scripts/build-app.sh" --release
aab_in="$root/android/app/build/outputs/bundle/release/app-release.aab"
apk_in="$root/android/app/build/outputs/apk/release/app-release-unsigned.apk"
for f in "$aab_in" "$apk_in"; do
    [ -f "$f" ] || die "Gradle finished but $f is missing."
done
# Play refuses apps whose libraries don't fit phones with 16 KB memory pages.
"$build_tools/zipalign" -c -P 16 4 "$apk_in" || die "the .apk isn't aligned for 16 KB memory pages."

# ---- sign
step "Signing"
out="$out_root/${version}_${code}_$(date +%Y%m%d-%H%M%S)"
mkdir -p "$out_root"
mkdir "$out"
aab="$out/zinc-cast-$version.aab"
apk="$out/zinc-cast-$version.apk"
log="$(java_tool jarsigner -sigalg SHA256withRSA -digestalg SHA-256 -keystore "$key_file" \
    -storepass:file <(printf '%s\n' "$password") -keypass:file <(printf '%s\n' "$key_password") \
    -signedjar "$aab" "$aab_in" "$key_alias" 2>&1)" ||
    { echo "$log"; die "the bundle could not be signed."; }
"$build_tools/apksigner" sign --ks "$key_file" --ks-key-alias "$key_alias" --v4-signing-enabled false \
    --ks-pass file:<(printf '%s\n' "$password") --key-pass file:<(printf '%s\n' "$key_password") \
    --out "$apk" "$apk_in" || die "the .apk could not be signed."
password=
key_password=

# ---- check both files, without the key
want="$(tr -d ':' <<<"$cert_sha256" | tr '[:upper:]' '[:lower:]')"
java_tool jarsigner -verify "$aab" | grep -q '^jar verified' || die "the signature of the bundle is not valid."
java_tool keytool -printcert -jarfile "$aab" | grep -q "SHA256: $cert_sha256" || die "the bundle doesn't carry your key's signature."
"$build_tools/apksigner" verify --print-certs "$apk" | grep -q "SHA-256 digest: $want" ||
    die "the .apk doesn't carry your key's signature."
cp "$root/android/app/build/outputs/mapping/release/mapping.txt" "$out/" # turns crash reports back into names
(cd "$out" && sha256sum -- *.aab *.apk >SHA256SUMS)

echo
echo "Done. Version $version ($code), in $out"
echo "  $(basename "$aab")   upload this one in Play Console"
echo "  $(basename "$apk")   try this one on your phone first"
echo
echo "Google signs the version that people get from Play with its own key (Play App Signing). So remove the .apk"
echo "from your phone before you install Zinc Cast from Play; its playlists and settings go with it."
