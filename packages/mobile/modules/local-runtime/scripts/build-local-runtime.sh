#!/usr/bin/env bash
set -euo pipefail

output_dir=${1:?output directory required}
repo_dir=$(cd "$(dirname "$0")/../../../../.." && pwd)
commit=30462e6943727d2d11e4a73044ead165ce9876a0
ndk_home=${ANDROID_NDK_HOME:-}
if [ -z "$ndk_home" ]; then
  sdk_root=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
  if [ -z "$sdk_root" ] || [ ! -d "$sdk_root/ndk" ]; then
    echo "Android NDK is required to build the on-device Linux runtime" >&2
    exit 1
  fi
  ndk_home=$(find "$sdk_root/ndk" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)
fi
go_bin=$(node "$(dirname "$0")/ensure-go.mjs")

rm -rf "$output_dir"
mkdir -p "$output_dir/assets" "$output_dir/jniLibs/arm64-v8a"
(
  cd "$repo_dir/backend"
  GOOS=linux GOARCH=arm64 CGO_ENABLED=0 "$go_bin" build -trimpath -ldflags='-s -w' -o "$output_dir/assets/ao-linux-arm64" ./cmd/ao
)

source_dir="$output_dir/tawc-source"
git init -q "$source_dir"
git -C "$source_dir" remote add origin https://github.com/wmww/tawc.git
git -C "$source_dir" fetch -q --depth=1 origin "$commit"
git -C "$source_dir" checkout -q --detach FETCH_HEAD
actual_commit=$(git -C "$source_dir" rev-parse HEAD)
if [ "$actual_commit" != "$commit" ]; then
  echo "TAWCROOT source commit mismatch: $actual_commit" >&2
  exit 1
fi

case "$(uname -s)" in
  Linux) ndk_host=linux-x86_64 ;;
  Darwin) ndk_host=darwin-x86_64 ;;
  *) echo "Build the Android runtime on Linux or macOS" >&2; exit 1 ;;
esac
ANDROID_NDK_HOME="$ndk_home" make -s --no-print-directory -C "$source_dir/tawcroot" ABI=aarch64 NDK_BIN="$ndk_home/toolchains/llvm/prebuilt/$ndk_host/bin" OUT="$output_dir/tawcroot-build" tawcroot
cp "$output_dir/tawcroot-build/libtawcroot.so" "$output_dir/jniLibs/arm64-v8a/libtawcroot.so"
cp "$source_dir/LICENSE.MIT" "$output_dir/assets/tawcroot-LICENSE.MIT"
printf '%s\n' "$commit" > "$output_dir/assets/tawcroot-source-commit"
rm -rf "$source_dir" "$output_dir/tawcroot-build"
