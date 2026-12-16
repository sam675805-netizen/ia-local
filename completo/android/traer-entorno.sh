#!/bin/bash
# Prepara todo lo que va DENTRO del APK del entorno:
#   - QEMU para arm64 (de los paquetes de Termux) y solo las librerías que de verdad usa
#   - kernel e initramfs de Alpine virt para arm64
#   - disco del sistema: Alpine + Python 3, armado aquí mismo (sin ejecutar nada arm64)
#
# No compila el APK: eso lo hace build.sh. Este script solo deja libs/ y assets/vm/.
# Todo se comprueba por tamaño y sha256; si algo no cuadra, se detiene.
set -e
AQUI="$(cd "$(dirname "$0")" && pwd)"
export AQUI
if [ -n "$TRAB" ] && [ -d "$TRAB" ]; then
  : # carpeta de trabajo dada (para reintentar sin volver a bajar)
else
  TRAB="$(mktemp -d)"
  trap 'rm -rf "$TRAB"' EXIT
fi
mkdir -p "$AQUI/libs" "$AQUI/assets/vm"
cd "$TRAB"

comprobar() {  # comprobar <archivo> <sha256>
  R=$(sha256sum "$1" | cut -d' ' -f1)
  [ "$R" = "$2" ] || { echo "sha256 distinto en $1"; echo "  esperado $2"; echo "  obtenido $R"; exit 1; }
}

echo "1/5 kernel e initramfs de Alpine virt (arm64)"
curl -sSfL --retry 3 -o vmlinuz-virt \
  "https://dl-cdn.alpinelinux.org/alpine/v3.20/releases/aarch64/netboot/vmlinuz-virt"
comprobar vmlinuz-virt 573d0eb4713fc7b631e7242a95fa9d048c60365993658b24d5106a69d0a0e7f2
curl -sSfL --retry 3 -o initramfs-virt \
  "https://dl-cdn.alpinelinux.org/alpine/v3.20/releases/aarch64/netboot/initramfs-virt"
comprobar initramfs-virt 90f5159c2cbf81b5d6ad7b14a314815589a7077d0e8fa4e8aa0403c3fef458ae
cp vmlinuz-virt initramfs-virt "$AQUI/assets/vm/"

echo "2/5 disco del sistema: Alpine + Python"
curl -sSfL --retry 3 -o alpine.tar.gz \
  "https://dl-cdn.alpinelinux.org/alpine/v3.20/releases/aarch64/alpine-minirootfs-3.20.3-aarch64.tar.gz"
comprobar alpine.tar.gz 041fa34a81788242df9e78fa69b97ab45b8ec47ddbf88864755610414a7bf3de
curl -sSfL --retry 3 -o apk-tools.apk \
  "https://dl-cdn.alpinelinux.org/alpine/v3.20/main/x86_64/apk-tools-static-2.14.14-r0.apk"
comprobar apk-tools.apk fb8d27a40ef8b27b436d486d2a29c821227a4d2aa0bac243898ac087da2b685f
mkdir -p apkst && tar xzf apk-tools.apk -C apkst
mkdir -p rootfs && tar xzf alpine.tar.gz -C rootfs
# apk.static es x86_64 y sabe instalar paquetes de otra arquitectura con --arch:
# así el disco se arma sin ejecutar nada arm64.
./apkst/sbin/apk.static --root ./rootfs --arch aarch64 --initdb --no-progress \
  --allow-untrusted -X https://dl-cdn.alpinelinux.org/alpine/v3.20/main -U add python3
cp "$AQUI/prueba.py" rootfs/root/prueba.py
mkdir -p rootfs/etc/local.d rootfs/etc/runlevels/default
cat > rootfs/etc/local.d/prueba.start <<'SH'
#!/bin/sh
/usr/bin/python3 /root/prueba.py
SH
chmod +x rootfs/etc/local.d/prueba.start
ln -sf /etc/init.d/local rootfs/etc/runlevels/default/local
mkdir -p rootfs/etc/profile.d
cat > rootfs/etc/profile.d/entorno.sh <<'SH'
# El modelo corre nativo en el telefono. Desde el invitado, el host es 10.0.2.2.
export OPENAI_BASE_URL=http://10.0.2.2:8765/v1
export OPENAI_API_KEY=local
SH
cp rootfs/etc/profile.d/entorno.sh rootfs/root/entorno.sh
echo "   rootfs: $(du -sh rootfs | cut -f1) instalados"
truncate -s 2600M base.img
mke2fs -q -t ext4 -d rootfs -L raiz base.img
if [ -n "$CON_HERMES" ]; then
  echo "   metiendo Hermes dentro de la imagen (esto tarda)"
  bash "$AQUI/hermes-install.sh" "$TRAB/base.img"
fi
gzip -9 -c base.img > "$AQUI/assets/vm/base.img.gz"
echo "   disco comprimido: $(stat -c%s "$AQUI/assets/vm/base.img.gz") bytes"

echo "3/5 índice de paquetes de Termux"
curl -sSfL --retry 3 -o Packages \
  "https://packages.termux.dev/apt/termux-main/dists/stable/main/binary-aarch64/Packages"

echo "4/5 QEMU y sus dependencias (solo las que usa el binario)"
mkdir -p debs x
python3 - <<'PY'
import os, re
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
if not cand: sys.exit('no encontré el binario de qemu')
bin_qemu = cand[0]
sistema = {'libc.so','libm.so','libdl.so','liblog.so','libandroid.so','libnativehelper.so',
           'libnativewindow.so','libGLESv2.so','libEGL.so','libOpenSLES.so','libjnigraphics.so',
           'libvulkan.so'}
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
libs = [p for p in vistos if p != bin_qemu]
dest = os.environ['AQUI'] + '/libs'
os.makedirs(dest, exist_ok=True)
for p in libs: shutil.copy2(p, os.path.join(dest, os.path.basename(p)))
shutil.copy2(bin_qemu, os.path.join(dest, 'libqemu.so'))
for f in glob.glob(dest + '/*'): os.chmod(f, 0o755)
print('   librerías copiadas: %d' % (len(libs) + 1))
PY

echo "5/5 comprobación final"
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
if faltan: sys.exit(1)
PY
echo "listo: libs/ y assets/vm/ preparados"
du -sh "$AQUI/libs" "$AQUI/assets/vm"
