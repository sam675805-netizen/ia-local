#!/bin/bash
# Trae a ./libs los binarios arm64-v8a que la app ejecuta, y a ./modelo el GGUF.
# Todo de fuentes públicas, con sha256 comprobado. No compila nada.
# Si algo no coincide, se detiene: mejor fallar que armar un APK con otra cosa.
set -e
AQUI="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$AQUI/libs" "$AQUI/modelo" "$AQUI/.tmp" && cd "$AQUI/.tmp"

comprobar() {  # comprobar <archivo> <sha256>
  R=$(sha256sum "$1" | cut -d' ' -f1)
  [ "$R" = "$2" ] || { echo "sha256 distinto en $1"; echo "  esperado: $2"; echo "  obtenido: $R"; exit 1; }
}

echo "1/4 PicoClaw v0.3.1 (Go, MIT) — ya viene empaquetado para Android"
curl -sSfL --retry 3 -o pico.zip \
  "https://github.com/sipeed/picoclaw/releases/download/v0.3.1/picoclaw-android-universal.zip"
comprobar pico.zip fdfc0dbf52af7dfa82022629c902796fb479cc62a483b86cb86d2919b8f191ee
unzip -o -q pico.zip -d pico   # el zip ya trae arm64-v8a/libpicoclaw*.so en la raiz
cp pico/arm64-v8a/libpicoclaw.so pico/arm64-v8a/libpicoclaw-web.so "$AQUI/libs/"

echo "2/4 llama.cpp para Android (paquetes de Termux, bionic) y sus dependencias"
B=https://packages.termux.dev/apt/termux-main/pool/main
curl -sSfL -o llama.deb  "$B/l/llama-cpp/llama-cpp_1.1.1-4_aarch64.deb"
curl -sSfL -o libcxx.deb "$B/libc/libc++/libc++_30_aarch64.deb"
curl -sSfL -o spawn.deb  "$B/liba/libandroid-spawn/libandroid-spawn_0.3_aarch64.deb"
curl -sSfL -o ssl.deb    "$B/o/openssl/openssl_1:4.1.1_aarch64.deb"
comprobar llama.deb  36c23fea0cc0e1daadc6c14c2672efd083abd1135557b1f3edab9719c58c3c79
comprobar libcxx.deb 53d0b84a7ba7459024257cb94d5b136fe13ef858567f65a8064b35950799f2ca
comprobar spawn.deb  7988fa788ef48ab5da9660443905a2e4099ac36221739d72f5c39acc644b4d1c
comprobar ssl.deb    7fc9cc8ce4e8212cabb70d782dbfdebffab1a42a5f9aee15b706be19e51a5368
for d in llama libcxx spawn ssl; do mkdir -p x_$d && (cd x_$d && ar x ../$d.deb && tar xf data.tar.xz); done
U=data/data/com.termux/files/usr
cp x_llama/$U/bin/llama-server "$AQUI/libs/libllama-server.so"
for f in libllama-server-impl libllama-common libmtmd libllama libggml libggml-base \
         libggml-cpu-android_armv8.0_1 libggml-cpu-android_armv8.2_1 libggml-cpu-android_armv9.2_1; do
  cp "x_llama/$U/lib/$f.so" "$AQUI/libs/"
done
cp x_ssl/$U/lib/libssl.so.4 x_ssl/$U/lib/libcrypto.so.4 "$AQUI/libs/"
cp x_libcxx/$U/lib/libc++_shared.so "$AQUI/libs/"
cp x_spawn/$U/lib/libandroid-spawn.so "$AQUI/libs/"
chmod +x "$AQUI/libs"/*.so

echo "3/4 modelo: Qwen3 1.7B, Q4_K_M (1.107.409.472 bytes)"
curl -sSfL --retry 3 -o gguf \
  "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf"
comprobar gguf b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897
mv gguf "$AQUI/modelo/qwen3-1.7b.gguf"

echo "4/4 comprobar que no falte ninguna librería"
python3 - "$AQUI/libs" <<'PY'
import subprocess, os, glob, sys
L=sys.argv[1]
sistema={'libc.so','libm.so','libdl.so','liblog.so','libz.so','libandroid.so','libstdc++.so',
         'libnativehelper.so','libnativewindow.so','libGLESv2.so','libEGL.so','libOpenSLES.so',
         'libjnigraphics.so','libvulkan.so'}
def needed(p):
    out=subprocess.run(['readelf','-d',p],capture_output=True,text=True).stdout
    return [l.split('[')[1].rstrip(']') for l in out.splitlines() if 'NEEDED' in l]
tenemos={os.path.basename(f) for f in glob.glob(L+'/*')}
faltan={}
for f in sorted(glob.glob(L+'/*')):
    for n in needed(f):
        if n in sistema or n in tenemos: continue
        faltan.setdefault(n,[]).append(os.path.basename(f))
print('librerias:', len(tenemos), '| sin resolver:', faltan if faltan else 'ninguna')
if faltan: sys.exit(1)
PY
rm -rf "$AQUI/.tmp"
echo "listo: $(ls "$AQUI/libs" | wc -l) archivos en libs/, modelo en modelo/"

