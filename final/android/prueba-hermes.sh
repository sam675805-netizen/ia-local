#!/bin/bash
# Prueba de punta a punta EN LA MÁQUINA QUE COMPILA: arranca el invitado con
# QEMU, apunta Hermes al modelo nativo y le pide una frase.
#
# Nada de este script puede quedarse esperando sin tope:
#   - hay un límite global de 1500 s (LIMITE) y un vigilante que manda TERM al
#     propio script si se pasa;
#   - cada espera tiene su presupuesto y todas las llamadas a curl llevan -m;
#   - se salga por donde se salga, escribe el diagnóstico en $SALIDA.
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
LIMITE=1500         # tope global del script, en segundos
INICIO=$SECONDS
QPID=""
TRAB=""
FASE="inicio"
MOTIVO=""
PREGUNTA="¿Cuanto es 2+2? Responde solo con el resultado, en letras, sin nada mas."
PALABRA="cuatro"        # la respuesta tiene que traerla; cualquier 200 no basta
INTENTO=0
APPEND=""           # se arma más abajo; el diagnóstico lo puede necesitar antes
ROOT_DEV=/dev/vda
ROOT_FSTYPE=ext4

mkdir -p "$SALIDA" 2>/dev/null || true
RESP="$SALIDA/prueba-hermes-respuesta.txt"
DIAG="$SALIDA/prueba-hermes.txt"
AGLOG="$SALIDA/prueba-hermes-agente.log"
CTRL_LOG="$SALIDA/prueba-hermes-control-api.log"
VER="$SALIDA/prueba-hermes-version.txt"
: > "$RESP"; : > "$AGLOG"; : > "$VER"

restante() { echo $(( LIMITE - (SECONDS - INICIO) )); }

# Autolímite: la primera vez que se ejecuta, se relanza bajo `timeout` para que
# exista un tope duro del sistema aunque alguien lo llame sin envolverlo. La
# variable PRUEBA_DENTRO evita el bucle. Nada queda como proceso suelto.
if [ -z "${PRUEBA_DENTRO:-}" ]; then
    export PRUEBA_DENTRO=1
    exec timeout -k 30 "$LIMITE" bash "$AQUI/prueba-hermes.sh" "$@"
fi

