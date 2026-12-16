#!/bin/bash
# Prepara las dos cosas que van dentro del APK junto al invitado:
#   1. el modelo Qwen3 1.7B (GGUF) — preinstalado, cero descargas al abrir
#   2. llama.cpp para arm64 con sus librerías, para servirlo desde el teléfono
#
# Las librerías se guardan con su SONAME exacto (libz.so.1, libssl.so.4, ...).
# Android solo extrae de lib/<abi>/ los archivos que terminan en .so, así que
# todo lo que no sea un ejecutable va como asset y la app lo copia a su carpeta.
set -e
AQUI="$(cd "$(dirname "$0")" && pwd)"; export AQUI
TRAB="$(mktemp -d)"; trap 'rm -rf "$TRAB"' EXIT
mkdir -p "$AQUI/libs" "$AQUI/assets/modelo"; cd "$TRAB"
comprobar() { R=$(sha256sum "$1" | cut -d' ' -f1); [ "$R" = "$2" ] || { echo "sha256 distinto en $1"; exit 1; }; }
B=https://packages.termux.dev/apt/termux-main/pool/main
# llama.cpp 1.2.0. La 1.1.1-4 ya no existe en Termux (daba 404) y esta trae mas
# dependencias que la vieja: ahora arrastra libcurl, y detras vienen nghttp2/3,
# ngtcp2, ssh2, openssl3, zlib, zstd, lzma y ca-certificates. Los sha256 son los
# que publica el propio indice de Termux (Packages), comprobados bajando cada
# archivo: si Termux cambia un paquete, esto se detiene en vez de compilar con
# otra cosa.
baja_deb() {   # nombre  ruta-en-el-indice  sha256
    curl -sSfL --retry 3 -o "$1.deb" "$B/$2"
    comprobar "$1.deb" "$3"
}
baja_deb llama          l/llama-cpp/llama-cpp_1.2.0_aarch64.deb                       5323768dfc23a34bea720fee121741f68c0701e759e83e13ceae063707ece06e
baja_deb libcxx         libc/libc++/libc++_30_aarch64.deb                             53d0b84a7ba7459024257cb94d5b136fe13ef858567f65a8064b35950799f2ca
baja_deb spawn          liba/libandroid-spawn/libandroid-spawn_0.3_aarch64.deb        7988fa788ef48ab5da9660443905a2e4099ac36221739d72f5c39acc644b4d1c
baja_deb curl           libc/libcurl/libcurl_8.24.0-1_aarch64.deb                     b3c1eda3d9a32abeb81086e795cddfb61d97158d3fa167b894718922e29179e0
baja_deb nghttp2        libn/libnghttp2/libnghttp2_1.71.0_aarch64.deb                 ae33e7b21e0636be8686b9b13a20e31267f047f69cb26b4befd70c9a9bae221e
baja_deb nghttp3        libn/libnghttp3/libnghttp3_1.19.0_aarch64.deb                 8bb6fa31f9281cd48047ec9a571cadf153538f5b38f0203ad7a4e221344b14a6
baja_deb ngtcp2         libn/libngtcp2/libngtcp2_1.26.0-1_aarch64.deb                 b6323bea0e0c758092ebfda42fca02da224acd36ac220f50b3a8403a4624b705
baja_deb ssh2           libs/libssh2/libssh2_1.11.1-3_aarch64.deb                     7116d89d473ea508412204f9ee3cb318274bacd96b49218b3d4193778aa3e0f8
baja_deb ssl            o/openssl/openssl_1:4.1.1_aarch64.deb                          7fc9cc8ce4e8212cabb70d782dbfdebffab1a42a5f9aee15b706be19e51a5368
baja_deb openssl3       o/openssl3/openssl3_3.6.5_aarch64.deb                          8efc6eb4dc623d669ede8da9c05a52e263ea676d394cc6560cfade0d55ffdcf4
baja_deb zlib           z/zlib/zlib_1.4_aarch64.deb                                   e3027565ae50bcd8ba5113c988b589754ae192c9cc3e6afbe3e4ed7c06b2598e
baja_deb zstd           z/zstd/zstd_1.6.0_aarch64.deb                                 c487af7d68664585cc5187330acc7a7a054614cb742fcbb1d8a62e214bb3368a
baja_deb lzma           libl/liblzma/liblzma_5.8.5_aarch64.deb                        941f2d822b81dd649ff921d14c024f7823ae55d9ddb085292634a9eb430b0de7
for d in llama libcxx spawn curl nghttp2 nghttp3 ngtcp2 ssh2 ssl openssl3 zlib zstd lzma; do
    mkdir -p "x_$d" && (cd "x_$d" && ar x "../$d.deb" && tar xf data.tar.xz)
