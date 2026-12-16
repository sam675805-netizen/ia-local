#!/bin/bash
# Prepara lo que va DENTRO del APK:
#   1. el disco del invitado CON HERMES DENTRO, construido con la receta MIT de
#      romeomile/Hermes-Android-Linux (no se copia su imagen publicada)
#   2. QEMU arm64 (paquetes de Termux) y solo las librerías que usa el binario
#
# Deja: assets/base.qcow2, assets/vmlinuz-virt, assets/initramfs-virt,
#       assets/arranque.conf, imagen-info.txt y libs/*.so
# Necesita root (chroot), qemu-img, mke2fs y binfmt de aarch64.
set -e
AQUI="$(cd "$(dirname "$0")" && pwd)"
export AQUI
if [ -n "$TRAB" ] && [ -d "$TRAB" ]; then
  : # carpeta de trabajo dada (para reintentar sin volver a bajar)
else
  TRAB="$(mktemp -d)"
  trap 'rm -rf "$TRAB"' EXIT
fi
mkdir -p "$AQUI/libs" "$AQUI/assets"
cd "$TRAB"

echo "1/4 receta del invitado (MIT, romeomile/Hermes-Android-Linux)"
# Pin a un commit concreto: el parche del piso de contexto (2a) se ancla a una
# linea de la receta, y asi una corrida futura no cambia de receta por sorpresa.
PIN="${HERMES_ANDROID_COMMIT:-b1bcdc9e4ea779380c4539abeeed761aa9c3c5ba}"
rm -rf hermes-android
git clone --depth 1 https://github.com/romeomile/Hermes-Android-Linux.git hermes-android
if [ "$PIN" != "main" ]; then (cd hermes-android && git fetch --depth 1 origin "$PIN" && git checkout -q FETCH_HEAD); fi
(cd hermes-android && git log -1 --format='   commit %H %ad')
cp hermes-android/LICENSE "$AQUI/LICENSE-romeomile-Hermes-Android-Linux.txt"

echo "2a/4 bajar el piso de contexto DENTRO de la imagen (antes de empaquetarla)"
# Hermes exige una ventana minima de 64.000 tokens (agent/model_metadata.py:
# MINIMUM_CONTEXT_LENGTH). Es politica de Hermes, no del modelo, y en un telefono
# no cabe. Se baja a 8.192 aqui, cuando se construye la imagen, y no al vuelo:
# el gateway carga ese modulo al arrancar, asi que editarlo con el invitado ya
# encendido no cambia nada en el proceso que esta corriendo (eso es exactamente
# lo que paso en la corrida 16).
python3 - "$TRAB/hermes-android/image/build_guest_image.sh" "$AQUI/piso-contexto.sh" <<'PARCHERECETA'
import sys
receta, bloque_path = sys.argv[1], sys.argv[2]
s = open(receta, encoding='utf-8').read()
bloque = open(bloque_path, encoding='utf-8').read()
ancla = ('guest_run /bin/sh -c "python3 -m pip install --break-system-packages '
         '--no-index --find-links=/wheels --no-compile --upgrade aiohttp"\n')
if 'PISO_CONTEXTO_IA_LOCAL' in s:
    sys.exit('error: el ajuste del piso de contexto ya estaba en la receta')
if ancla not in s:
    sys.exit('error: la receta cambio y ya no encuentro donde insertar el ajuste '
             'del piso de contexto (busque la instalacion de aiohttp)')
s = s.replace(ancla, ancla + bloque, 1)
open(receta, 'w', encoding='utf-8').write(s)
print('   receta parcheada: el piso se escribe en la imagen antes de empaquetarla')
PARCHERECETA

