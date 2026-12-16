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
curl -sSfL --retry 3 -o llama.deb  "$B/l/llama-cpp/llama-cpp_1.1.1-4_aarch64.deb"
curl -sSfL --retry 3 -o libcxx.deb "$B/libc/libc++/libc++_30_aarch64.deb"
curl -sSfL --retry 3 -o spawn.deb  "$B/liba/libandroid-spawn/libandroid-spawn_0.3_aarch64.deb"
curl -sSfL --retry 3 -o ssl.deb    "$B/o/openssl/openssl_1:4.1.1_aarch64.deb"
comprobar llama.deb  36c23fea0cc0e1daadc6c14c2672efd083abd1135557b1f3edab9719c58c3c79
comprobar libcxx.deb 53d0b84a7ba7459024257cb94d5b136fe13ef858567f65a8064b35950799f2ca
comprobar spawn.deb  7988fa788ef48ab5da9660443905a2e4099ac36221739d72f5c39acc644b4d1c
comprobar ssl.deb    7fc9cc8ce4e8212cabb70d782dbfdebffab1a42a5f9aee15b706be19e51a5368
for d in llama libcxx spawn ssl; do mkdir -p "x_$d" && (cd "x_$d" && ar x "../$d.deb" && tar xf data.tar.xz); done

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
echo "libs/ listo: $(ls "$AQUI/libs" | wc -l) archivos"
