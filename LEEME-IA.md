# IA dentro del APK (paso 1) — decisiones y receta de compilación

Estado: página con selector, motor y los dos modelos probados por partes. Falta armar el APK y medirlo en el teléfono.

## Qué va dentro (un solo APK, los dos modelos)

| Pieza | Archivo | Peso |
|---|---|---|
| Modelo grande | `models/Qwen3-1.7B/onnx/model_q4f16.onnx` | 1.426.069.098 B |
| Modelo chico | `models/Qwen3-0.6B/onnx/model_q4f16.onnx` | 569.789.750 B |
| Tokenizadores y configs (los dos) | `models/*/{tokenizer.json,tokenizer_config.json,config.json,generation_config.json}` | 21.034.651 B |
| Motor JS | `js/transformers.min.js` (3.8.1, trae Qwen3ForCausalLM) | 888 KB |
| Motor WASM | `ort/ort-wasm-simd-threaded.jsep.wasm` + `.mjs` (onnxruntime-web 1.21.0) | 24,0 MB |
| Página | `index.html`, `app.js` | 7 KB |

APK esperado: **~2,02 GB** (1,88 GiB). Los pesos no se comprimen: son datos cuantizados.

Comprobado aquí con archivos del tamaño real, sin tener el teléfono:
- `aapt2 link` con 2 GB de assets: 1,8 s, sin error.
- Los `.onnx` quedan guardados sin comprimir (con `-0 onnx`), que es lo que queremos.
- `zipalign` y `apksigner` con la llave de Sam: 5,9 s, certificado verifica (SHA-256 9C:FF:7E:B9…).

## Selector de modelo

- Dos opciones: `Qwen3 1.7B` (mejor calidad) y `Qwen3 0.6B` (más rápido). La elección se guarda en `localStorage`.
- Al cambiar, la página se recarga y solo carga el modelo elegido. Recargar es a propósito: es la única forma de garantizar que Android recupere la memoria del anterior. Nunca hay dos en memoria.
- Nunca se descarga nada: los dos viven en `assets/`.

## Decisiones

1. **Nada se pide a internet.** `env.allowRemoteModels = false`, `env.localModelPath = './models/'`.
2. **Los modelos NO se extraen.** Se quedan dentro del APK y se sirven por el servidor local 127.0.0.1. Extraer 2 GB costaría otros 2 GB de almacenamiento sin ninguna ventaja.
3. **La raíz del servidor local es la carpeta de la IA.** `app.js` usa rutas absolutas (`/ort/`, `./models/`), así que la página tiene que quedar en la raíz del servidor, no en un subdirectorio.
4. **`-0 onnx` al enlazar.** Sin eso el zip comprime los modelos: la carga se vuelve más lenta y el ahorro es mínimo.
5. **Cargar y generar tienen que correr en un Web Worker.** Comprobado: mientras el motor crea la sesión de ONNX, el hilo principal se queda bloqueado y la pantalla no repinta (ni siquiera se puede tomar una captura). Sin worker, la barra de progreso no se mueve y la app parece colgada. Es lo primero que hay que cambiar en `app.js` antes de entregar.

## Receta para build.sh

```bash
# 1. traer los modelos en la compilación (no se versionan en el repo)
for M in Qwen3-1.7B:1426069098 Qwen3-0.6B:569789750; do
  NOM=${M%%:*}; TAM=${M##*:}
  mkdir -p "proj/assets/models/$NOM/onnx"
  for f in config.json tokenizer.json tokenizer_config.json generation_config.json; do
    curl -sSfL "https://huggingface.co/onnx-community/$NOM-ONNX/resolve/main/$f" -o "proj/assets/models/$NOM/$f"
  done
  curl -sSfL "https://huggingface.co/onnx-community/$NOM-ONNX/resolve/main/onnx/model_q4f16.onnx" \
    -o "proj/assets/models/$NOM/onnx/model_q4f16.onnx"
  [ "$(stat -c%s "proj/assets/models/$NOM/onnx/model_q4f16.onnx")" = "$TAM" ] || { echo "modelo $NOM incompleto"; exit 1; }
done

# 2. motor y página en la raíz de los assets de la IA
cp -r ia/site/{index.html,app.js,js,ort} proj/assets/

# 3. enlazar sin comprimir el .onnx
aapt2 link -o base.apk -I "$AJ" --manifest proj/AndroidManifest.xml -A proj/assets -0 onnx --java gen ...
```

El servidor local de `MainActivity` sirve esa carpeta como raíz; el resto de la app (juego, avisos) sigue igual si va en otro APK.

## Límites del tamaño

- GitHub corta cada archivo de un release en 2 GiB (2.147.483.648 B). Vamos en ~1,88 GiB: entra, sin margen para añadir nada más.
- Instalar pide el APK (2 GB) más la copia instalada (~2 GB): unos 4,3 GB libres en ese momento.
- Cada actualización son 2 GB de descarga.
- WhatsApp corta en 2 GB justos: entregar por Drive.

## Lo que falta medir (solo se sabe en el teléfono)

- Segundos de la primera carga con 1,43 GB.
- Palabras por segundo generando (estimado 1,5 a 3 en el Reno7 con el grande).
- Memoria en el pico (estimado 2,5 a 3,5 GB de 8).

## Lo que no va a poder hacer

- Llamar herramientas con criterio: 1.7B elige mal y se repite. Sirve para responder y redactar, no para un agente que decide.
- Correr con la app cerrada: el modelo vive en la vista web; si Android mata la app, se pierde hasta que se abra otra vez.
- Nada de GPU con esta configuración (WASM en CPU).

## Archivos del APK (android/)

- `MainActivity.java`: la vista web y un servidor mínimo en 127.0.0.1 que sirve `assets/` como raíz, directo desde el APK (los modelos no se extraen). Manda `Cross-Origin-Opener-Policy` y `Cross-Origin-Embedder-Policy` para que el motor use varios hilos.
- `ProveedorArchivos.java`: ContentProvider propio para pasar archivos por `content://`. Sin AndroidX, para que compile sin Gradle. Lo usa el puente `AndroidIA.compartirImagen(pngBase64, texto)`, que abre el menú de Android con la imagen y el texto como leyenda (WhatsApp lo pone de pie en una sola imagen).
- `AndroidManifest.xml`: `INTERNET` (solo para el servidor local), proveedor de archivos con permiso temporal, `largeHeap` para el modelo grande.
- `build.sh`: compila todo sin Gradle. Baja el motor y los modelos con el tamaño exacto comprobado; si un archivo llega distinto, se detiene.

Comprobado aquí: compila (ecj), se enlaza (aapt2), se alinea, se firma con la llave de Sam y el certificado verifica. APK de prueba: 5,8 MB con un modelo de 2 bytes.

Dos cosas que hay que hacer así o no compila:
- ecj necesita `-bootclasspath "$AJ"` (si no, no encuentra ni `java.lang.String`).
- d8 necesita la lista de archivos `.class`, no la carpeta.

## Compartir imágenes a WhatsApp desde la app

- Con el APK: el puente ya está escrito. En la página, `canvas.toBlob` → base64 → `AndroidIA.compartirImagen(png, texto)`. Una imagen lleva leyenda; con varias (`ACTION_SEND_MULTIPLE`) WhatsApp descarta el texto, eso no se arregla desde la app.
- Si la app de CENESPHE sigue siendo HTML en Chrome: `navigator.share({files:[file], text})`, unas 15 líneas y sin APK. Requiere que el usuario toque el botón y hay que probarlo en el teléfono.
