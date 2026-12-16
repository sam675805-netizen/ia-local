# Mundo Cubos Hermes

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

- **Qwen3 0.6B** (396,7 MB) — el recomendado. Es el que deja aire en el teléfono.
- **Qwen3 1.7B** (1,1 GB) — contesta mejor, pero con ~2 GB libres en el teléfono
  queda al límite. Si lo eliges, la app avisa antes de bajarlo.

La descarga se comprueba con sha256; si no coincide, el archivo se borra y no se
usa. Se puede cortar y reanudar.

## Números medidos
- APK: ver `SHA256.txt` del release.
- Disco del invitado: 176 MB comprimido, crece con el uso (qcow2).
- Modelo 0.6B: 396.705.472 bytes.
- Total en el teléfono con el 0.6B: ~830 MB. Con el 1.7B pasa de 1,5 GB, así que
  en el teléfono de Sam (1,96 GB libres) usa el 0.6B.

## Licencias
Botón **Licencias** dentro de la app, y el archivo `LICENSE` del repositorio.
Incluye piezas MIT de Hermes-Android-Linux (Copyright (c) 2026 AI2TH) y Hermes
Agent de Nous Research sin modificar. Los detalles de qué cambiamos están en
`ADAPTACIONES.md`.

## Si algo falla
La pantalla muestra el registro de arranque. Los errores típicos:
- "no hay memoria": cerrar otras apps antes de arrancar.
- "el invitado no levantó": el registro trae la salida del kernel.
