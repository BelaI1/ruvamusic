#!/usr/bin/env bash
set -euo pipefail

# RuvaMusic build: no Gradle, no external libraries or crates.
# Rust core -> .so per ABI, Java shell -> dex, packaged with SDK tools.

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SDK="${ANDROID_SDK_ROOT:-/data/home/tools/android-sdk}"
NDK="${ANDROID_NDK_ROOT:-$SDK/ndk/27.2.12479018}"
BUILD_TOOLS="${BUILD_TOOLS:-$SDK/build-tools/35.0.0}"
PLATFORM="${PLATFORM:-$SDK/platforms/android-35}"
ANDROID_JAR="$PLATFORM/android.jar"
LLVM="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
BUILD_DIR="$ROOT/build"
DIST_DIR="$ROOT/dist"
KEYSTORE="$ROOT/rustmusic-debug.keystore"
KEY_PASS_FILE="$ROOT/.rustmusic-debug-password"
KEY_ALIAS="rustmusic-debug"
APK_NAME="RuvaMusic-v0.28.2.apk"

for required in "$ANDROID_JAR" "$BUILD_TOOLS/aapt2" "$BUILD_TOOLS/d8" \
  "$BUILD_TOOLS/zipalign" "$BUILD_TOOLS/apksigner"; do
  if [[ ! -e "$required" ]]; then
    echo "Missing build tool: $required" >&2
    exit 1
  fi
done

mkdir -p "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$DIST_DIR"
export CARGO_TARGET_DIR="$ROOT/rust/target"

echo "==> Rust unit tests (host)"
cargo test --manifest-path "$ROOT/rust/Cargo.toml" --offline

build_abi() {
  local abi="$1" rust_target="$2" clang_target="$3" linker_var="$4"
  echo "==> Rust core for $abi ($rust_target)"
  export CC="$LLVM/$clang_target-clang"
  export AR="$LLVM/llvm-ar"
  export "$linker_var=$LLVM/$clang_target-clang"
  if cargo build --manifest-path "$ROOT/rust/Cargo.toml" \
      --release --offline --target "$rust_target"; then
    mkdir -p "$BUILD_DIR/lib/$abi"
    cp "$CARGO_TARGET_DIR/$rust_target/release/librustmusic_core.so" \
      "$BUILD_DIR/lib/$abi/librustmusic_core.so"
    "$LLVM/llvm-strip" --strip-unneeded "$BUILD_DIR/lib/$abi/librustmusic_core.so" || true
    ls -lh "$BUILD_DIR/lib/$abi/librustmusic_core.so"
  else
    echo "WARNING: $abi build failed, continuing without it" >&2
    return 1
  fi
}

build_abi arm64-v8a aarch64-linux-android aarch64-linux-android24 \
  CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER
# 32-bit is a bonus for old phones; never block the arm64 delivery on it.
build_abi armeabi-v7a armv7-linux-androideabi armv7a-linux-androideabi24 \
  CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER || true

echo "==> Android resources"
"$BUILD_TOOLS/aapt2" compile --dir "$ROOT/app/src/main/res" \
  -o "$BUILD_DIR/resources.zip"
"$BUILD_TOOLS/aapt2" link \
  -I "$ANDROID_JAR" \
  --manifest "$ROOT/app/src/main/AndroidManifest.xml" \
  -A "$ROOT/app/src/main/assets" \
  --min-sdk-version 24 \
  --target-sdk-version 35 \
  --version-code 31 \
  --version-name 0.28.2 \
  --java "$BUILD_DIR/gen" \
  -o "$BUILD_DIR/unsigned.apk" \
  "$BUILD_DIR/resources.zip"

echo "==> Java shell"
find "$ROOT/app/src/main/java" "$BUILD_DIR/gen" -name '*.java' > "$BUILD_DIR/sources.txt"
javac -source 11 -target 11 -encoding UTF-8 \
  -classpath "$ANDROID_JAR" \
  -d "$BUILD_DIR/classes" \
  @"$BUILD_DIR/sources.txt"
# shellcheck disable=SC2046
"$BUILD_TOOLS/d8" --lib "$ANDROID_JAR" --min-api 24 \
  --output "$BUILD_DIR/dex" \
  $(find "$BUILD_DIR/classes" -name '*.class' | sort)

echo "==> Package APK"
cp "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/packaged.apk"
python3 - "$BUILD_DIR/packaged.apk" "$BUILD_DIR/dex/classes.dex" "$BUILD_DIR/lib" <<'PY'
import os
import sys
import zipfile

apk, dex, lib_root = sys.argv[1:4]
with zipfile.ZipFile(apk, "a", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as z:
    z.write(dex, "classes.dex")
    for abi in sorted(os.listdir(lib_root)):
        so = os.path.join(lib_root, abi, "librustmusic_core.so")
        if os.path.exists(so):
            z.write(so, f"lib/{abi}/librustmusic_core.so")
            print("packaged", abi)
PY

"$BUILD_TOOLS/zipalign" -p -f 4 "$BUILD_DIR/packaged.apk" "$BUILD_DIR/aligned.apk"

if [[ ! -f "$KEYSTORE" ]]; then
  echo "==> Creating stable personal debug signing key"
  umask 077
  if [[ ! -f "$KEY_PASS_FILE" ]]; then
    head -c 36 /dev/urandom | base64 | tr -d '\n' > "$KEY_PASS_FILE"
    chmod 600 "$KEY_PASS_FILE"
  fi
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -alias "$KEY_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$(cat "$KEY_PASS_FILE")" \
    -keypass "$(cat "$KEY_PASS_FILE")" \
    -dname "CN=RuvaMusic Debug, O=RuvaMusic, C=EG" >/dev/null
  chmod 600 "$KEYSTORE" "$KEY_PASS_FILE"
fi

echo "==> Sign APK"
SIGN_PASS_FILE="$(mktemp "$ROOT/.sign-pass.XXXXXX")"
trap 'rm -f "$SIGN_PASS_FILE"' EXIT
chmod 600 "$SIGN_PASS_FILE"
printf '%s\n%s\n' "$(cat "$KEY_PASS_FILE")" "$(cat "$KEY_PASS_FILE")" > "$SIGN_PASS_FILE"
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias "$KEY_ALIAS" \
  --ks-pass "file:$SIGN_PASS_FILE" \
  --key-pass "file:$SIGN_PASS_FILE" \
  --out "$DIST_DIR/$APK_NAME" \
  "$BUILD_DIR/aligned.apk"
rm -f "$SIGN_PASS_FILE"
trap - EXIT

echo "==> Verify APK"
"$BUILD_TOOLS/apksigner" verify --verbose --print-certs "$DIST_DIR/$APK_NAME"
"$BUILD_TOOLS/aapt2" dump badging "$DIST_DIR/$APK_NAME" | head -20
python3 - "$DIST_DIR/$APK_NAME" <<'PY'
import sys
import zipfile

with zipfile.ZipFile(sys.argv[1]) as z:
    for info in z.infolist():
        print(f"{info.file_size:>10}  {info.filename}")
PY
ls -lh "$DIST_DIR/$APK_NAME"
sha256sum "$DIST_DIR/$APK_NAME"
echo "Built: $DIST_DIR/$APK_NAME"