echo "2/4 construir el disco con Hermes dentro (tarda)"
bash hermes-android/image/build_guest_image.sh
# Su script escribe siempre en app/src/main/assets/vm/base.qcow2.gz y no toma
# carpeta de salida por variable, así que se lee de ahí.
VMSRC="$TRAB/hermes-android/app/src/main/assets/vm"
[ -s "$VMSRC/base.qcow2.gz" ] || { echo "error: la receta no dejó base.qcow2.gz"; exit 1; }
gzip -t "$VMSRC/base.qcow2.gz" || { echo "error: el .gz del disco está dañado"; exit 1; }
gunzip -c "$VMSRC/base.qcow2.gz" > "$AQUI/assets/base.qcow2"
cp "$VMSRC/vmlinuz-virt" "$AQUI/assets/vmlinuz-virt"
cp "$VMSRC/initramfs-virt" "$AQUI/assets/initramfs-virt"
echo "   disco: $(stat -c%s "$AQUI/assets/base.qcow2") bytes"
echo "   kernel: $(stat -c%s "$AQUI/assets/vmlinuz-virt") | initramfs: $(stat -c%s "$AQUI/assets/initramfs-virt")"

# Cómo hay que arrancar ese disco: con tabla de particiones se monta la partición,
# sin ella el disco entero. Se decide aquí y se guarda para la prueba y para la app.
RAW="$TRAB/hermes-android/.image-build/base.raw"
INFO="$AQUI/imagen-info.txt"
{
    echo "== imagen-info $(date -u +%Y-%m-%dT%H:%M:%SZ) =="
    echo "--- qemu-img info del base.qcow2 ---"
    qemu-img info "$AQUI/assets/base.qcow2" 2>&1
    echo "--- tamaño del archivo ---"
    stat -c '%n %s bytes' "$AQUI/assets/base.qcow2" 2>&1
    if [ -f "$RAW" ]; then
        echo "--- tabla de particiones (sfdisk -d) ---"
        sfdisk -d "$RAW" 2>&1 | head -20
        echo "--- fdisk -l ---"
        fdisk -l "$RAW" 2>&1 | head -20
        echo "--- tipo de sistema de archivos (blkid -p) ---"
        blkid -p "$RAW" 2>&1
        echo "--- cabecera ext4 (dumpe2fs -h) ---"
        dumpe2fs -h "$RAW" 2>&1 | head -30
        echo "--- tamaño del raw ---"
        stat -c '%n %s bytes' "$RAW" 2>&1
    else
        echo "(la receta no dejó el .raw, solo el qcow2)"
    fi
} > "$INFO" 2>&1
cat "$INFO"

echo "2c/4 comprobar que el piso quedo DENTRO del disco empaquetado"
# No basta con que el parche se haya ejecutado: se lee el archivo del disco ya
# empaquetado (el mismo que va en el APK) y se comprueba el valor. Si aqui no
# esta, la compilacion se detiene: un APK con el piso viejo no sirve.
PISO_EN_IMAGEN=""
DISCO_LEER="$RAW"
TEMP_RAW=""
if [ ! -f "$DISCO_LEER" ] && [ -f "$AQUI/assets/base.qcow2" ]; then
    # La receta no dejo el .raw: se lee el qcow2 que de verdad va en el APK,
    # convertido a raw solo para esta comprobacion.
    echo "   (no hay .raw de la receta: convierto el qcow2 para leerlo)"
    TEMP_RAW="$TRAB/base-para-leer.raw"
    if qemu-img convert -f qcow2 -O raw "$AQUI/assets/base.qcow2" "$TEMP_RAW" 2>/dev/null; then
        DISCO_LEER="$TEMP_RAW"
    else
        DISCO_LEER=""
    fi
fi
if [ -n "$DISCO_LEER" ] && [ -f "$DISCO_LEER" ]; then
    for MOD in /usr/lib/python3.11/site-packages/agent/model_metadata.py \
               /usr/lib/python3.12/site-packages/agent/model_metadata.py \
               /usr/lib/python3.10/site-packages/agent/model_metadata.py; do
        LINEA=$(debugfs -R "cat $MOD" "$DISCO_LEER" 2>/dev/null | grep -m1 'MINIMUM_CONTEXT_LENGTH = ' || true)
        if [ -n "$LINEA" ]; then PISO_EN_IMAGEN="$MOD: $LINEA"; break; fi
    done
