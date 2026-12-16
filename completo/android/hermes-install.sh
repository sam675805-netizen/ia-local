#!/bin/bash
# Mete Hermes DENTRO de la imagen del invitado, en la compilación, y lo prueba.
#
# Corre en el runner (necesita root para chroot y qemu-aarch64-static para ejecutar
# arm64):
#   - instala dentro del disco lo que Hermes necesita (git, curl, bash, node, python)
#   - clona el repositorio original de Hermes y corre SU scripts/install.sh
#   - corre su "hermes pm install" tal cual
#   - apunta el proveedor al modelo (10.0.2.2:8765 en el teléfono, o el que diga BASE_MODELO)
#   - hace una pregunta real y FALLA la compilación si no contesta
#
# No se reescribe el código de Hermes. Lo que haya que adaptar se anota en
# ADAPTACIONES.md con el motivo.
set -e
AQUI="$(cd "$(dirname "$0")" && pwd)"
DISCO="${1:-$AQUI/assets/vm/base.img}"
MONTAJE="$(mktemp -d)"
REPO="${HERMES_REPO_URL:-https://github.com/NousResearch/hermes-agent.git}"
RAMA="${HERMES_BRANCH:-main}"
BASE_MODELO="${BASE_MODELO:-http://10.0.2.2:8765/v1}"
QEMU_AARCH64="${QEMU_AARCH64:-$(command -v qemu-aarch64-static || echo /usr/bin/qemu-aarch64-static)}"

echo "0/6 preparando"
[ -f "$DISCO" ] || { echo "falta el disco $DISCO"; exit 1; }
[ -x "$QEMU_AARCH64" ] || { echo "falta qemu-aarch64-static"; exit 1; }
mount -o loop "$DISCO" "$MONTAJE"
limpiar() {
  umount "$MONTAJE/dev" 2>/dev/null || true
  umount "$MONTAJE/proc" 2>/dev/null || true
  umount "$MONTAJE/sys" 2>/dev/null || true
  umount "$MONTAJE" 2>/dev/null || true
  rmdir "$MONTAJE" 2>/dev/null || true
}
trap limpiar EXIT
cp "$QEMU_AARCH64" "$MONTAJE/usr/bin/qemu-aarch64-static"
cp /etc/resolv.conf "$MONTAJE/etc/resolv.conf"
mkdir -p "$MONTAJE/dev" "$MONTAJE/proc" "$MONTAJE/sys"
mount -t proc proc "$MONTAJE/proc"
mount -t sysfs sys "$MONTAJE/sys"
mount --bind /dev "$MONTAJE/dev"
echo "   disco montado en $MONTAJE"

# Ejecuta un comando dentro del invitado (arm64 por qemu-user).
dentro() { BASE_MODELO="$BASE_MODELO" chroot "$MONTAJE" /usr/bin/qemu-aarch64-static /bin/sh -c "$1"; }

echo "1/6 paquetes base dentro del invitado"
dentro 'apk update >/dev/null && apk add --no-cache git curl bash nodejs npm python3 py3-pip ca-certificates >/dev/null'
dentro 'python3 -V; node -v; npm -v; git --version'

echo "2/6 Hermes original"
dentro "rm -rf /opt/hermes && git clone --depth 1 --branch $RAMA $REPO /opt/hermes"
dentro 'cd /opt/hermes && git log -1 --format="%H %ad"'

echo "3/6 su instalador, sin tocarlo"
dentro 'cd /opt/hermes && sh scripts/install.sh --non-interactive 2>&1 | tail -40'

echo "4/6 hermes pm install (sus herramientas, node y lo que pida)"
dentro 'export PATH=/root/.local/bin:/usr/local/bin:/usr/bin:/bin:$PATH; cd /opt/hermes && (hermes pm install 2>&1 | tail -40 || true)'
dentro 'export PATH=/root/.local/bin:/usr/local/bin:/usr/bin:/bin:$PATH; (hermes --version 2>&1 || echo "hermes no quedó en PATH")'

echo "5/6 proveedor y servicio de arranque"
# Los archivos se escriben desde el host sobre el disco montado: menos comillas que
# pasar por dos capas de shell.
mkdir -p "$MONTAJE/etc/profile.d" "$MONTAJE/etc/local.d" "$MONTAJE/etc/runlevels/default" "$MONTAJE/root"
cat > "$MONTAJE/etc/profile.d/entorno.sh" <<SH
export OPENAI_BASE_URL=$BASE_MODELO
export OPENAI_API_KEY=local
export PATH=/root/.local/bin:\$PATH
SH
chmod +x "$MONTAJE/etc/profile.d/entorno.sh"

cat > "$MONTAJE/etc/local.d/hermes.start" <<SH
#!/bin/sh
export PATH=/root/.local/bin:/usr/local/bin:/usr/bin:/bin
export OPENAI_BASE_URL=$BASE_MODELO
export OPENAI_API_KEY=local
# No se asume el subcomando: se prueba en orden y se queda el primero que aguante.
for cmd in "hermes gateway --host 0.0.0.0 --port 8642" \
           "hermes serve --host 0.0.0.0 --port 8642" \
           "hermes dashboard --port 8642" \
           "hermes api --port 8642"; do
  echo "[hermes.start] probando: \$cmd"
  \$cmd >/var/log/hermes.log 2>&1 &
  PID=\$!
  sleep 30
  if kill -0 \$PID 2>/dev/null; then
    echo "[hermes.start] arrancado con: \$cmd"
    wait \$PID
    exit 0
  fi
  echo "[hermes.start] no aguantó: \$cmd"
done
echo "[hermes.start] ninguno quedó vivo; mira /var/log/hermes.log"
SH
chmod +x "$MONTAJE/etc/local.d/hermes.start"
ln -sf /etc/init.d/local "$MONTAJE/etc/runlevels/default/local"

dentro 'export PATH=/root/.local/bin:/usr/local/bin:/usr/bin:/bin:$PATH; (hermes --help 2>&1 || true) | head -60' | tee "$AQUI/../hermes-ayuda.txt"

echo "6/6 prueba real: una frase de Hermes"
SALIDA=$(dentro 'export PATH=/root/.local/bin:/usr/local/bin:/usr/bin:/bin:$PATH; export OPENAI_BASE_URL='"$BASE_MODELO"'; export OPENAI_API_KEY=local; cd /root && timeout 900 hermes -p "Di en una sola frase quien eres." 2>&1 | tail -25' || true)
echo "----- salida de Hermes -----"
echo "$SALIDA"
echo "----------------------------"
echo "$SALIDA" > "$AQUI/../prueba-hermes.txt"
if [ -z "$SALIDA" ]; then
  echo "LA PRUEBA FALLÓ: Hermes no devolvió nada. No se publica."
  exit 1
fi
if echo "$SALIDA" | grep -qiE "traceback|no such file|command not found|connection refused|api key|unauthorized"; then
  echo "LA PRUEBA FALLÓ: Hermes no contestó limpio. No se publica."
  exit 1
fi
echo "PRUEBA OK: Hermes contestó dentro del invitado."