diagnostico() {
    local codigo="$1"
    {
        echo "# Prueba de Hermes"
        echo
        echo "fecha: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
        echo "resultado: $([ "$codigo" = 0 ] && echo "OK, Hermes contestó" || echo "FALLÓ (código $codigo)")"
        echo "fase donde quedó: $FASE"
        echo "motivo: ${MOTIVO:-(sin motivo registrado)}"
        echo "segundos que duró: $(( SECONDS - INICIO )) (tope del script: ${LIMITE}s)"
        echo
        echo "## Pregunta"
        echo "$PREGUNTA"
        echo "palabra esperada en la respuesta: $PALABRA (intentos usados: $INTENTO de 3)"
        echo
        echo "## Respuesta cruda"
        if [ -s "$RESP" ]; then cat "$RESP"; else echo "(vacía)"; fi
        echo
        echo "## Versión de Hermes y piso de contexto dentro del invitado"
        if [ -s "$VER" ]; then cat "$VER"; else echo "(no se pudo leer)"; fi
        echo
        echo "## Log del modelo en el host (/tmp/modelo.log)"
        if [ -s /tmp/modelo.log ]; then tail -40 /tmp/modelo.log; else echo "(no hay /tmp/modelo.log)"; fi
        echo
        echo "## Log de la API de control dentro del invitado (/var/log/control-api.log)"
        if [ -s "$CTRL_LOG" ]; then tail -40 "$CTRL_LOG"; else echo "(no se pudo leer)"; fi
        echo
        echo "## Últimas 40 líneas del log del agente"
        if [ -s "$AGLOG" ]; then tail -40 "$AGLOG"; else echo "(no se pudo leer)"; fi
        echo
        echo "## Últimas 40 líneas del arranque de QEMU"
        if [ -n "$TRAB" ] && [ -f "$TRAB/qemu.log" ]; then tail -40 "$TRAB/qemu.log"; else echo "(no hay log de QEMU)"; fi
        echo
        echo "## Eslabón 1: modelo en el host"
        head -40 "$SALIDA/prueba-hermes-modelo-host.txt" 2>/dev/null || echo "(no se llegó a probar)"
        echo
        echo "## Eslabón 2: el invitado alcanza el modelo"
        head -40 "$SALIDA/prueba-hermes-modelo-invitado.txt" 2>/dev/null || echo "(no se llegó a probar)"
        echo
        echo "## Línea de kernel usada"
        echo "${APPEND:-(no se llegó a armar)}"
        echo
        echo "## Información de las imágenes"
        echo "--- base.qcow2 ---"
        qemu-img info "$ASSETS/base.qcow2" 2>&1 | head -20
        if [ -n "$TRAB" ] && [ -f "$TRAB/disco.qcow2" ]; then
            echo "--- copia que se arrancó ---"
            qemu-img info "$TRAB/disco.qcow2" 2>&1 | head -12
        fi
        if [ -f "$AQUI/imagen-info.txt" ]; then
            echo "--- imagen-info.txt (tabla de particiones y sistema de archivos) ---"
            head -60 "$AQUI/imagen-info.txt"
        fi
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
    # El log de la API de control vive dentro del invitado: hay que leerlo
    # antes de apagar QEMU, o se pierde.
    if [ -n "${QPID:-}" ]; then
        curl -s -m 10 -X POST "http://127.0.0.1:$CTRL/vm/exec" -H "Authorization: Bearer $TOKEN" \
          -H 'Content-Type: application/json' \
          -d '{"cmd":"tail -60 /var/log/control-api.log 2>&1","timeout":10}' > "$CTRL_LOG" 2>/dev/null || true
    fi
    if [ -n "$QPID" ]; then
        kill "$QPID" 2>/dev/null
        sleep 1
        kill -9 "$QPID" 2>/dev/null
    fi
    diagnostico "$codigo"
    exit "$codigo"
}

trap 'MOTIVO="${MOTIVO:-tope de tiempo del script}"; FASE="${FASE} (timeout)"; terminar 124' TERM INT
trap 'MOTIVO="${MOTIVO:-fallo inesperado}"; terminar 1' ERR

# sonda rápida: nunca espera más de 6 s por respuesta
sonda() { curl -sf -m 6 --connect-timeout 3 "$@" >/dev/null 2>&1; }

# Saca el texto de choices[].message.content de una respuesta JSON.
contenido_de() {
    printf '%s' "$1" | sed -n 's/.*"content"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p'
}

# ---------------------------------------------------------------- comprobaciones
FASE="comprobaciones"
echo "== comprobaciones previas =="
echo "pwd: $(pwd)"
echo "script: $AQUI/prueba-hermes.sh ($(ls -l "$AQUI/prueba-hermes.sh" 2>/dev/null))"
echo "tope global: ${LIMITE}s"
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

# Cómo hay que arrancar el disco: lo decide traer-entorno.sh al construirlo.
if [ -f "$ASSETS/arranque.conf" ]; then
    ROOT_DEV=$(grep '^ROOT_DEV=' "$ASSETS/arranque.conf" | cut -d= -f2- || echo /dev/vda)
    ROOT_FSTYPE=$(grep '^ROOT_FSTYPE=' "$ASSETS/arranque.conf" | cut -d= -f2- || echo ext4)
fi
[ -n "$ROOT_DEV" ] || ROOT_DEV=/dev/vda
[ -n "$ROOT_FSTYPE" ] || ROOT_FSTYPE=ext4
APPEND="console=ttyAMA0 root=$ROOT_DEV rootfstype=$ROOT_FSTYPE rootflags=rw modules=virtio_blk,ext4 api_token=$TOKEN quiet"
echo "== cómo se va a arrancar =="
echo "ROOT_DEV=$ROOT_DEV ROOT_FSTYPE=$ROOT_FSTYPE"
echo "línea de kernel: $APPEND"
if [ -f "$ASSETS/arranque.conf" ]; then cat "$ASSETS/arranque.conf"; fi
echo "--- qemu-img info del disco ---"
qemu-img info "$ASSETS/base.qcow2" 2>&1 | head -20

TRAB=$(mktemp -d)
FASE="arranque"
echo "== arrancando el invitado =="
# Copia del disco, igual que hace su propia prueba: el invitado arranca sobre una
# copia exacta, con el mismo tamaño virtual y el mismo formato que usa la app.
# (Antes se creaba un overlay de 2G sobre un sistema de archivos de 6G: el
# invitado veía un disco más chico del que decía la cabecera ext4 y el montaje de
# la raíz fallaba con "Invalid argument".)
cp "$ASSETS/base.qcow2" "$TRAB/disco.qcow2" || { MOTIVO="no se pudo copiar el disco"; terminar 1; }
echo "--- copia del disco ---"
qemu-img info "$TRAB/disco.qcow2" 2>&1 | head -12

qemu-system-aarch64 -M virt -cpu max -m 1536 -smp 4 \
  -drive if=none,file="$TRAB/disco.qcow2",id=base,format=qcow2 -device virtio-blk-device,drive=base \
  -netdev "user,id=net0,hostfwd=tcp:127.0.0.1:$CTRL-:7080,hostfwd=tcp:127.0.0.1:$AGENTE-:8642" \
  -device virtio-net-device,netdev=net0 \
  -kernel "$ASSETS/vmlinuz-virt" -initrd "$ASSETS/initramfs-virt" \
  -append "$APPEND" \
  -nographic > "$TRAB/qemu.log" 2>&1 &
QPID=$!

echo "esperando la API de control en 127.0.0.1:$CTRL (presupuesto 300s)"
arriba=0
while [ $((SECONDS - INICIO)) -lt 300 ]; do
    if sonda "http://127.0.0.1:$CTRL/health"; then arriba=1; echo "control arriba a los $((SECONDS - INICIO))s"; break; fi
    sleep 5
done
[ "$arriba" = 1 ] || { MOTIVO="el invitado no abrió la API de control (7080) en 300s"; terminar 1; }
curl -s -m 15 "http://127.0.0.1:$CTRL/health"; echo

FASE="version"
curl -s -m 150 -X POST "http://127.0.0.1:$CTRL/vm/exec" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"cmd":"hermes --version 2>&1 | head -1; python3 -V 2>&1","timeout":120}' > "$VER" 2>&1 || true
echo "versión: $(head -c 200 "$VER")"

