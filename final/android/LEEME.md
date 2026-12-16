# Hermes Local

App Android que trae un Linux (QEMU) con **Hermes** ya instalado dentro, y una
pantalla de chat. Sin root, sin Termux, sin cuentas y sin descargar nada para
abrirla.

## Qué hace al abrirse
1. Copia a su carpeta privada el disco del invitado, el kernel y el initramfs.
2. Arranca QEMU (arm64 emulado en el propio teléfono).
3. Levanta la API de control del invitado con un token nuevo en cada arranque.
4. Arranca el agente de Hermes y conecta la pantalla de chat.

## El modelo
No viene dentro del APK. En la pantalla principal hay un botón **Descargar
modelo**:

- **Qwen3 0.6B** (396,7 MB) — el más liviano y el que arranca más rápido.
- **Qwen3 1.7B** (1,1 GB) — contesta mejor. Pide más memoria mientras está
  cargado, así que en un teléfono con poca RAM libre conviene el 0.6B.

La descarga se comprueba con sha256; si no coincide, el archivo se borra y no se
usa. Se puede cortar y reanudar.

## Números medidos
- APK: ver `SHA256.txt` del release.
- Disco del invitado: ~176 MB, crece con el uso (qcow2).
- Modelo 0.6B: 396.705.472 bytes. Modelo 1.7B: 1.107.409.472 bytes.
- Total instalado: ~840 MB con el 0.6B, ~1,5 GB con el 1.7B. Con 23 GB libres
  en el teléfono caben los dos.

## Ventana de contexto
Hermes pide que el modelo declare al menos 64.000 tokens. Los Qwen3 que se
ofrecen llegan de verdad a 40.960, así que la app le declara 65.536 a Hermes y
arranca el servidor del teléfono con la ventana más grande que quepa en la
memoria libre (32.768, 16.384 u 8.192), con el caché en q8_0 y corrimiento de
contexto: si la charla se hace muy larga, se van los turnos más viejos en vez de
dar error. La ventana elegida queda en el registro.

## Licencias
Botón **Licencias** dentro de la app, y el archivo `LICENSE` del repositorio.
Incluye piezas MIT de Hermes-Android-Linux (Copyright (c) 2026 AI2TH) y Hermes
Agent de Nous Research sin modificar. Los detalles de qué cambiamos están en
`ADAPTACIONES.md`.

## Si algo falla
La pantalla muestra el registro de arranque. Los errores típicos:
- "no hay memoria": cerrar otras apps antes de arrancar.
- "el invitado no levantó": el registro trae la salida del kernel.
