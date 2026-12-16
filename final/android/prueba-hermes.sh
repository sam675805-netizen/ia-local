#!/bin/bash
# Prueba de punta a punta EN LA MÁQUINA QUE COMPILA: arranca el invitado con
# QEMU, apunta Hermes al modelo nativo y le pide una frase.
#
# Deja SIEMPRE un archivo de diagnóstico en $SALIDA (por defecto, la carpeta del
# script). Sirve para que el resultado se pueda leer en el repo, sin depender de
# los logs de GitHub.
#
# Uso: bash prueba-hermes.sh <carpeta-assets> [url-modelo]
set -u

ASSETS="${1:-}"
MODELO_URL="${2:-http://10.0.2.2:8765/v1}"
AQUI="$(cd "$(dirname "$0")" && pwd)"
SALIDA="${SALIDA:-$AQUI}"
CTRL=17080
AGENTE=18642
TOKEN="prueba$(date +%s)"
QPID=""
TRAB=""
FASE="inicio"
PREGUNTA="Di en una sola frase quien eres."

mkdir -p "$SALIDA" 2>/dev/null || true
RESP="$SALIDA/prueba-hermes-respuesta.txt"
DIAG="$SALIDA/prueba-hermes.txt"
AGLOG="$SALIDA/prueba-hermes-agente.log"
VER="$SALIDA/prueba-hermes-version.txt"
: > "$RESP"; : > "$AGLOG"; : > "$VER"

# Escribe el archivo de diagnóstico completo. Se llama siempre, falle o no.
diagnostico() {
    local codigo="$1"
    {
        echo "# Prueba de Hermes"
        echo
        echo "fecha: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
        echo "resultado: $([ "$codigo" = 0 ] && echo "OK, Hermes contestó" || echo "FALLÓ (código $codigo)")"
        echo "fase donde quedó: $FASE"
        echo "motivo: ${MOTIVO:-(sin motivo registrado)}"
        echo
        echo "## Pregunta"
        echo "$PREGUNTA"
        echo
        echo "## Respuesta cruda"
        if [ -s "$RESP" ]; then cat "$RESP"; else echo "(vacía)"; fi
        echo
        echo "## Versión de Hermes dentro del invitado"
        if [ -s "$VER" ]; then cat "$VER"; else echo "(no se pudo leer)"; fi
        echo
        echo "## Últimas 40 líneas del log del agente"
        if [ -s "$AGLOG" ]; then tail -40 "$AGLOG"; else echo "(no se pudo leer)"; fi
        echo
        echo "## Últimas 40 líneas del arranque de QEMU"
        if [ -n "$TRAB" ] && [ -f "$TRAB/qemu.log" ]; then tail -40 "$TRAB/qemu.log"; else echo "(no hay log de QEMU)"; fi
        echo
        echo "## Entorno donde corrió"
        echo "carpeta del script: $AQUI"
        echo "carpeta de assets: ${ASSETS:-(sin argumento)}"
        echo "usuario: $(id -un 2>/dev/null) uid: $(id -u 2>/dev/null)"
        echo "directorio actual: $(pwd)"
        echo "qemu-system-aarch64: $(command -v qemu-system-aarch64 || echo NO ESTÁ)"
        echo "qemu-img: $(command -v qemu-img || echo NO ESTÁ)"
        echo "curl: $(command -v curl || echo NO ESTÁ)"
        echo "permiso del script: $(ls -l "$AQUI/prueba-hermes.sh" 2>/dev/null || echo 'no se pudo leer')"
        if [ -n "$ASSETS" ] && [ -d "$ASSETS" ]; then
            echo "archivos en assets:"
            ls -l "$ASSETS" 2>&1 | head -20
        else
            echo "la carpeta de assets no existe: ${ASSETS:-(vacío)}"
        fi
        echo
        echo "## Salida completa del script"
        if [ -s "$SALIDA/prueba-salida.txt" ]; then tail -120 "$SALIDA/prueba-salida.txt"; else echo "(no hay archivo de salida)"; fi
    } > "$DIAG" 2>&1
    echo
    echo "diagnóstico escrito en: $DIAG"
}

terminar() {
    local codigo="$1"
    [ -n "$QPID" ] && kill "$QPID" 2>/dev/null
    diagnostico "$codigo"
    exit "$codigo"
}

# Cualquier salida inesperada también deja diagnóstico.
trap 'MOTIVO="${MOTIVO:-fallo inesperado en fase $FASE}"; terminar 1' ERR

# ---------------------------------------------------------------- comprobaciones
FASE="comprobaciones"
MOTIVO=""
echo "== comprobaciones previas =="
echo "pwd: $(pwd)"
echo "script: $AQUI/prueba-hermes.sh ($(ls -l "$AQUI/prueba-hermes.sh" 2>/dev/null))"
[ -n "$ASSETS" ] || { MOTIVO="no se pasó la carpeta de assets como argumento"; terminar 1; }
[ -d "$ASSETS" ] || { MOTIVO="la carpeta de assets no existe: $ASSETS"; terminar 1; }
echo "assets: $ASSETS"
ls -l "$ASSETS"
for f in base.qcow2 vmlinuz-virt initramfs-virt; do
    [ -s "$ASSETS/$f" ] || { MOTIVO="falta el archivo $ASSETS/$f"; terminar 1; }