# --- diagnóstico: cuántos tokens se lleva el prompt de sistema y las herramientas ---
# `hermes prompt-size` lo calcula dentro del invitado y sin red. No decide nada:
# solo deja el número en el diagnóstico.
FASE="tamano-del-prompt"
PS_JSON=$(curl -s -m 200 -X POST "http://127.0.0.1:$CTRL/vm/exec" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"cmd":"hermes prompt-size 2>&1 | head -40","timeout":180}' 2>&1 || true)
echo "tamano del prompt (hermes prompt-size): $PS_JSON" >> "$VER"
echo "tamano del prompt: $(printf '%s' "$PS_JSON" | head -c 1500)"

# --- eslabón 1: el servidor del modelo en el host ---
FASE="modelo-host"
HOST_MODELO="${MODELO_URL/10.0.2.2/127.0.0.1}"
echo "== eslabón 1: el modelo del host en $HOST_MODELO =="
if ! curl -sf -m 15 "$HOST_MODELO/models" > "$SALIDA/prueba-hermes-modelo-host.txt" 2>&1; then
    MOTIVO="el servidor del modelo en el host no responde en $HOST_MODELO/models"
    terminar 1
fi
head -c 300 "$SALIDA/prueba-hermes-modelo-host.txt"; echo
if [ -f /tmp/modelo.log ]; then tail -20 /tmp/modelo.log > "$SALIDA/prueba-hermes-modelo-host.log" 2>&1 || true; fi

