#!/bin/bash
# Compila el APK de la IA sin Gradle y sin Android Studio.
# Necesita: java (JRE 11+), unzip, zip, curl, python3, sha256sum.
#
# Uso: ./build.sh [salida.apk]
#   SITIO=<carpeta>   donde están index.html, app.js, trabajador.js (por defecto ../ia/site)
#   FIRMA=<llave.jks> FIRMA_PASS=<pass> [FIRMA_ALIAS=mundocubos]  para firmarlo
#
# Todo lo pesado (motor y modelos) se baja aquí y se comprueba por tamaño y sha256.
# Si algo llega distinto, se detiene: mejor fallar que compilar a ciegas.
set -e
SALIDA="${1:-MundoCubosIA.apk}"
AQUI="$(cd "$(dirname "$0")" && pwd)"
SITIO="${SITIO:-$AQUI/../ia/site}"
TRAB=$(mktemp -d)
cd "$TRAB"

# bajar <url> <destino> <bytes> <sha256>
bajar() {
  curl -sSfL --retry 3 --retry-delay 5 --retry-all-errors "$1" -o "$2"
  local R; R=$(stat -c%s "$2")
  if [ "$R" != "$3" ]; then echo "TAMAÑO distinto en $2 ($R de $3)"; exit 1; fi
  local H; H=$(sha256sum "$2" | cut -d' ' -f1)
  if [ "$H" != "$4" ]; then echo "SHA256 distinto en $2 ($H)"; exit 1; fi
}

echo "1/6 herramientas de Android"
curl -sSL --retry 3 -o bt.zip https://dl.google.com/android/repository/build-tools_r34-linux.zip
curl -sSL --retry 3 -o pf.zip https://dl.google.com/android/repository/platform-34-ext7_r03.zip
curl -sSL --retry 3 -o ecj.jar https://repo1.maven.org/maven2/org/eclipse/jdt/ecj/3.33.0/ecj-3.33.0.jar
unzip -q bt.zip; unzip -q pf.zip
BT="$TRAB/android-14"; AJ="$TRAB/android-34/android.jar"

echo "2/6 motor (transformers.js y onnxruntime-web, versiones fijas)"
mkdir -p proj/assets/js proj/assets/ort
bajar "https://cdn.jsdelivr.net/npm/@huggingface/transformers@3.8.1/dist/transformers.min.js" \
      proj/assets/js/transformers.min.js 888173 \
      aa5002b70e789798da263f5f99c62bd3e8fcd0c119258a493c40c180648365fa
bajar "https://cdn.jsdelivr.net/npm/onnxruntime-web@1.21.0/dist/ort-wasm-simd-threaded.jsep.wasm" \
      proj/assets/ort/ort-wasm-simd-threaded.jsep.wasm 23914392 \
      0663b902fb3937883a34375926bdfe3e1c86cd4c99cbc04c06a7cdf46c78bdde
bajar "https://cdn.jsdelivr.net/npm/onnxruntime-web@1.21.0/dist/ort-wasm-simd-threaded.jsep.mjs" \
      proj/assets/ort/ort-wasm-simd-threaded.jsep.mjs 53602 \
      b69c8812bf2d8356dd248fef0abb35e22d1f05f9c593ca34d4b942f35ea93592

echo "3/6 modelos (1,4 GB + 570 MB; no se versionan)"
MODELOS="${MODELOS:-Qwen3-1.7B:1426069098:fb85b44defdf43ace50c7a4937127e889b9f8a0483eb87a6c4151a815c5da3b5 Qwen3-0.6B:569789750:9e33a5911974174761d0dfdcc0bec975d9c45af0eae5e9eb647b8ba9442a8f91}"
for M in $MODELOS; do
  NOM=${M%%:*}; RESTO=${M#*:}; TAM=${RESTO%%:*}; SHA=${RESTO##*:}
  mkdir -p "proj/assets/models/$NOM/onnx"
  for f in config.json tokenizer.json tokenizer_config.json generation_config.json; do
    curl -sSfL --retry 3 --retry-delay 5 --retry-all-errors \
      "https://huggingface.co/onnx-community/$NOM-ONNX/resolve/main/$f" -o "proj/assets/models/$NOM/$f"
  done
  bajar "https://huggingface.co/onnx-community/$NOM-ONNX/resolve/main/onnx/model_q4f16.onnx" \
        "proj/assets/models/$NOM/onnx/model_q4f16.onnx" "$TAM" "$SHA"
  echo "  $NOM ok"
done

echo "4/6 pagina y codigo"
mkdir -p proj/java/com/mundocubos/ia proj/res/values proj/res/mipmap-xxxhdpi
cp "$SITIO/index.html" "$SITIO/app.js" "$SITIO/trabajador.js" proj/assets/
if [ -n "${MODELO:-}" ]; then
  python3 "$AQUI/un-modelo.py" "$MODELO" proj/assets
fi
cp "$AQUI/MainActivity.java" "$AQUI/ProveedorArchivos.java" proj/java/com/mundocubos/ia/
cp "$AQUI/AndroidManifest.xml" proj/
cp "$AQUI/strings.xml" proj/res/values/
[ -f "$AQUI/icono/ic_launcher.png" ] && cp "$AQUI/icono/ic_launcher.png" proj/res/mipmap-xxxhdpi/

echo "5/6 compilar y enlazar"
mkdir -p gen clases dex
"$BT/aapt2" compile --dir proj/res -o res.zip
# -0 onnx: los modelos se guardan SIN comprimir, que es como se leen rápido
"$BT/aapt2" link -o base.apk -I "$AJ" --manifest proj/AndroidManifest.xml \
  -A proj/assets -0 onnx --java gen --min-sdk-version 26 --target-sdk-version 34 \
  --version-code "${VERSION_CODE:-1}" --version-name "${VERSION_NAME:-1.0-ia}" res.zip
find proj/java gen -name '*.java' > fuentes.txt
java -jar ecj.jar -source 8 -target 8 -bootclasspath "$AJ" -classpath "$AJ" -nowarn -d clases @fuentes.txt
"$BT/d8" --release --min-api 26 --lib "$AJ" --output dex $(find clases -name '*.class')
(cd dex && zip -q ../base.apk classes.dex)
"$BT/zipalign" -f -p 4 base.apk alineado.apk
rm -f base.apk res.zip

echo "6/6 firmar"
if [ -n "$FIRMA" ] && [ -f "$FIRMA" ]; then
  "$BT/apksigner" sign --ks "$FIRMA" --ks-pass "pass:$FIRMA_PASS" \
    --ks-key-alias "${FIRMA_ALIAS:-mundocubos}" --min-sdk-version 26 \
    --v1-signing-enabled false --v2-signing-enabled true \
    --out "$SALIDA" alineado.apk
  "$BT/apksigner" verify --print-certs "$SALIDA" | head -3
else
  cp alineado.apk "$SALIDA"
  echo "AVISO: sin firma. Pasa FIRMA y FIRMA_PASS para dejarlo instalable."
fi
rm -f alineado.apk
echo "listo: $SALIDA"
echo "bytes: $(stat -c%s "$SALIDA")"
echo "sha256: $(sha256sum "$SALIDA" | cut -d' ' -f1)"