fi
if [ -n "$TEMP_RAW" ]; then rm -f "$TEMP_RAW"; fi
case "$PISO_EN_IMAGEN" in
    *8_192*) echo "   piso en la imagen: $PISO_EN_IMAGEN  (OK)";;
    *) echo "error: el disco empaquetado NO trae el piso de contexto en 8.192."
       echo "       encontrado: ${PISO_EN_IMAGEN:-nada (no pude leer el modulo del disco)}"
       exit 1;;
esac
{
    echo "--- piso de contexto dentro de la imagen ---"
    echo "$PISO_EN_IMAGEN"
} >> "$INFO"

ROOT_DEV=/dev/vda
PARTICIONES=0
if [ -f "$RAW" ]; then
    PARTICIONES=$(sfdisk -d "$RAW" 2>/dev/null | grep -c 'start=' || true)
fi
[ "${PARTICIONES:-0}" -gt 0 ] && ROOT_DEV=/dev/vda1
ROOT_FSTYPE=ext4
if [ -f "$RAW" ]; then
    T=$(blkid -p -s TYPE -o value "$RAW" 2>/dev/null || true)
    [ -n "$T" ] && ROOT_FSTYPE="$T"
fi
{
    echo "# cómo arrancar el disco que viene en assets/"
    echo "ROOT_DEV=$ROOT_DEV"
    echo "ROOT_FSTYPE=$ROOT_FSTYPE"
    echo "PARTICIONES=$PARTICIONES"
} > "$AQUI/assets/arranque.conf"
echo "   arranque: $(tr '\n' ' ' < "$AQUI/assets/arranque.conf")"

echo "3/4 índice de paquetes de Termux"
curl -sSfL --retry 3 -o Packages \
  "https://packages.termux.dev/apt/termux-main/dists/stable/main/binary-aarch64/Packages"

echo "4/4 QEMU y sus dependencias (solo las que usa el binario)"
mkdir -p debs x
python3 - <<'PY'
import os
txt = open('Packages', encoding='utf-8', errors='replace').read()
pkgs = {}
for b in txt.split('\n\n'):
    d = {}
    for l in b.splitlines():
        if ':' not in l: continue
        k, v = l.split(':', 1)
        k = k.strip()
        if k in ('Package', 'Filename', 'Depends', 'Size'): d[k] = v.strip()
    if d.get('Package'): pkgs[d['Package']] = d
raiz = 'qemu-system-aarch64-headless'
vistos, cola = set(), [raiz]
while cola:
    p = cola.pop()
    if p in vistos: continue
    vistos.add(p)
    for dep in (pkgs.get(p, {}).get('Depends') or '').split(','):
        dep = dep.strip().split('(')[0].split('|')[0].strip()
        if dep and dep not in vistos: cola.append(dep)
faltan = [p for p in vistos if p not in pkgs]
if faltan: raise SystemExit('paquetes sin índice: %s' % faltan)
with open('urls.txt', 'w') as f:
    for p in sorted(vistos):
        f.write('https://packages.termux.dev/apt/termux-main/%s\n' % pkgs[p]['Filename'])