# --- eslabón 2: el invitado alcanza ese modelo ---
FASE="modelo-desde-el-invitado"
echo "== eslabón 2: el invitado llega a $MODELO_URL =="
PRUEBA_INV="curl -s -m 120 -X POST $MODELO_URL/chat/completions -H 'Content-Type: application/json' -d '{\"model\":\"local\",\"messages\":[{\"role\":\"user\",\"content\":\"Di hola\"}],\"max_tokens\":16}'"
PAYLOAD=$(python3 -c 'import json,sys; print(json.dumps({"cmd": sys.argv[1], "timeout": 150}))' "$PRUEBA_INV")
curl -s -m 180 -X POST "http://127.0.0.1:$CTRL/vm/exec" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d "$PAYLOAD" \
  > "$SALIDA/prueba-hermes-modelo-invitado.txt" 2>&1 || true
head -c 900 "$SALIDA/prueba-hermes-modelo-invitado.txt"; echo
# OJO: la salida del invitado viene envuelta en el JSON de /vm/exec, así que las
# comillas de dentro van escapadas (\"choices\"). Buscar '"choices"' con comillas
# nunca coincide y daba un falso negativo: la corrida 11 murió aquí con el modelo
# contestando bien. Se busca la palabra sola y que el comando haya salido con 0.
if grep -q 'choices' "$SALIDA/prueba-hermes-modelo-invitado.txt" \
   && grep -q '"exitCode":0' "$SALIDA/prueba-hermes-modelo-invitado.txt"; then
    echo "eslabón 2 OK: el invitado recibió una respuesta del modelo"
else
    MOTIVO="el invitado no alcanza el modelo del host en $MODELO_URL (ver eslabón 2)"
    terminar 1
fi

FASE="configuracion"
# Baja el piso de contexto de Hermes dentro del invitado: es política de Hermes
# (agent/model_metadata.py), no requisito del modelo, y se baja a propósito para
# que un teléfono con poca memoria pueda arrancar.
PISO_CMD="f=\$(python3 -c 'import agent.model_metadata as m; print(m.__file__)'); sed -i 's/MINIMUM_CONTEXT_LENGTH = 64_000/MINIMUM_CONTEXT_LENGTH = 8_192/' \"\$f\"; grep -m1 'MINIMUM_CONTEXT_LENGTH = ' \"\$f\""
PAYLOAD_PISO=$(python3 -c 'import json,sys; print(json.dumps({"cmd": sys.argv[1], "timeout": 60}))' "$PISO_CMD")
curl -s -m 90 -X POST "http://127.0.0.1:$CTRL/vm/exec" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d "$PAYLOAD_PISO" > "$SALIDA/prueba-hermes-piso.txt" 2>&1 || true
echo "piso de contexto dentro del invitado: $(head -c 400 "$SALIDA/prueba-hermes-piso.txt")"
echo "== apuntando Hermes al modelo del teléfono =="
curl -s -m 200 -X POST "http://127.0.0.1:$CTRL/agent/config" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d "{\"settings\":{\"model.provider\":\"custom\",\"model.base_url\":\"$MODELO_URL\",\"model.default\":\"local\",\"model.api_key\":\"local\",\"model.context_length\":\"16384\"}}" | head -c 400; echo
# La ventana que se le declara al agente tiene que ser EXACTAMENTE la que abrió el
# servidor. Antes decía 65536 y el servidor tenía 8192: Hermes contestaba
# "Context length exceeded (36 tokens)" con un prompt de 20 tokens (corrida 14).
# Aquí el servidor de prueba se arranca con --ctx-size 16384, así que se declara 16384.
# 16.384 y no 32.768 a propósito: la prueba tiene que probar el caso apretado. Hermes
# manda ~9.900 tokens por petición (casi todo su prompt y sus herramientas), así que
# 8.192 no alcanza nunca y 16.384 deja margen sin volverse holgado.

