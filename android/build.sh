#!/usr/bin/env bash
# Estante · compila el APK sin Gradle:
#   aapt2 (recursos + assets) → javac → d8 → zipalign → apksigner
#
# Uso:   ./build.sh [--no-sync]
#   --no-sync  no vuelve a copiar ../app a assets/www (usa lo que ya haya)
#
# Variables de entorno (opcionales; las usa la compilación automática):
#   APP_DIR         carpeta de la app web (por defecto ../app)
#   VERSION_NAME    versionName del APK (por defecto 2.0)
#   VERSION_CODE    versionCode del APK (por defecto 10; en CI sube en cada compilación)
#   KEYSTORE_FILE   keystore a usar (por defecto keystore/estante-release.jks)
#   STORE_PASSWORD  contraseña del keystore (por defecto, la de keystore.properties)
#   KEY_ALIAS       alias de la clave (por defecto estante)
#
# Necesita el Android SDK (platforms;android-34 y build-tools;34.0.0) en
# $ANDROID_HOME, $ANDROID_SDK_ROOT o ~/android-sdk, y un JDK 11 o superior.
# La primera vez genera una clave de firma en keystore/ (ver keystore/README.md).
set -euo pipefail
cd "$(dirname "$0")"
ROOT="$(pwd)"

SYNC=1
for arg in "$@"; do
  case "$arg" in
    --no-sync) SYNC=0 ;;
    -h|--help) sed -n '2,19p' "$0"; exit 0 ;;
    *) echo "Opción desconocida: $arg" >&2; exit 2 ;;
  esac
done

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/android-sdk}}"
BT_VER="${BT_VER:-}"
if [ -z "$BT_VER" ]; then
  for v in 36.0.0 35.0.0 34.0.0; do
    if [ -d "$SDK/build-tools/$v" ]; then BT_VER="$v"; break; fi
  done
fi
PLATFORM="android-34"
BUILD_TOOLS="$SDK/build-tools/$BT_VER"
ANDROID_JAR="$SDK/platforms/$PLATFORM/android.jar"

for f in "$BUILD_TOOLS/aapt2" "$BUILD_TOOLS/d8" "$BUILD_TOOLS/zipalign" "$BUILD_TOOLS/apksigner" "$ANDROID_JAR"; do
  if [ ! -e "$f" ]; then
    echo "Falta $f" >&2
    echo "Instala el SDK:  sdkmanager \"platforms;$PLATFORM\" \"build-tools;36.0.0\"" >&2
    exit 1
  fi
done

APP_DIR="${APP_DIR:-$ROOT/../app}"
OUT_DIR="$ROOT/.."
BUILD="$ROOT/build"
VERSION_NAME="${VERSION_NAME:-2.0}"
VERSION_CODE="${VERSION_CODE:-10}"

# 1) Copia de la app web a assets/www
if [ "$SYNC" = "1" ]; then
  [ -f "$APP_DIR/index.html" ] || { echo "No encuentro $APP_DIR/index.html" >&2; exit 1; }
  rm -rf "$ROOT/assets/www"
  mkdir -p "$ROOT/assets/www"
  cp -a "$APP_DIR/." "$ROOT/assets/www/"
fi

# 2) Clave de firma (se genera la primera vez)
KEY_DIR="$ROOT/keystore"
KEY_PROPS="$KEY_DIR/keystore.properties"
KEYSTORE="${KEYSTORE_FILE:-$KEY_DIR/estante-release.jks}"
ALIAS="${KEY_ALIAS:-estante}"
if [ ! -f "$KEYSTORE" ]; then
  if [ -n "${KEYSTORE_FILE:-}" ]; then
    echo "No existe el keystore indicado en KEYSTORE_FILE: $KEYSTORE_FILE" >&2
    exit 1
  fi
  mkdir -p "$KEY_DIR"
  if [ -f "$KEY_PROPS" ]; then
    PASS="$(grep -E '^storePassword=' "$KEY_PROPS" | head -1 | cut -d= -f2-)"
  else
    PASS="$(head -c 24 /dev/urandom | base64 | tr -d '/+=' | cut -c1-18)"
  fi
  echo "Generando clave de firma en $KEYSTORE"
  keytool -genkeypair -keystore "$KEYSTORE" -storetype PKCS12 -alias "$ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Estante, OU=Estante, O=Estante, L=Madrid, C=ES" \
    -storepass "$PASS" -keypass "$PASS"
  umask 077
  printf 'storeFile=keystore/estante-release.jks\nkeyAlias=%s\nstorePassword=%s\n' "$ALIAS" "$PASS" > "$KEY_PROPS"
  chmod 600 "$KEY_PROPS"
fi
if [ -n "${STORE_PASSWORD:-}" ]; then
  PASS="$STORE_PASSWORD"
else
  PASS="$(grep -E '^storePassword=' "$KEY_PROPS" | head -1 | cut -d= -f2-)"
fi

# 3) Compilar
rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"
# Manifiesto de la compilación con el versionCode/versionName pedidos (aapt2 no pisa
# los valores que ya trae AndroidManifest.xml, así que se cambian aquí).
sed -e "s/android:versionCode=\"[0-9]*\"/android:versionCode=\"$VERSION_CODE\"/" \
    -e "s/android:versionName=\"[^\"]*\"/android:versionName=\"$VERSION_NAME\"/" \
    "$ROOT/AndroidManifest.xml" > "$BUILD/AndroidManifest.xml"

echo "· aapt2 compile"
"$BUILD_TOOLS/aapt2" compile --dir "$ROOT/res" -o "$BUILD/res.zip"

echo "· aapt2 link (recursos + assets/www)"
"$BUILD_TOOLS/aapt2" link -o "$BUILD/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$BUILD/AndroidManifest.xml" \
  -R "$BUILD/res.zip" \
  --java "$BUILD/gen" \
  -A "$ROOT/assets" \
  --auto-add-overlay \
  --min-sdk-version 24 --target-sdk-version 34 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME"

echo "· javac"
javac -encoding UTF-8 -source 11 -target 11 -Xlint:-options \
  -classpath "$ANDROID_JAR" -d "$BUILD/classes" \
  $(find "$ROOT/src" "$BUILD/gen" -name '*.java')

echo "· d8"
"$BUILD_TOOLS/d8" --min-api 24 --lib "$ANDROID_JAR" --output "$BUILD/dex" \
  $(find "$BUILD/classes" -name '*.class')

(cd "$BUILD/dex" && zip -q -u "$BUILD/base.apk" classes.dex)

echo "· zipalign"
"$BUILD_TOOLS/zipalign" -f -p 4 "$BUILD/base.apk" "$BUILD/aligned.apk"

echo "· apksigner"
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" --ks-type PKCS12 --ks-key-alias "$ALIAS" \
  --ks-pass "pass:$PASS" --key-pass "pass:$PASS" \
  --out "$BUILD/Estante.apk" "$BUILD/aligned.apk"

cp "$BUILD/Estante.apk" "$OUT_DIR/Estante.apk"
mkdir -p "$OUT_DIR/apk"
cp "$BUILD/Estante.apk" "$OUT_DIR/apk/Estante-$VERSION_NAME.apk"

echo "· verificación"
"$BUILD_TOOLS/apksigner" verify --verbose "$BUILD/Estante.apk" | head -5
"$BUILD_TOOLS/aapt2" dump badging "$BUILD/Estante.apk" | grep -E "^(package|sdkVersion|targetSdkVersion|application-label|application-icon-480|launchable-activity)" | head -8
ls -lh "$OUT_DIR/Estante.apk"
echo "Listo: $OUT_DIR/Estante.apk"