done

python3 - <<'PY'
import subprocess, glob, os, shutil, sys
def dyn(p):
    out = subprocess.run(['readelf', '-d', p], capture_output=True, text=True).stdout
    son, need = None, []
    for l in out.splitlines():
        if 'SONAME' in l: son = l.split('[')[1].rstrip(']')
        if 'NEEDED' in l: need.append(l.split('[')[1].rstrip(']'))
    return son, need
so = {}
for f in glob.glob('x_*' + '/**/*.so*', recursive=True):
    if not os.path.isfile(f) or os.path.islink(f): continue
    so.setdefault(os.path.basename(f), f)
    son, _ = dyn(f)
    if son: so.setdefault(son, f)
cand = glob.glob('x_*' + '/**/bin/llama-server', recursive=True)
if not cand: sys.exit('no encontre llama-server entre los paquetes')
bin_llama = cand[0]
sistema = {'libc.so','libm.so','libdl.so','liblog.so','libandroid.so','libnativehelper.so',
           'libnativewindow.so','libGLESv2.so','libEGL.so','libOpenSLES.so','libjnigraphics.so',
           'libvulkan.so','libstdc++.so'}
vistos, cola, falta = set(), [bin_llama], set()
while cola:
    p = cola.pop()
    if p in vistos: continue
    vistos.add(p)
    for n in dyn(p)[1]:
        if n in sistema: continue
        f = so.get(n)
        if f: cola.append(f)
        else: falta.add(n)
if falta: sys.exit('librerias sin resolver: %s' % sorted(falta))
dest = os.environ['AQUI'] + '/libs'
os.makedirs(dest, exist_ok=True)
copiadas = []
for p in vistos:
    if p == bin_llama: continue
    son, _ = dyn(p)
    nombre = son or os.path.basename(p)
    shutil.copy2(p, os.path.join(dest, nombre))
    copiadas.append(nombre)
shutil.copy2(bin_llama, os.path.join(dest, 'libllama-server.so'))
for f in glob.glob(dest + '/*'): os.chmod(f, 0o755)
with open(dest + '/necesarias-llama.txt', 'w') as f:
    for n in sorted(copiadas): f.write(n + chr(10))
print('   librerias de llama.cpp: %d' % (len(copiadas) + 1))
print('   con nombre versionado (van como assets): %d' % len([n for n in copiadas if not n.endswith('.so')]))
PY

# El modelo va DENTRO del APK: se baja aquí, se comprueba su huella y se deja en
# assets/modelo/. La app lo copia a su carpeta la primera vez; no descarga nada.
echo "modelo Qwen3 1.7B para meter en el APK"
curl -sSfL --retry 3 -o qwen3-1.7b.gguf \
  "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf"
comprobar qwen3-1.7b.gguf b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897
[ "$(stat -c%s qwen3-1.7b.gguf)" = "1107409472" ] || { echo "el modelo no tiene el tamaño esperado"; exit 1; }
cp qwen3-1.7b.gguf "$AQUI/assets/modelo/qwen3-1.7b.gguf"
echo "   modelo incluido: $(stat -c%s "$AQUI/assets/modelo/qwen3-1.7b.gguf") bytes"
# llama.cpp 1.2.0 ya no lleva el backend de CPU pegado al binario: libggml.so los
# busca con dlopen (ggml_backend_load_all, prefijo "libggml-") en la misma carpeta.
# Esos archivos NO salen en el cierre de NEEDED, asi que hay que copiarlos a mano o
# el servidor del modelo arranca sin CPU y no contesta nada.
COPIADOS_CPU=0
for f in x_llama/data/data/com.termux/files/usr/lib/libggml-cpu-android_*.so; do
    [ -f "$f" ] || continue
    cp -f "$f" "$AQUI/libs/"
    chmod 755 "$AQUI/libs/$(basename "$f")"
    grep -qx "$(basename "$f")" "$AQUI/libs/necesarias-llama.txt" || echo "$(basename "$f")" >> "$AQUI/libs/necesarias-llama.txt"
    COPIADOS_CPU=$((COPIADOS_CPU+1))
done
echo "   backends de CPU copiados (los carga dlopen, no salen en NEEDED): $COPIADOS_CPU"
[ "$COPIADOS_CPU" -gt 0 ] || { echo "error: no encontre libggml-cpu-android_*.so en el paquete de llama.cpp"; exit 1; }

echo "libs/ listo: $(ls "$AQUI/libs" | wc -l) archivos"
