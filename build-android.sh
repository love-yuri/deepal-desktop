#!/usr/bin/env bash

set -Eeuo pipefail

ROOT_DIR="$(CDPATH= cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
BUILD_ROOT="$ROOT_DIR/build"
DEPS_ROOT="$BUILD_ROOT/android-deps"
DOWNLOADS_DIR="$DEPS_ROOT/downloads"
SOURCES_DIR="$DEPS_ROOT/src"
ABI="arm64-v8a"
API_LEVEL="33"
MERGE_TOOL="$ROOT_DIR/deepal-amap/merge.py"
USE_AMAP=false
if [[ -f "$MERGE_TOOL" ]]; then
  USE_AMAP=true
fi
KOTLIN_VERSION="2.2.21"
KOTLIN_SHA256="a623871f1cd9c938946948b70ef9170879f0758043885bbd30c32f024e511714"

usage() {
  cat <<'USAGE'
Usage: ./build-android.sh [-Abi ABI] [-ApiLevel API_LEVEL] [-no-amap | --no-amap]

Build and install deepal-desktop. Auto-detect deepal-amap unless -no-amap is set.
USAGE
}

step() {
  printf '[BUILD] %s\n' "$*" >&2
}

die() {
  printf '[ERROR] %s\n' "$*" >&2
  exit 1
}

require_command() {
  command -v "$1" >/dev/null 2>&1 || die "$1 is required in PATH."
}

canonical_path() {
  if [[ -d "$1" ]]; then
    (CDPATH= cd -- "$1" && pwd -P)
  else
    realpath -- "$1"
  fi
}

