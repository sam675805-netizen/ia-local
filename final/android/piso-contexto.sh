# --- PISO_CONTEXTO_IA_LOCAL: ajuste de ia-local, no de la receta ---
# Se escribe en la imagen recien instalada, antes de empaquetar y antes de que
# nada arranque: el gateway importa este modulo al arrancar, y despues ya no hay
# forma de cambiarlo en el proceso vivo.
guest_run /bin/sh -c 'set -e
  F=$(python3 -c "import agent.model_metadata as m; print(m.__file__)")
  echo "piso de contexto: $F"
  grep -n "MINIMUM_CONTEXT_LENGTH = 64_000" "$F"
  sed -i "s/MINIMUM_CONTEXT_LENGTH = 64_000/MINIMUM_CONTEXT_LENGTH = 8_192/" "$F"
  grep -n "MINIMUM_CONTEXT_LENGTH = " "$F"
  python3 -c "import agent.model_metadata as m; v = m.MINIMUM_CONTEXT_LENGTH; print(v); assert v == 8192, v"
'
# --- fin PISO_CONTEXTO_IA_LOCAL ---