print('   paquetes a bajar:', len(vistos))
PY
while read -r U; do F=$(basename "$U"); [ -f "debs/$F" ] || curl -sSfL --retry 3 -o "debs/$F" "$U"; done < urls.txt
[ -n "$(ls -A debs 2>/dev/null)" ] || { echo "error: no se bajó ningún paquete de Termux"; exit 1; }
for d in debs/*.deb; do n=$(basename "$d" .deb); mkdir -p "x/$n"; (cd "x/$n" && ar x "../../$d" && tar xf data.tar.xz); done

python3 - <<'PY'
import subprocess, glob, os, shutil, sys
raiz = os.path.abspath('x')

def dyn(p):
    out = subprocess.run(['readelf', '-d', p], capture_output=True, text=True).stdout
    son, need = None, []
    for l in out.splitlines():
        if 'SONAME' in l: son = l.split('[')[1].rstrip(']')
        if 'NEEDED' in l: need.append(l.split('[')[1].rstrip(']'))
    return son, need

so = {}
for f in glob.glob(raiz + '/**/*.so*', recursive=True):
    if not os.path.isfile(f) or os.path.islink(f): continue
    so.setdefault(os.path.basename(f), f)
    son, _ = dyn(f)
    if son: so.setdefault(son, f)

cand = glob.glob(raiz + '/**/qemu-system-aarch64', recursive=True)
if not cand: sys.exit('no encontre el binario de qemu entre los paquetes')
bin_qemu = cand[0]

sistema = {'libc.so','libm.so','libdl.so','liblog.so','libandroid.so','libnativehelper.so',
           'libnativewindow.so','libGLESv2.so','libEGL.so','libOpenSLES.so','libjnigraphics.so',
           'libvulkan.so','libstdc++.so'}
vistos, cola, falta = set(), [bin_qemu], set()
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
# Cada libreria se guarda con su SONAME exacto: es el nombre que el enlazador va
# a buscar. Nombres como libz.so.1 NO terminan en .so, y Android solo extrae de
# lib/<abi>/ los que terminan en .so: por eso estas van como assets y la app las
# copia a su carpeta al arrancar.
copiadas = []
for p in vistos:
    if p == bin_qemu: continue
    son, _ = dyn(p)
    nombre = son or os.path.basename(p)
    shutil.copy2(p, os.path.join(dest, nombre))
    copiadas.append(nombre)
shutil.copy2(bin_qemu, os.path.join(dest, 'libqemu.so'))
for f in glob.glob(dest + '/*'): os.chmod(f, 0o755)
with open(dest + '/necesarias-qemu.txt', 'w') as f:
    for n in sorted(copiadas): f.write(n + chr(10))
print('   librerias copiadas: %d' % (len(copiadas) + 1))
print('   con nombre versionado (van como assets): %d' % len([n for n in copiadas if not n.endswith('.so')]))
PY

echo "comprobación final de libs/"
python3 - "$AQUI/libs" <<'PY'
import subprocess, glob, os, sys
L = sys.argv[1]
sistema = {'libc.so','libm.so','libdl.so','liblog.so','libandroid.so','libnativehelper.so',
           'libnativewindow.so','libGLESv2.so','libEGL.so','libOpenSLES.so','libjnigraphics.so',
           'libvulkan.so'}
def dyn(p):
    out = subprocess.run(['readelf', '-d', p], capture_output=True, text=True).stdout
    son, need = None, []
    for l in out.splitlines():
        if 'SONAME' in l: son = l.split('[')[1].rstrip(']')
        if 'NEEDED' in l: need.append(l.split('[')[1].rstrip(']'))
    return son, need
tenemos = set()
for f in glob.glob(L + '/*'):
    tenemos.add(os.path.basename(f))
    son, _ = dyn(f)
    if son: tenemos.add(son)
faltan = {}
for f in glob.glob(L + '/*'):
    for n in dyn(f)[1]:
        if n in sistema or n in tenemos: continue
        faltan.setdefault(n, []).append(os.path.basename(f))
print('   archivos en libs/: %d' % len(tenemos))
print('   sin resolver:', faltan if faltan else 'ninguna')
if len(tenemos) < 10: sys.exit('quedaron muy pocas librerías en libs/')
if faltan: sys.exit(1)
PY
echo "listo: libs/ y assets/ preparados"
du -sh "$AQUI/libs" "$AQUI/assets"