while (($# > 0)); do
  case "$1" in
    -Abi|--abi)
      (($# >= 2)) || die "$1 requires a value."
      ABI="$2"
      shift 2
      ;;
    -ApiLevel|--api-level)
      (($# >= 2)) || die "$1 requires a value."
      API_LEVEL="$2"
      shift 2
      ;;
    -no-amap|--no-amap)
      USE_AMAP=false
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      die "Unknown argument: $1"
      ;;
  esac
done

[[ "$ABI" =~ ^(arm64-v8a|armeabi-v7a|x86_64|x86)$ ]] || die "Unsupported Android ABI: $ABI"
[[ "$API_LEVEL" =~ ^[0-9]+$ ]] || die "API level must be an integer: $API_LEVEL"

APP_BUILD_DIR="$BUILD_ROOT/android-$ABI-api$API_LEVEL"
PKG_DIR="$BUILD_ROOT/android-package-$ABI"
OUT_DIR="$ROOT_DIR/output/android"
APK="$OUT_DIR/deepal-desktop.apk"
if [[ "$USE_AMAP" == true ]]; then
  [[ "$ABI" == arm64-v8a ]] || die 'AMap + CarLink requires arm64-v8a. Use --no-amap for other ABIs.'
  require_command python3
  step "Checking AMap, CarLink and SR inputs ..."
  python3 -I "$MERGE_TOOL" --check-inputs
  APK="$OUT_DIR/deepal-desktop-amap.apk"
else
  step "Building standalone desktop."
fi
DEPS_PREFIX="$DEPS_ROOT/$ABI/install"

find_android_sdk() {
  local candidate
  local candidates=(
    "${ANDROID_HOME:-}"
    "${ANDROID_SDK_ROOT:-}"
    "${HOME:-}/Android/Sdk"
    "${HOME:-}/.android/sdk"
    "/opt/android-sdk"
  )
  for candidate in "${candidates[@]}"; do
    if [[ -n "$candidate" && -d "$candidate/platforms" && -d "$candidate/build-tools" ]]; then
      canonical_path "$candidate"
      return 0
    fi
  done
  return 1
}

find_android_ndk() {
  local sdk="$1"
  local candidate
  local candidates=(
    "${ANDROID_NDK_HOME:-}"
    "${ANDROID_NDK_ROOT:-}"
    "${ANDROID_NDK:-}"
    "/opt/android-ndk"
    "$sdk/ndk-bundle"
  )
  for candidate in "${candidates[@]}"; do
    if [[ -n "$candidate" && -f "$candidate/build/cmake/android.toolchain.cmake" ]]; then
      canonical_path "$candidate"
      return 0
    fi
  done
  if [[ -d "$sdk/ndk" ]]; then
    while IFS= read -r candidate; do
      if [[ -f "$candidate/build/cmake/android.toolchain.cmake" ]]; then
        canonical_path "$candidate"
        return 0
      fi
    done < <(find "$sdk/ndk" -mindepth 1 -maxdepth 1 -type d -print | sort -Vr)
  fi
  return 1
}

find_platform_jar() {
  local sdk="$1"
  local minimum="$2"
  local level path
  local selected=""
  local selected_level=0
  for path in "$sdk"/platforms/android-*; do
    [[ -f "$path/android.jar" ]] || continue
    level="${path##*/android-}"
    [[ "$level" =~ ^[0-9]+$ ]] || continue
    if ((level >= minimum && level > selected_level)); then
      selected="$path/android.jar"
      selected_level="$level"
    fi
  done
  [[ -n "$selected" ]] || return 1
  canonical_path "$selected"
}

find_build_tools() {
  local sdk="$1"
  local path version
  local selected=""
  local selected_version=""
  for path in "$sdk"/build-tools/*; do
    [[ -d "$path" ]] || continue
    version="${path##*/}"
    [[ "$version" =~ ^[0-9]+(\.[0-9]+)+$ ]] || continue
    [[ -x "$path/aapt2" && -x "$path/d8" && -x "$path/zipalign" && -x "$path/apksigner" ]] || continue
    if [[ -z "$selected_version" ]] || [[ "$(printf '%s\n%s\n' "$selected_version" "$version" | sort -V | tail -n 1)" == "$version" ]]; then
      selected="$path"
      selected_version="$version"
    fi
  done
  [[ -n "$selected" ]] || return 1
  canonical_path "$selected"
}

find_jdk() {
  local candidate keytool_path java_path
  local candidates=("${JAVA_HOME:-}" "${HOME:-}/.jdks" "/usr/lib/jvm/default-java")
  for candidate in "${candidates[@]}"; do
    [[ -n "$candidate" ]] || continue
    if [[ -x "$candidate/bin/java" && -x "$candidate/bin/keytool" ]]; then
      canonical_path "$candidate"
      return 0
    fi
    if [[ -d "$candidate" ]]; then
      while IFS= read -r java_path; do
        keytool_path="$(dirname "$java_path")/keytool"
        if [[ -x "$java_path" && -x "$keytool_path" ]]; then
          canonical_path "$(dirname "$(dirname "$java_path")")"
          return 0
        fi
      done < <(find "$candidate" -mindepth 2 -maxdepth 3 -type f -name java -executable -print 2>/dev/null)
    fi
  done
  if command -v java >/dev/null 2>&1 && command -v keytool >/dev/null 2>&1; then
    java_path="$(readlink -f "$(command -v java)")"
    canonical_path "$(dirname "$(dirname "$java_path")")"
    return 0
  fi
  return 1
}

sha256_file() {
  sha256sum "$1" | awk '{print $1}'
}

download_file() {
  local url="$1"
  local output="$2"
  local part="$output.part"
  local attempt code
  local curl_args
  [[ -s "$output" ]] && return 0
  mkdir -p "$(dirname "$output")"
  for ((attempt = 1; attempt <= 40; attempt++)); do
    curl_args=(-4 -fsSL --connect-timeout 30 --speed-limit 512 --speed-time 20 --max-time 300)
    [[ -s "$part" ]] && curl_args+=(-C -)
    if curl "${curl_args[@]}" -o "$part" "$url"; then
      if [[ -s "$part" ]]; then
        mv -f "$part" "$output"
        return 0
      fi
    else
      code=$?
      if [[ "$code" == 33 || "$code" == 36 ]]; then
        rm -f "$part"
      fi
    fi
    step "Download attempt $attempt interrupted; retrying ..."
    sleep 2
  done
  rm -f "$part"
  die "Download failed after 40 attempts: $url"
}

get_source() {
  local name="$1"
  local url="$2"
  local archive_name="$3"
  local archive="$DOWNLOADS_DIR/$archive_name"
  local dest="$SOURCES_DIR/$name"
  local extract entry_count entry
  [[ -d "$dest" ]] && { printf '%s\n' "$dest"; return; }
  mkdir -p "$DOWNLOADS_DIR" "$SOURCES_DIR"
  [[ -f "$archive" ]] || { step "Downloading $name ..."; download_file "$url" "$archive"; }
  extract="$SOURCES_DIR/$name.extract"
  rm -rf "$extract"
  mkdir -p "$extract"
  step "Extracting $name ..."
  tar -xzf "$archive" -C "$extract"
  shopt -s nullglob
  local entries=("$extract"/*)
  shopt -u nullglob
  entry_count="${#entries[@]}"
  if [[ "$entry_count" == 1 && -d "${entries[0]}" ]]; then
    entry="${entries[0]}"
    mv "$entry" "$dest"
    rmdir "$extract"
  else
    mv "$extract" "$dest"
  fi
  printf '%s\n' "$dest"
}

build_cmake_package() {
  local name="$1"
  local source_dir="$2"
  local prefix="$3"
  shift 3
  local build_dir="$DEPS_ROOT/build/$name-$ABI"
  step "Configuring $name ..."
  cmake -S "$source_dir" -B "$build_dir" -G Ninja \
    "-DCMAKE_TOOLCHAIN_FILE=$NDK_TOOLCHAIN" \
    "-DANDROID_ABI=$ABI" \
    "-DANDROID_PLATFORM=android-$API_LEVEL" \
    -DCMAKE_BUILD_TYPE=Release \
    "-DCMAKE_INSTALL_PREFIX=$prefix" \
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
    -DBUILD_SHARED_LIBS=OFF \
    -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
    "-DCMAKE_MAKE_PROGRAM=$NINJA" "$@"
  step "Building $name ..."
  cmake --build "$build_dir" --parallel
  step "Installing $name ..."
  cmake --install "$build_dir"
}

deps_ready() {
  [[ -f "$DEPS_PREFIX/lib/libfreetype.a" \
    && -f "$DEPS_PREFIX/lib/libjpeg.a" \
    && -f "$DEPS_PREFIX/lib/libexpat.a" \
    && -f "$DEPS_PREFIX/lib/libz.a" \
    && -f "$DEPS_PREFIX/include/vulkan/vulkan.h" \
    && -f "$DEPS_PREFIX/lib/cmake/expat-2.7.1/expat-config.cmake" ]] || return 1
  [[ -f "$DEPS_PREFIX/lib/libpng.a" || -f "$DEPS_PREFIX/lib/libpng16.a" ]]
}

build_deps() {
  local zlib_src freetype_src png_src jpeg_src expat_src vulkan_src include_dir dir_name from to
  step "Building Android dependencies into $DEPS_PREFIX ..."
  mkdir -p "$DEPS_PREFIX"
  zlib_src="$(get_source zlib 'https://github.com/madler/zlib/releases/download/v1.3.1/zlib-1.3.1.tar.gz' zlib-1.3.1.tar.gz)"
  build_cmake_package zlib "$zlib_src" "$DEPS_PREFIX" \
    -DZLIB_BUILD_EXAMPLES=OFF -DZLIB_BUILD_TESTING=OFF

  freetype_src="$(get_source freetype 'https://github.com/freetype/freetype/archive/refs/tags/VER-2-13-3.tar.gz' freetype-2.13.3.tar.gz)"
  build_cmake_package freetype "$freetype_src" "$DEPS_PREFIX" \
    -DFT_DISABLE_ZLIB=ON -DFT_DISABLE_BZIP2=ON -DFT_DISABLE_PNG=ON \
    -DFT_DISABLE_HARFBUZZ=ON -DFT_DISABLE_BROTLI=ON

  png_src="$(get_source libpng 'https://github.com/pnggroup/libpng/archive/refs/tags/v1.6.47.tar.gz' libpng-1.6.47.tar.gz)"
  build_cmake_package libpng "$png_src" "$DEPS_PREFIX" \
    -DPNG_SHARED=OFF -DPNG_STATIC=ON -DPNG_TESTS=OFF -DPNG_TOOLS=OFF \
    -DPNG_FRAMEWORK=OFF "-DZLIB_INCLUDE_DIR=$DEPS_PREFIX/include" \
    "-DZLIB_LIBRARY=$DEPS_PREFIX/lib/libz.a"

  jpeg_src="$(get_source libjpeg-turbo 'https://github.com/libjpeg-turbo/libjpeg-turbo/archive/refs/tags/3.1.0.tar.gz' libjpeg-turbo-3.1.0.tar.gz)"
  build_cmake_package libjpeg-turbo "$jpeg_src" "$DEPS_PREFIX" \
    -DENABLE_SHARED=OFF -DENABLE_STATIC=ON -DWITH_SIMD=OFF \
    -DWITH_TURBOJPEG=OFF -DWITH_TOOLS=OFF -DWITH_TESTS=OFF

  expat_src="$(get_source expat 'https://github.com/libexpat/libexpat/archive/refs/tags/R_2_7_1.tar.gz' expat-2.7.1.tar.gz)"
  build_cmake_package expat "$expat_src/expat" "$DEPS_PREFIX" \
    -DEXPAT_SHARED_LIBS=OFF -DEXPAT_BUILD_TOOLS=OFF -DEXPAT_BUILD_TESTS=OFF \
    -DEXPAT_BUILD_EXAMPLES=OFF -DEXPAT_BUILD_DOCS=OFF -DEXPAT_BUILD_PKGCONFIG=OFF

  vulkan_src="$(get_source vulkan-headers 'https://github.com/KhronosGroup/Vulkan-Headers/archive/refs/tags/v1.4.363.tar.gz' vulkan-headers-1.4.363.tar.gz)"
  include_dir="$DEPS_PREFIX/include"
  mkdir -p "$include_dir"
  for dir_name in vulkan vk_video; do
    from="$vulkan_src/include/$dir_name"
    to="$include_dir/$dir_name"
    if [[ -d "$from" ]]; then
      rm -rf "$to"
      cp -a "$from" "$to"
    fi
  done
  deps_ready || die "Android dependencies are incomplete after build: $DEPS_PREFIX"
}

find_kotlin_home() {
  local candidate bin_dir home
  if [[ -n "${KOTLIN_HOME:-}" && -f "$KOTLIN_HOME/lib/kotlin-compiler.jar" ]]; then
    canonical_path "$KOTLIN_HOME"
    return 0
  fi
  if [[ -n "${KOTLINC:-}" ]]; then
    candidate="$KOTLINC"
    if [[ -d "$candidate" && -f "$candidate/lib/kotlin-compiler.jar" ]]; then
      canonical_path "$candidate"
      return 0
    fi
    if [[ -f "$candidate" || -x "$(command -v "$candidate" 2>/dev/null || true)" ]]; then
      bin_dir="$(dirname "$candidate")"
      [[ "${bin_dir##*/}" == bin ]] || bin_dir="$(dirname "$(readlink -f "$candidate")")"
      home="$(dirname "$bin_dir")"
      [[ -f "$home/lib/kotlin-compiler.jar" ]] && { canonical_path "$home"; return 0; }
    fi
  fi
  if command -v kotlinc >/dev/null 2>&1; then
    bin_dir="$(dirname "$(readlink -f "$(command -v kotlinc)")")"
    home="$(dirname "$bin_dir")"
    [[ -f "$home/lib/kotlin-compiler.jar" ]] && { canonical_path "$home"; return 0; }
  fi
  return 1
}

install_kotlin_compiler() {
  local kotlin_dir="$BUILD_ROOT/kotlin-$KOTLIN_VERSION"
  local kotlin_home="$kotlin_dir/kotlinc"
  local archive="$kotlin_dir/kotlin-compiler-$KOTLIN_VERSION.zip"
  local url="https://github.com/JetBrains/kotlin/releases/download/v$KOTLIN_VERSION/kotlin-compiler-$KOTLIN_VERSION.zip"
  local hash
  if [[ -f "$kotlin_home/lib/kotlin-compiler.jar" ]]; then
    printf '%s\n' "$kotlin_home"
    return
  fi
  mkdir -p "$kotlin_dir"
  if [[ -f "$archive" ]]; then
    hash="$(sha256_file "$archive")"
  else
    hash=""
  fi
  if [[ "$hash" != "$KOTLIN_SHA256" ]]; then
    step "Downloading Kotlin compiler $KOTLIN_VERSION ..."
    rm -f "$archive"
    download_file "$url" "$archive"
    hash="$(sha256_file "$archive")"
    [[ "$hash" == "$KOTLIN_SHA256" ]] || die "Kotlin compiler checksum mismatch"
  fi
  step "Extracting Kotlin compiler ..."
  unzip -q -o "$archive" -d "$kotlin_dir"
  [[ -f "$kotlin_home/lib/kotlin-compiler.jar" ]] || die "Kotlin compiler not found after extracting $archive"
  printf '%s\n' "$kotlin_home"
}

compile_kotlin() {
  local activity_jar="$1"
  local car_jar="$(dirname "$PLATFORM_JAR")/optional/android.car.jar"
  local compile_path="$PLATFORM_JAR:$car_jar"
  local kotlin_home external lib_dir stdlib compiler_cp source
  [[ -f "$car_jar" ]] || die "Android Automotive SDK stubs missing: $car_jar"
  mapfile -d '' KOTLIN_SOURCES < <(find "$ROOT_DIR/android/kotlin" -type f -name '*.kt' -print0)
  ((${#KOTLIN_SOURCES[@]} > 0)) || die "No Kotlin sources found under $ROOT_DIR/android/kotlin"

  external=""
  if [[ -n "${KOTLINC:-}" ]]; then
    if [[ -x "$KOTLINC" ]]; then
      external="$KOTLINC"
    elif command -v "$KOTLINC" >/dev/null 2>&1; then
      external="$(command -v "$KOTLINC")"
    fi
  elif command -v kotlinc >/dev/null 2>&1; then
    external="$(command -v kotlinc)"
  fi
  if [[ -n "$external" ]]; then
    step "Compiling Kotlin sources ..."
    "$external" "${KOTLIN_SOURCES[@]}" -jvm-target 17 -cp "$compile_path" \
      -no-reflect -include-runtime -d "$activity_jar"
    return
  fi

  if kotlin_home="$(find_kotlin_home)"; then
    :
  else
    kotlin_home="$(install_kotlin_compiler)"
  fi
  lib_dir="$kotlin_home/lib"
  stdlib="$lib_dir/kotlin-stdlib.jar"
  compiler_cp="$lib_dir/kotlin-compiler.jar:$stdlib:$lib_dir/kotlin-reflect.jar:$lib_dir/kotlinx-coroutines-core-jvm.jar:$lib_dir/annotations-13.0.jar"
  step "Compiling Kotlin sources ..."
  "$JAVA" -cp "$compiler_cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -kotlin-home "$kotlin_home" -no-stdlib -no-reflect -jvm-target 17 \
    -cp "$compile_path:$stdlib" -include-runtime -d "$activity_jar" \
    "${KOTLIN_SOURCES[@]}"
}

build_app() {
  local toolchain="$ROOT_DIR/cmake/android-toolchain.cmake"
  step "Configuring deepal-desktop for Android ($ABI) ..."
  cmake -S "$ROOT_DIR" -B "$APP_BUILD_DIR" -G Ninja \
    "-DCMAKE_TOOLCHAIN_FILE=$toolchain" "-DANDROID_ABI=$ABI" \
    "-DANDROID_PLATFORM=android-$API_LEVEL" -DCMAKE_BUILD_TYPE=Release \
    -DBUILD_TESTING=OFF
  step "Building libdeepal_desktop.so ..."
  cmake --build "$APP_BUILD_DIR" --target deepal-desktop --parallel
}

package_apk() {
  local lib
  local adb_lib="$ROOT_DIR/android/third_party/adb/$ABI/libadb.so"
  local llvm_strip
  local activity_jar="$PKG_DIR/activity.jar"
  local dex_dir="$PKG_DIR/dex"
  local classes_dex="$dex_dir/classes.dex"
  local res_zip="$PKG_DIR/res.zip"
  local base_apk="$PKG_DIR/base.apk"
  local unaligned="$PKG_DIR/unaligned.apk"
  local aligned="$PKG_DIR/aligned.apk"
  local kotlin_home
  local keystore="${KEYSTORE:-$HOME/.android/debug.keystore}"
  local resources_dir="$ROOT_DIR/resources"
  local resource_file relative

  [[ -f "$adb_lib" ]] || die "Local ADB binary not found for $ABI: $adb_lib"
  mkdir -p "$PKG_DIR" "$OUT_DIR"
  llvm_strip="$(find "$NDK/toolchains/llvm/prebuilt" -type f \( -name llvm-strip -o -name llvm-objcopy \) -executable -print -quit 2>/dev/null || true)"
  if [[ -z "$llvm_strip" ]]; then
    llvm_strip="$(command -v llvm-strip || command -v llvm-objcopy || true)"
  fi
  [[ -n "$llvm_strip" ]] || die "LLVM strip tool not found; refusing to package native debug symbols."
  for lib in libdeepal_desktop.so libdeepal_host.so; do
    [[ -f "$APP_BUILD_DIR/$lib" ]] || die "Native library not found: $APP_BUILD_DIR/$lib"
    cp -f "$APP_BUILD_DIR/$lib" "$PKG_DIR/$lib"
    "$llvm_strip" --strip-unneeded "$PKG_DIR/$lib"
  done

  if [[ ! -f "$keystore" ]]; then
    step "Generating Android debug keystore ..."
    mkdir -p "$(dirname "$keystore")"
    "$KEYTOOL" -genkeypair -keystore "$keystore" -alias androiddebugkey \
      -storepass android -keypass android -keyalg RSA -keysize 2048 \
      -validity 10000 -dname 'CN=Android Debug,O=Android,C=US'
  fi
  if [[ "$USE_AMAP" == true ]]; then
    kotlin_home="$(find_kotlin_home)" || kotlin_home="$(install_kotlin_compiler)"
    KOTLIN_HOME="$kotlin_home" python3 -I -u "$MERGE_TOOL" --keystore "$keystore" --output "$APK"
    return
  fi

  rm -f "$activity_jar"
  compile_kotlin "$activity_jar"
  rm -rf "$dex_dir"
  mkdir -p "$dex_dir"
  step "Converting bytecode to DEX ..."
  if ! "$D8" --min-api "$API_LEVEL" --lib "$PLATFORM_JAR" --output "$dex_dir" "$activity_jar" \
    >"$PKG_DIR/d8.log" 2>&1; then
    tail -n 40 "$PKG_DIR/d8.log" >&2
    die "d8 failed; full log: $PKG_DIR/d8.log"
  fi
  [[ -f "$classes_dex" ]] || die "d8 did not produce classes.dex"

  step "Compiling and linking Android resources ..."
  rm -f "$res_zip" "$base_apk"
  "$AAPT2" compile --dir "$ROOT_DIR/android/res" -o "$res_zip"
  "$AAPT2" link -I "$PLATFORM_JAR" --manifest "$ROOT_DIR/android/AndroidManifest.xml" \
    --min-sdk-version "$API_LEVEL" --target-sdk-version 34 -o "$base_apk" "$res_zip"

  step "Adding classes.dex, native library and assets ..."
  cp -f "$base_apk" "$unaligned"
  rm -rf "$PKG_DIR/staging"
  mkdir -p "$PKG_DIR/staging/lib/$ABI"
  cp -f "$classes_dex" "$PKG_DIR/staging/classes.dex"
  cp -f "$PKG_DIR/libdeepal_desktop.so" "$PKG_DIR/libdeepal_host.so" "$adb_lib" "$PKG_DIR/staging/lib/$ABI/"
  if [[ "$ABI" == arm64-v8a ]]; then
    cp -f "$PKG_DIR/libddsc.so" "$PKG_DIR/staging/lib/$ABI/libddsc.so"
  fi
  if [[ -d "$resources_dir" ]]; then
    while IFS= read -r -d '' resource_file; do
      case "${resource_file##*/}" in
        map-light.png|map-dark.png|map-route-light.png|map-route-dark.png) continue ;;
      esac
      relative="${resource_file#"$resources_dir/"}"
      mkdir -p "$PKG_DIR/staging/assets/resources/$(dirname "$relative")"
      cp -f "$resource_file" "$PKG_DIR/staging/assets/resources/$relative"
    done < <(find "$resources_dir" -type f -print0)
  fi
  (
    cd "$PKG_DIR/staging"
    zip -q -0 "$unaligned" classes.dex "lib/$ABI/"*.so
    if [[ -d assets/resources ]]; then
      zip -q -0 -r "$unaligned" assets/resources
    fi
  )

  step "Aligning APK ..."
  rm -f "$aligned"
  "$ZIPALIGN" -p -f 4 "$unaligned" "$aligned"

  step "Signing APK ..."
  "$APKSIGNER" sign --ks "$keystore" --ks-key-alias androiddebugkey \
    --ks-pass pass:android --key-pass pass:android --v4-signing-enabled false \
    --out "$PKG_DIR/signed.apk" "$aligned"
  "$APKSIGNER" verify --verbose "$PKG_DIR/signed.apk"
  mv -f "$PKG_DIR/signed.apk" "$APK"
  step "APK: $APK"
}

install_and_verify() {
  local apk="$1"
  local package_name installed_apk_path local_sha256 device_sha256 serial
  local device_args=()
  require_command adb
  [[ -f "$apk" ]] || die "Android build completed without producing $apk"
  package_name="$("$AAPT2" dump packagename "$apk")"
  [[ -n "$package_name" ]] || die "Could not read package name from $apk"
  if [[ -n "${ANDROID_SERIAL:-}" ]]; then
    serial="$ANDROID_SERIAL"
    device_args=(-s "$serial")
  else
    mapfile -t connected_devices < <(adb devices | awk 'NR > 1 && $2 == "device" { print $1 }')
    if ((${#connected_devices[@]} == 0)); then
      die "No connected Android device is available for APK installation."
    elif ((${#connected_devices[@]} > 1)); then
      die "Multiple Android devices are connected; set ANDROID_SERIAL."
    fi
    device_args=(-s "${connected_devices[0]}")
  fi
  step "Installing $apk ..."
  adb "${device_args[@]}" install -r "$apk"
  installed_apk_path="$(adb "${device_args[@]}" shell pm path "$package_name" | sed -n 's/^package://p' | tr -d '\r' | head -n 1)"
  [[ -n "$installed_apk_path" ]] || die "Package $package_name was not found after installation."
  local_sha256="$(sha256_file "$apk")"
  device_sha256="$(adb "${device_args[@]}" shell sha256sum "$installed_apk_path" | tr -d '\r' | awk 'NR == 1 { print $1 }')"
  [[ -n "$device_sha256" ]] || die "Could not calculate the installed APK SHA-256 on the device."
  printf '[BUILD] Local APK SHA-256:   %s\n' "$local_sha256"
  printf '[BUILD] Device APK SHA-256:  %s\n' "$device_sha256"
  [[ "$local_sha256" == "$device_sha256" ]] || die 'APK SHA-256 mismatch after installation.'
}

require_command cmake
require_command ninja
require_command curl
require_command tar
require_command unzip
require_command zip
require_command sha256sum

SDK="$(find_android_sdk)" || die 'Android SDK not found. Set ANDROID_HOME or install Android SDK platforms/build-tools.'
NDK="$(find_android_ndk "$SDK")" || die 'Android NDK not found. Set ANDROID_NDK_HOME or install NDK r30+.'
minimum_platform="$API_LEVEL"
((minimum_platform < 34)) && minimum_platform=34
PLATFORM_JAR="$(find_platform_jar "$SDK" "$minimum_platform")" || die "No Android platform >= android-$minimum_platform with android.jar was found in $SDK/platforms."
BUILD_TOOLS="$(find_build_tools "$SDK")" || die "No usable Linux Android build-tools were found in $SDK/build-tools."
AAPT2="$BUILD_TOOLS/aapt2"
D8="$BUILD_TOOLS/d8"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"
JDK="$(find_jdk)" || die 'JDK 17+ not found. Set JAVA_HOME to a JDK installation.'
JAVA="$JDK/bin/java"
KEYTOOL="$JDK/bin/keytool"
NINJA="$(command -v ninja)"
NDK_TOOLCHAIN="$NDK/build/cmake/android.toolchain.cmake"
export JAVA_HOME="$JDK"
export ANDROID_HOME="$SDK"
export ANDROID_SDK_ROOT="$SDK"
export ANDROID_NDK_HOME="$NDK"
export PATH="$JDK/bin:$PATH"

step "Root: $ROOT_DIR"
step "SDK: $SDK"
step "NDK: $NDK"
step "JDK: $JDK"
step "Platform JAR: $PLATFORM_JAR"
step "Build tools: $BUILD_TOOLS"

if deps_ready; then
  step "Android dependencies are already present: $DEPS_PREFIX"
else
  build_deps
fi
build_app
package_apk
install_and_verify "$APK"
printf '%s\n' '[OK] Android APK built, installed, and verified.'
