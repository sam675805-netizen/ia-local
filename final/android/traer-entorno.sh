#!/bin/bash
# Prepara lo que va dentro del APK:
#   - QEMU arm64 (paquetes de Termux) y solo las librerías que usa
#   - el disco del invitado CON HERMES DENTRO, construido con la receta MIT de
#     romeomile/Hermes-Android-Linux (no se copia su imagen publicada)
#   - kernel e initramfs de Alpine virt
# Necesita root (chroot), qemu-img, mke2fs y binfmt de aarch64.
set -e
AQUI="$(cd "$(dirname "$0")" && pwd)"
export AQUI
TRAB="${TRAB:-$(mktemp -d)}"
[ -n "$TRAB_FIJO" ] || trap 'rm -rf "$TRAB"' EXIT
mkdir -p "$AQUI/libs" "$AQUI/assets"
cd "$TRAB"

comprobar() { R=$(sha256sum "$1" | cut -d' ' -f1); [ "$R" = "$2" ] || { echo "sha256 distinto en $1"; exit 1; }; }

echo "1/4 receta del invitado (MIT, romeomile/Hermes-Android-Linux)"
PIN="${HERMES_ANDROID_COMMIT:-main}"
rm -rf hermes-android
git clone --depth 1 https://github.com/romeomile/Hermes-Android-Linux.git hermes-android
if [ "$PIN" != "main" ]; then (cd hermes-android && git fetch --depth 1 origin "$PIN" && git checkout -q FETCH_HEAD); fi
(cd hermes-android && git log -1 --format='   commit %H %ad')
cp hermes-android/LICENSE "$AQUI/LICENSE-romeomile-Hermes-Android-Linux.txt"

echo "2/4 construir el disco con Hermes dentro (tarda)"
bash hermes-android/image/build_guest_image.sh
# Su script escribe siempre en app/src/main/assets/vm/base.qcow2.gz y no toma
# carpeta de salida por variable, así que se lee de ahí.
VMSRC="$TRAB/hermes-android/app/src/main/assets/vm"
gzip -t "$VMSRC/base.qcow2.gz" || { echo "el .gz del disco está dañado"; exit 1; }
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
        echo "--- etiqueta y tamaño en bytes del raw ---"
        stat -c '%n %s bytes' "$RAW" 2>&1
    else
        echo "(la receta no dejó el .raw, solo el qcow2)"
    fi
} > "$INFO" 2>&1
cat "$INFO"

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

echo "3/4 QEMU arm64 y sus librerías (paquetes de Termux)"
curl -sSfL --retry 3 -o Packages "https://packages.termux.dev/apt/termux-main/dists/stable/main/binary-aarch64/Packages"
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
        if k.strip() in ('Package','Filename','Depends'): d[k.strip()] = v.strip()
    if d.get('Package'): pkgs[d['Package']] = d
vistos, cola = set(), ['qemu-system-aarch64-headless']
while cola:
    p = cola.pop()
    if p in vistos: continue
    vistos.add(p)
    for dep in (pkgs.get(p, {}).get('Depends') or '').split(','):
        dep = dep.strip().split('(')[0].split('|')[0].strip()
        if dep and dep not in vistos: cola.append(dep)
faltan = [p for p in vistos if p not in pkgs]
if faltan: raise SystemExit('sin índice: %s' % faltan)
open('urls.txt','w').write('\n'.join('https://packages.termux.dev/apt/termux-main/'+pkgs[p]['Filename'] for p in sorted(vistos)))
print('   paquetes:', len(vistos))
PY
while read -r U; do F=$(basename "$U"); [ -f "debs/$F" ] || curl -sSfL --retry 3 -o "debs/$F" "$U"; done < urls.txt
for d in debs/*.deb; do n=$(basename "$d" .deb); mkdir -p "x/$n"; (cd "x/$n" && ar x "../../$d" && tar xf data.tar.xz); done
python3 - <<'PY'
import subprocess, glob, os, shutil, sys
raiz = os.path.abspath('x')
def dyn(p):
    out = subprocess.run(['readelf','-d',p], capture_output=True, text=True).stdout
    son, need = None, []
    for l in out.splitlines():
        if 'SONAME' in l: son = l.split('[')[1].rstrip(']')
        if 'NEEDED' in l: need.append(l.split('[')[1].rstrip(']'))
    return son, need
so = {}
for f in glob.glob(raiz+'/**/*.so*', recursive=True):
    if not os.path.isfile(f) or os.path.islink(f): continue
    so.setdefault(os.path.basename(f), f)
    son,_ = dyn(f)
    if son: so.setdefault(son, f)
bin_qemu = glob.glob(raiz+'/**/qemu-system-aarch64', recursive=True)[0]
sistema = {'libc.so','libm.so','libdl.so','liblog.so','libandroid.so','libnativehelper.so','libnativewindow.so','libGLESv2.so','libEGL.so','libOpenSLES.so','libjnigraphics.so','libvulkan.so'}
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
if falta: sys.exit('librerías sin resolver: %s' % sorted(falta))
dest = os.environ['AQUI'] + '/libs'
os.makedirs(dest, exist_ok=True)
for p in vistos:
    if p == bin_qemu: continue
    shutil.copy2(p, os.path.join(dest, os.path.basename(p)))
shutil.copy2(bin_qemu, os.path.join(dest, 'libqemu.so'))
print('   librerías de QEMU:', len(vistos))
PY

echo "4/4 listo"
du -sh "$AQUI/libs" "$AQUI/assets"
