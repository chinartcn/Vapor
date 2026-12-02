#!/usr/bin/env bash
# =============================================================================
# 用 Android SDK 工具链手动组装 APK（不依赖 gradle），支持 arm32+arm64 fat APK。
# 来源：旧仓库 scripts/assemble_apk.sh，按新骨架适配（单一 APK、包名 com.vapor）。
# 用法: ./scripts/assemble_apk.sh
# 前置: build.sh 已完成（jniLibs 就位）；ANDROID_HOME 已设。
# =============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$ANDROID_HOME" ]; then
  echo "缺少 ANDROID_HOME（或 ANDROID_SDK_ROOT）" >&2; exit 1
fi
BT="$ANDROID_HOME/build-tools/35.0.0"
PLATFORM="$ANDROID_HOME/platforms/android-35/android.jar"
BUILD="$ROOT/build"
OUT="$BUILD/output"
TMP="$BUILD/tmp/vapor"
SRC="$ROOT/android/app/src/main"
MANIFEST="$SRC/AndroidManifest.xml"
RES="$SRC/res"
ASSETS="$SRC/assets"

mkdir -p "$OUT" "$TMP"

echo "===== 组装 Vapor APK ====="
[ -f "$MANIFEST" ] || { echo "缺少 $MANIFEST" >&2; exit 1; }
[ -f "$PLATFORM" ] || { echo "缺少 android.jar: $PLATFORM" >&2; exit 1; }
for tool in aapt2 d8 zipalign apksigner; do
  [ -x "$BT/$tool" ] || { echo "缺少 $BT/$tool" >&2; exit 1; }
done

JAVAC="$(dirname "$(readlink -f "$(command -v javac)")")/javac"
"$JAVAC" -version 2>&1 | head -1

# 1) aapt2 编译资源 → link，生成基础 APK（manifest/资源/assets）
BASE_APK="$TMP/base.apk"
RES_ZIP="$TMP/compiled_res.zip"
AAPT_ARGS=(
  link -o "$BASE_APK"
  -I "$PLATFORM"
  --manifest "$MANIFEST"
  --java "$TMP/gen"
  --min-sdk-version 24
  --target-sdk-version 35
  --version-code 1
  --version-name 0.1.0
)
if [ -d "$RES" ] && [ -n "$(ls -A "$RES" 2>/dev/null)" ]; then
  "$BT/aapt2" compile --dir "$RES" -o "$RES_ZIP"
  # -R 传入编译资源包时按 overlay 处理，新增资源需 --auto-add-overlay
  AAPT_ARGS+=(-R "$RES_ZIP" --auto-add-overlay)
fi
[ -d "$ASSETS" ] && AAPT_ARGS+=(-A "$ASSETS")
mkdir -p "$TMP/gen"
"$BT/aapt2" "${AAPT_ARGS[@]}"

# 2) javac 编译 Java 源 + aapt2 生成的 R.java
mkdir -p "$TMP/classes"
JFILES=$(find "$SRC/java" -name '*.java' 2>/dev/null | tr '\n' ' ')
GFILES=$(find "$TMP/gen" -name '*.java' 2>/dev/null | tr '\n' ' ')
if [ -n "$JFILES" ]; then
  "$JAVAC" -source 17 -target 17 -classpath "$PLATFORM" \
    -d "$TMP/classes" $JFILES $GFILES
fi

# 3) d8 生成 classes.dex
DEX="$TMP/classes.dex"
CLASSFILES=$(find "$TMP/classes" -name '*.class' 2>/dev/null | tr '\n' ' ')
if [ -n "$CLASSFILES" ]; then
  "$BT/d8" --classpath "$PLATFORM" --output "$TMP" $CLASSFILES
else
  printf 'dex\n035\x00' > "$DEX"
fi

# 4) 合并 so + dex 到 APK（原生库必须在 lib/<abi>/ 下）
cp "$BASE_APK" "$TMP/app-unsigned.apk"
LIBSTAGE="$TMP/libstage"
rm -rf "$LIBSTAGE" && mkdir -p "$LIBSTAGE/lib"

# 新布局：cargo ndk -o build/jniLibs 直接产出 <abi>/lib*.so
if [ -d "$BUILD/jniLibs" ]; then
  # 兼容两种布局：<abi>/*.so（新）与 <app>/<abi>/*.so（旧）
  if [ -d "$BUILD/jniLibs/arm64-v8a" ] || [ -d "$BUILD/jniLibs/armeabi-v7a" ]; then
    cp -r "$BUILD/jniLibs/arm64-v8a" "$LIBSTAGE/lib/" 2>/dev/null || true
    cp -r "$BUILD/jniLibs/armeabi-v7a" "$LIBSTAGE/lib/" 2>/dev/null || true
  else
    cp -r "$BUILD/jniLibs"/*/* "$LIBSTAGE/lib/" 2>/dev/null || true
  fi
fi
SO_COUNT=$(find "$LIBSTAGE/lib" -name '*.so' 2>/dev/null | wc -l)
echo "打包原生库: $SO_COUNT 个 .so"
if [ "$SO_COUNT" -eq 0 ]; then
  echo "⚠️  没有 .so —— 先跑 build.sh 的 cargo ndk 步骤，或确认 ANDROID_NDK_HOME"
fi
( cd "$LIBSTAGE" && zip -r "$TMP/app-unsigned.apk" lib ) >/dev/null 2>&1 || true
[ -f "$DEX" ] && ( cd "$TMP" && zip -q "$TMP/app-unsigned.apk" classes.dex )

# 5) zipalign
ALIGNED="$TMP/app-aligned.apk"
"$BT/zipalign" -f -p 4 "$TMP/app-unsigned.apk" "$ALIGNED"

# 6) 签名（首次生成 JKS；仅开发用，生产替换正式密钥）
KS="$ROOT/build/keystore/release.keystore"
mkdir -p "$(dirname "$KS")"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -alias vapor \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass vapor123 -keypass vapor123 \
    -dname "CN=Vapor, OU=Vapor, O=Vapor, L=NA, ST=NA, C=CN" >/dev/null 2>&1
fi
FINAL="$OUT/Vapor.apk"
"$BT/apksigner" sign --ks "$KS" --ks-key-alias vapor \
  --ks-pass pass:vapor123 --key-pass pass:vapor123 \
  --v1-signing-enabled true --v2-signing-enabled true \
  --out "$FINAL" "$ALIGNED"

echo "[ok] Vapor -> $FINAL ($(du -h "$FINAL" | cut -f1))"
echo "安装: adb install -r $FINAL"