done
command -v qemu-system-aarch64 >/dev/null || { MOTIVO="no está qemu-system-aarch64"; terminar 1; }
command -v qemu-img >/dev/null || { MOTIVO="no está qemu-img"; terminar 1; }
command -v curl >/dev/null || { MOTIVO="no está curl"; terminar 1; }

TRAB=$(mktemp -d)
FASE="arranque"
echo "== arrancando el invitado =="
cp "$ASSETS/base.qcow2" "$TRAB/" || { MOTIVO="no se pudo copiar el disco"; terminar 1; }
qemu-img create -f qcow2 -b "$ASSETS/base.qcow2" -F qcow2 "$TRAB/overlay.qcow2" 2G >/dev/null \
  || { MOTIVO="qemu-img no pudo crear el overlay"; terminar 1; }

qemu-system-aarch64 -M virt -cpu max -m 1536 -smp 4 \
  -drive if=none,file="$TRAB/overlay.qcow2",id=base,format=qcow2 -device virtio-blk-device,drive=base \
  -netdev "user,id=net0,hostfwd=tcp:127.0.0.1:$CTRL-:7080,hostfwd=tcp:127.0.0.1:$AGENTE-:8642" \
  -device virtio-net-device,netdev=net0 \
  -kernel "$ASSETS/vmlinuz-virt" -initrd "$ASSETS/initramfs-virt" \
  -append "console=ttyAMA0 root=/dev/vda rootfstype=ext4 rootflags=rw modules=virtio_blk,ext4 api_token=$TOKEN quiet" \
  -nographic > "$TRAB/qemu.log" 2>&1 &
QPID=$!

echo "esperando la API de control en 127.0.0.1:$CTRL"
arriba=0
for i in $(seq 1 120); do
    if curl -sf "http://127.0.0.1:$CTRL/health" >/dev/null 2>&1; then arriba=1; echo "control arriba tras $((i*5))s"; break; fi
    sleep 5
done
[ "$arriba" = 1 ] || { MOTIVO="el invitado no abrió la API de control (7080)"; terminar 1; }
curl -s "http://127.0.0.1:$CTRL/health"; echo

FASE="version"
curl -s -X POST "http://127.0.0.1:$CTRL/vm/exec" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"cmd":"hermes --version 2>&1 | head -1; python3 -V 2>&1","timeout":120}' > "$VER" 2>&1 || true
echo "versión: $(head -c 200 "$VER")"

FASE="configuracion"
echo "== apuntando Hermes al modelo del teléfono =="
curl -s -X POST "http://127.0.0.1:$CTRL/agent/config" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d "{\"settings\":{\"model.provider\":\"custom\",\"model.base_url\":\"$MODELO_URL\",\"model.default\":\"local\",\"model.api_key\":\"local\",\"model.context_length\":\"8192\"}}" | head -c 400; echo

FASE="agente"
echo "== arrancando el agente =="
curl -s -X POST "http://127.0.0.1:$CTRL/agent/start" -H "Authorization: Bearer $TOKEN" -d '{}' | head -c 300; echo
echo "esperando el puerto del agente en 127.0.0.1:$AGENTE"
arriba=0
for i in $(seq 1 180); do
    if curl -sf -H "Authorization: Bearer $TOKEN" "http://127.0.0.1:$AGENTE/v1/models" >/dev/null 2>&1; then arriba=1; echo "agente arriba tras $((i*5))s"; break; fi
    sleep 5
done
curl -s -H "Authorization: Bearer $TOKEN" "http://127.0.0.1:$CTRL/agent/log?lines=60" > "$AGLOG" 2>&1 || true
[ "$arriba" = 1 ] || { MOTIVO="el agente de Hermes no abrió el puerto 8642"; terminar 1; }

FASE="pregunta"
echo "== preguntándole a Hermes =="
R=$(curl -s -m 900 -X POST "http://127.0.0.1:$AGENTE/v1/chat/completions" \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d "{\"model\":\"local\",\"messages\":[{\"role\":\"user\",\"content\":\"$PREGUNTA\"}]}")
printf '%s' "$R" > "$RESP"
curl -s -H "Authorization: Bearer $TOKEN" "http://127.0.0.1:$CTRL/agent/log?lines=60" > "$AGLOG" 2>&1 || true
echo "----- respuesta cruda -----"
printf '%s\n' "$R" | head -c 2000; echo
echo "---------------------------"

LARGO=$(printf '%s' "$R" | wc -c)
if [ "$LARGO" -gt 60 ] && ! printf '%s' "$R" | grep -q '"error"'; then
    echo "PRUEBA OK: Hermes contestó ($LARGO bytes)."
    terminar 0
fi
MOTIVO="Hermes no contestó: respuesta de $LARGO bytes"
terminar 1
