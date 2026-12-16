#!/bin/bash
# APK de Mundo Cubos Agente: PicoClaw + modelo local, sin Gradle.
# Uso: ./build.sh [salida.apk]
#   LIBS=<carpeta>  donde están los .so arm64-v8a (por defecto ./libs)
#   MODELO=<archivo.gguf>  modelo que va dentro (por defecto ./modelo/qwen3-0.6b-q4_k_m.gguf)
#   FIRMA / FIRMA_PASS / FIRMA_ALIAS para firmarlo
set -e
SALIDA="${1:-MundoCubosAgente.apk}"
AQUI="$(cd "$(dirname "$0")" && pwd)"
LIBS="${LIBS:-$AQUI/libs}"
MODELO="${MODELO:-$AQUI/assets/modelo/qwen3-1.7b.gguf}"
TRAB=$(mktemp -d); cd "$TRAB"

echo "1/5 herramientas"
curl -sSL --retry 3 -o bt.zip https://dl.google.com/android/repository/build-tools_r34-linux.zip
curl -sSL --retry 3 -o pf.zip https://dl.google.com/android/repository/platform-34-ext7_r03.zip
curl -sSL --retry 3 -o ecj.jar https://repo1.maven.org/maven2/org/eclipse/jdt/ecj/3.33.0/ecj-3.33.0.jar
unzip -q bt.zip; unzip -q pf.zip
BT="$TRAB/android-14"; AJ="$TRAB/android-34/android.jar"

echo "2/5 proyecto"
mkdir -p proj/assets proj/java/com.mundocubos.vm proj/res/values proj/res/mipmap-xxxhdpi proj/lib/arm64-v8a
cp "$AQUI/MainActivity.java" proj/java/com.mundocubos.vm/
cp "$AQUI/AndroidManifest.xml" proj/
cp "$AQUI/strings.xml" proj/res/values/
[ -f "$AQUI/icono/ic_launcher.png" ] && cp "$AQUI/icono/ic_launcher.png" proj/res/mipmap-xxxhdpi/
cp "$LIBS"/*.so proj/lib/arm64-v8a/
cp "$AQUI/assets/vm/vmlinuz-virt" "$AQUI/assets/vm/initramfs-virt" "$AQUI/assets/vm/base.img.gz" proj/assets/
mkdir -p proj/assets/modelo && cp "$AQUI/assets/modelo/qwen3-1.7b.gguf" proj/assets/modelo/qwen3-1.7b.gguf
ls -l proj/lib/arm64-v8a/ | tail -3
echo "   disco: $(stat -c%s proj/assets/base.img.gz) bytes"
echo "   modelo: $(stat -c%s proj/assets/modelo/qwen3-1.7b.gguf) bytes"

echo "3/5 enlazar (gguf sin comprimir: se copia rápido la primera vez)"
mkdir -p gen clases dex
"$BT/aapt2" compile --dir proj/res -o res.zip
"$BT/aapt2" link -o base.apk -I "$AJ" --manifest proj/AndroidManifest.xml \
  -A proj/assets -0 gz -0 gguf --java gen --min-sdk-version 26 --target-sdk-version 28 \
  --version-code "${VERSION_CODE:-1}" --version-name "${VERSION_NAME:-1.0-completo}" res.zip
"$BT/zipalign" -f -p 4 base.apk alineado.apk
cd proj && zip -q -r ../alineado.apk lib && cd ..
"$BT/zipalign" -f -p 4 alineado.apk alineado2.apk

echo "4/5 compilar java"
find proj/java gen -name '*.java' > fuentes.txt
java -jar ecj.jar -source 8 -target 8 -bootclasspath "$AJ" -classpath "$AJ" -nowarn -d clases @fuentes.txt
"$BT/d8" --release --min-api 26 --lib "$AJ" --output dex $(find clases -name '*.class')
(cd dex && zip -q ../alineado2.apk classes.dex)
"$BT/zipalign" -f -p 4 alineado2.apk final.apk

echo "5/5 firmar"
if [ -n "$FIRMA" ] && [ -f "$FIRMA" ]; then
  "$BT/apksigner" sign --ks "$FIRMA" --ks-pass "pass:$FIRMA_PASS" \
    --ks-key-alias "${FIRMA_ALIAS:-mundocubos}" --min-sdk-version 26 \
    --v1-signing-enabled false --v2-signing-enabled true --out "$SALIDA" final.apk
  "$BT/apksigner" verify --print-certs "$SALIDA" | head -3
else
  cp final.apk "$SALIDA"; echo "AVISO: sin firmar"
fi
echo "listo: $SALIDA  $(stat -c%s "$SALIDA") bytes"
echo "sha256: $(sha256sum "$SALIDA" | cut -d' ' -f1)"
