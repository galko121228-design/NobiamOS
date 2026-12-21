#!/bin/sh
# For an unpacked source ZIP. Repository clones should use git submodule update instead.
set -eu
root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cpp="$root/app/src/main/cpp"
command -v git >/dev/null || { echo 'Git is required.' >&2; exit 1; }
[ -f "$cpp/CMakeLists.txt" ] || { echo 'Run this from a complete Nobiam Hub source ZIP.' >&2; exit 1; }
if [ -e "$root/.git" ]; then
    echo 'Git checkout detected. Use: git submodule update --init --recursive' >&2
    exit 1
fi

# These are the gitlinks in galko121228-design/NobiamHub at the time of packaging.
fetch_dep() (
    name=$1; url=$2; commit=$3; required=$4
    dest="$cpp/$name"
    if [ -f "$dest/$required" ]; then
        printf 'Keeping existing %s checkout.\n' "$name"
        exit 0
    fi
    if [ -L "$dest" ] || { [ -e "$dest" ] && [ ! -d "$dest" ]; }; then
        printf 'Refusing to replace %s.\n' "$dest" >&2; exit 1
    fi
    if [ -d "$dest" ] && [ -n "$(ls -A "$dest")" ]; then
        printf 'Refusing to replace nonempty %s.\n' "$dest" >&2; exit 1
    fi
    temp=$(mktemp -d "$cpp/.native-dep.XXXXXX")
    trap 'rm -rf "$temp"' 0
    trap 'exit 1' HUP INT TERM
    git -C "$temp" init -q
    git -C "$temp" remote add origin "$url"
    git -C "$temp" fetch -q --depth 1 origin "$commit"
    [ "$(git -C "$temp" rev-parse FETCH_HEAD)" = "$commit" ]
    git -C "$temp" -c advice.detachedHead=false checkout -q --detach FETCH_HEAD
    if [ "$name" = libHttpClient ]; then
        # Android needs the External checkouts, not DirectX samples or OpenSSL's own test fixtures.
        git -C "$temp" submodule update --init --depth 1 --jobs 4 -- \
            External/asio External/curl External/openssl External/websocketpp External/zlib
    else
        git -C "$temp" submodule update --init --recursive --depth 1 --jobs 4
    fi
    [ -f "$temp/$required" ]
    if [ -d "$dest" ]; then rmdir "$dest"; fi
    mv "$temp" "$dest"
    printf 'Fetched %s at %s.\n' "$name" "$commit"
)

fetch_dep libHttpClient https://github.com/microsoft/libHttpClient.git \
    f8ae1d9cf931d9d55542865eee395adca5bdbe41 Build/libHttpClient.Android/CMakeLists.txt
fetch_dep preloader https://github.com/galko121228-design/preloader-android.git \
    cd438c93bbe5611e7aa15c07148422ebd5841dfb CMakeLists.txt
