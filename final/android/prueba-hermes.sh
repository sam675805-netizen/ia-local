#!/bin/bash
# Prueba de punta a punta EN EL RUNNER: arranca el invitado con QEMU (TCG),
# configura Hermes contra un modelo nativo del runner y le pide una frase.
# Falla si no contesta. Uso: ./prueba-hermes.sh <carpeta-assets> <modelo-url>
set -e
ASSETS="${1:?carpeta con base.qcow2, vmlinuz-virt, initramfs-virt}"
MODELO_URL="${2:-http://10.0.2.2:8765/v1}"
TOKEN="prueba$(date +%s)"
CTRL=17080; AGENTE=18642
TRAB=$(mktemp -d); cd "$TRAB"
cp "$ASSETS/base.qcow2" .
qemu-img create -f qcow2 -b "$ASSETS/base.qcow2" -F qcow2 overlay.qcow2 2G >/dev/null
qemu-system-aarch64 -M virt -cpu max -m 1536 -smp 4 \
  -drive if=none,file=overlay.qcow2,id=base,format=qcow2 -device virtio-blk-device,drive=base \
  -netdev "user,id=net0,hostfwd=tcp:127.0.0.1:$CTRL-:7080,hostfwd=tcp:127.0.0.1:$AGENTE-:8642" \
  -device virtio-net-device,netdev=net0 \
  -kernel "$ASSETS/vmlinuz-virt" -initrd "$ASSETS/initramfs-virt" \
  -append "console=ttyAMA0 root=/dev/vda rootfstype=ext4 rootflags=rw modules=virtio_blk,ext4 api_token=$TOKEN quiet" \
  -nographic > qemu.log 2>&1 &
QPID=$!
trap 'kill $QPID 2>/dev/null || true' EXIT
echo "esperando la API de control…"
for i in $(seq 1 120); do
  if curl -sf "http://127.0.0.1:$CTRL/health" >/dev/null 2>&1; then echo "control arriba tras $((i*5))s"; break; fi
  sleep 5
done
curl -s "http://127.0.0.1:$CTRL/health" || { echo "el invitado no levantó"; tail -40 qemu.log; exit 1; }
echo
echo "configurando el proveedor en Hermes"
curl -s -X POST "http://127.0.0.1:$CTRL/agent/config" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d "{\"settings\":{\"model.provider\":\"custom\",\"model.base_url\":\"$MODELO_URL\",\"model.default\":\"local\",\"model.api_key\":\"local\",\"model.context_length\":\"8192\"}}" | head -c 400; echo
echo "arrancando el agente"
curl -s -X POST "http://127.0.0.1:$CTRL/agent/start" -H "Authorization: Bearer $TOKEN" -d '{}' | head -c 300; echo
echo "esperando el puerto del agente…"
for i in $(seq 1 180); do
  if curl -sf -H "Authorization: Bearer $TOKEN" "http://127.0.0.1:$AGENTE/v1/models" >/dev/null 2>&1; then echo "agente arriba tras $((i*5))s"; break; fi
  sleep 5
done
echo "----- respuesta de Hermes -----"
RESP=$(curl -s -m 900 -X POST "http://127.0.0.1:$AGENTE/v1/chat/completions" \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"model":"local","messages":[{"role":"user","content":"Di en una sola frase quien eres."}]}')
echo "$RESP" | head -c 1500; echo
echo "-------------------------------"
echo "$RESP" > "$ASSETS/../prueba-hermes.txt"
printf '%s' "$RESP" > "$ASSETS/../prueba-hermes-respuesta.txt"
LARGO=$(printf '%s' "$RESP" | wc -c)
if [ "$LARGO" -gt 60 ] && ! echo "$RESP" | grep -q '"error"'; then
  echo "PRUEBA OK: Hermes contestó ($LARGO bytes de respuesta)."
else
  echo "PRUEBA FALLÓ: Hermes no contestó ($LARGO bytes)."
  curl -s -H "Authorization: Bearer $TOKEN" "http://127.0.0.1:$CTRL/agent/log?lines=60" | head -c 3000; echo
  tail -30 qemu.log
  exit 1
fi
