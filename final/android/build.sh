#!/bin/bash
# APK de Mundo Cubos Hermes sin Gradle.
# Uso: ./build.sh [salida.apk]   con FIRMA / FIRMA_PASS / FIRMA_ALIAS para firmarlo.
set -e
SALIDA="${1:-HermesLocal.apk}"
AQUI="$(cd "$(dirname "$0")" && pwd)"
LIBS="${LIBS:-$AQUI/libs}"
echo "0/5 comprobaciones"
for t in curl unzip zip java; do
  command -v "$t" >/dev/null || { echo "FALTA la herramienta: $t"; exit 1; }
done
echo "   java: $(java -version 2>&1 | head -1)"
df -h . | tail -1
TRAB=$(mktemp -d) || { echo "no pude crear la carpeta de trabajo"; exit 1; }
trap 'rm -rf "$TRAB"' EXIT
cd "$TRAB"
echo "1/5 herramientas"
baja() {
  curl -fsSL --retry 3 -o "$1" "$2" || { echo "FALLO la descarga de $2"; exit 1; }
  [ -s "$1" ] || { echo "la descarga de $2 quedo vacia"; exit 1; }
  echo "   $1: $(stat -c%s "$1") bytes"
}
baja bt.zip https://dl.google.com/android/repository/build-tools_r34-linux.zip
baja pf.zip https://dl.google.com/android/repository/platform-34-ext7_r03.zip
baja ecj.jar https://repo1.maven.org/maven2/org/eclipse/jdt/ecj/3.33.0/ecj-3.33.0.jar
unzip -q bt.zip; unzip -q pf.zip
BT="$TRAB/android-14"; AJ="$TRAB/android-34/android.jar"
echo "2/5 proyecto"
mkdir -p proj/assets proj/java/com/mundocubos/hermes proj/res/values proj/res/mipmap-xxxhdpi proj/lib/arm64-v8a
cp "$AQUI/MainActivity.java" proj/java/com/mundocubos/hermes/
cp "$AQUI/AndroidManifest.xml" proj/; cp "$AQUI/strings.xml" proj/res/values/
[ -f "$AQUI/icono/ic_launcher.png" ] && cp "$AQUI/icono/ic_launcher.png" proj/res/mipmap-xxxhdpi/
if [ -z "$(ls -A "$LIBS" 2>/dev/null)" ]; then
  echo "FALTA lo nativo: la carpeta $LIBS esta vacia."
  echo "Antes de compilar tienen que correr traer-entorno.sh y traer-modelo.sh."
  exit 1
fi
# Android solo extrae a nativeLibraryDir los archivos de lib/<abi>/ que terminan
# en .so. Los ejecutables van ahi (con nombre lib<algo>.so para poder ejecutarse);
# todo lo demas, incluidas librerias con nombre versionado como libz.so.1, va a
# assets/libs/ y la app las copia a su carpeta al arrancar.
mkdir -p proj/assets/libs
EJECUTABLES="libqemu.so libllama-server.so"
NATIVAS=0; ASSETS=0
for f in "$LIBS"/*; do
  [ -f "$f" ] || continue
  n=$(basename "$f")
  case "$n" in
    necesarias-*.txt) cp "$f" proj/assets/libs/ ;;
    *)
      if echo " $EJECUTABLES " | grep -q " $n "; then
        cp "$f" proj/lib/arm64-v8a/; NATIVAS=$((NATIVAS+1))
      else
        cp "$f" proj/assets/libs/; ASSETS=$((ASSETS+1))
      fi
      ;;
  esac
done
echo "   ejecutables en lib/: $NATIVAS | librerias como assets: $ASSETS"
for f in base.qcow2 vmlinuz-virt initramfs-virt; do
  [ -s "$AQUI/assets/$f" ] || { echo "FALTA $AQUI/assets/$f (lo deja traer-entorno.sh)"; exit 1; }
  cp "$AQUI/assets/$f" proj/assets/
done
if [ -f "$AQUI/assets/arranque.conf" ]; then cp "$AQUI/assets/arranque.conf" proj/assets/; fi
if [ -d "$AQUI/assets/modelo" ]; then
  mkdir -p proj/assets/modelo
  cp "$AQUI/assets/modelo"/*.gguf proj/assets/modelo/ || { echo "no pude copiar el modelo"; exit 1; }
  echo "   modelo incluido: $(du -h proj/assets/modelo/*.gguf | tail -1)"
fi
echo "   disco: $(stat -c%s proj/assets/base.qcow2) bytes"
echo "   kernel: $(stat -c%s proj/assets/vmlinuz-virt) | initramfs: $(stat -c%s proj/assets/initramfs-virt)"
echo "3/5 enlazar (qcow2 sin recomprimir: se copia tal cual)"
mkdir -p gen clases dex
"$BT/aapt2" compile --dir proj/res -o res.zip
"$BT/aapt2" link -o base.apk -I "$AJ" --manifest proj/AndroidManifest.xml -A proj/assets -0 qcow2 -0 gguf \
  --java gen --min-sdk-version 26 --target-sdk-version 34 \
  --version-code "${VERSION_CODE:-1}" --version-name "${VERSION_NAME:-1.0-hermes}" res.zip
"$BT/zipalign" -f -p 4 base.apk alineado.apk
rm -f base.apk
(cd proj && zip -q -r ../alineado.apk lib)
"$BT/zipalign" -f -p 4 alineado.apk alineado2.apk
rm -f alineado.apk
echo "4/5 compilar java"
find proj/java gen -name '*.java' > fuentes.txt
java -jar ecj.jar -source 8 -target 8 -bootclasspath "$AJ" -classpath "$AJ" -nowarn -d clases @fuentes.txt
"$BT/d8" --release --min-api 26 --lib "$AJ" --output dex $(find clases -name '*.class')
(cd dex && zip -q ../alineado2.apk classes.dex)
"$BT/zipalign" -f -p 4 alineado2.apk final.apk
rm -f alineado2.apk
echo "5/5 firmar"
if [ -n "$FIRMA" ] && [ -f "$FIRMA" ]; then
  "$BT/apksigner" sign --ks "$FIRMA" --ks-pass "pass:$FIRMA_PASS" --ks-key-alias "${FIRMA_ALIAS:-mundocubos}" \
    --min-sdk-version 26 --v1-signing-enabled false --v2-signing-enabled true --out "$SALIDA" final.apk
  "$BT/apksigner" verify --print-certs "$SALIDA" | head -3
else
  cp final.apk "$SALIDA"; rm -f final.apk; echo "AVISO: sin firmar"
fi
rm -rf "$TRAB"
trap - EXIT
echo "listo: $SALIDA  $(stat -c%s "$SALIDA") bytes"
echo "sha256: $(sha256sum "$SALIDA" | cut -d' ' -f1)"