FASE="agente"
echo "== arrancando el agente =="
curl -s -m 120 -X POST "http://127.0.0.1:$CTRL/agent/start" -H "Authorization: Bearer $TOKEN" -d '{}' | head -c 300; echo
echo "esperando el puerto del agente en 127.0.0.1:$AGENTE (presupuesto 300s)"
arriba=0
TOPE_AGENTE=$(( SECONDS - INICIO + 300 ))
while [ $((SECONDS - INICIO)) -lt "$TOPE_AGENTE" ] && [ "$(restante)" -gt 60 ]; do
    if sonda -H "Authorization: Bearer $TOKEN" "http://127.0.0.1:$AGENTE/v1/models"; then
        arriba=1; echo "agente arriba a los $((SECONDS - INICIO))s"; break
    fi
    sleep 5
done
curl -s -m 30 -H "Authorization: Bearer $TOKEN" "http://127.0.0.1:$CTRL/agent/log?lines=60" > "$AGLOG" 2>&1 || true
[ "$arriba" = 1 ] || { MOTIVO="el agente de Hermes no abrió el puerto 8642 (presupuesto 300s)"; terminar 1; }

FASE="pregunta"
# El portero viejo daba por buena cualquier respuesta de más de 60 bytes: en la
# corrida 9 Hermes devolvió "Di quien soy" (un eco) y pasó. Ahora se exige la
# palabra esperada y se reintenta hasta 3 veces.
respuesta_ok() {
    local r="$1" texto=""
    printf '%s' "$r" | grep -q '"error"' && return 1
    texto=$(contenido_de "$r" | tr 'A-Z' 'a-z')
    [ -n "$texto" ] || return 1
    printf '%s' "$texto" | grep -q '2+2' && return 1
    printf '%s' "$texto" | grep -q "$PALABRA" && return 0
    printf '%s' "$texto" | grep -qE '(^|[^0-9])4([^0-9]|$)' && return 0
    return 1
}
CONTESTADO=0
while [ "$INTENTO" -lt 3 ]; do
    INTENTO=$((INTENTO + 1))
    ESPERA=$(restante)
    [ "$ESPERA" -gt 60 ] || ESPERA=60
    # 600 y no 240: en el runner el modelo lee ~50 tokens/s y el prompt de Hermes
    # pesa ~9.900, o sea ~3 min solo en leerlo (corrida 18).
    [ "$ESPERA" -gt 600 ] && ESPERA=600
    echo "== intento $INTENTO de 3: preguntándole a Hermes (hasta ${ESPERA}s) =="
    R=$(curl -s -m "$ESPERA" -X POST "http://127.0.0.1:$AGENTE/v1/chat/completions" \
      -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
      -d "{\"model\":\"local\",\"messages\":[{\"role\":\"user\",\"content\":\"$PREGUNTA\"}]}" || true)
    printf '%s' "$R" > "$RESP"
    echo "----- respuesta cruda (intento $INTENTO) -----"
    printf '%s\n' "$R" | head -c 2000; echo
    echo "---------------------------------------------"
    if respuesta_ok "$R"; then CONTESTADO=1; break; fi
    echo "intento $INTENTO: la respuesta no trae la palabra esperada ($PALABRA)"
    [ "$INTENTO" -lt 3 ] && sleep 5
done
curl -s -m 30 -H "Authorization: Bearer $TOKEN" "http://127.0.0.1:$CTRL/agent/log?lines=60" > "$AGLOG" 2>&1 || true
LARGO=$(printf '%s' "$R" | wc -c)
if [ "$CONTESTADO" = 1 ]; then
    echo "PRUEBA OK: Hermes contestó la palabra esperada en el intento $INTENTO, a los $((SECONDS - INICIO))s."
    terminar 0
fi
MOTIVO="Hermes no contestó lo esperado en 3 intentos: la última respuesta (de $LARGO bytes) no trae '$PALABRA'"
terminar 1


