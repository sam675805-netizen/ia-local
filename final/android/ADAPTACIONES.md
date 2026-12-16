# Adaptaciones sobre la receta original

Origen: `romeomile/Hermes-Android-Linux` (MIT, Copyright (c) 2026 AI2TH),
https://github.com/romeomile/Hermes-Android-Linux

No copiamos su imagen publicada: corremos su propia receta
(`image/build_guest_image.sh`) en el runner de GitHub y el disco que sale de ahí
es el que va dentro del APK. Hermes Agent se instala desde su repositorio
(NousResearch/hermes-agent) sin modificar.

Cada cambio que hicimos, y por qué:

## 1. Ruta de los assets en el código Android
Su `MainActivity` abre `vm/vmlinuz-virt` y `vm/base.qcow2` como si estuvieran
dentro de una carpeta `vm/` de los assets. Con `aapt2` (y con Gradle sin
`sourceSets` especiales) los assets quedan en la raíz, así que la app fallaba al
arrancar con `FileNotFoundException: vm/vmlinuz-virt`. Nuestro código abre
`vmlinuz-virt`, `initramfs-virt` y `base.qcow2` desde la raíz de los assets.
(Este fue el error de la versión `entorno-1`.)

## 2. El disco va sin comprimir dentro del APK
`aapt2 link ... -0 qcow2`. Un qcow2 ya está comprimido por dentro; volver a
comprimirlo en el zip no ahorra casi nada y sí obliga a descomprimir 176 MB en
el teléfono al primer arranque. Se copia tal cual al almacenamiento interno.

## 3. Modelo fuera del APK
Su APK lleva el invitado ya armado; nosotros dejamos el modelo de lenguaje
fuera. La app baja `Qwen3-0.6B-Q4_K_M.gguf` (396.705.472 bytes) o
`Qwen3-1.7B-Q4_K_M.gguf` (1.107.409.472 bytes) a su carpeta privada, comprueba
el sha256 y solo entonces lo usa. Las dos opciones se ofrecen de igual a igual;
el 1.7B pide más memoria mientras está cargado.

## 4. El modelo lo sirve el teléfono, no el invitado
`llama-server` (llama.cpp) corre como proceso nativo en Android en
`127.0.0.1:8765`; el invitado lo ve como `10.0.2.2:8765` (red de usuario de
QEMU). Así el invitado no gasta RAM ni CPU emulada en inferencia.

## 5. Hermes apunta al modelo del teléfono
Su app espera que el usuario escriba la llave de un proveedor de pago. Nosotros
no usamos ninguno: antes de arrancar el agente, la app llama a `/agent/config`
del invitado con `settings` para `hermes config set`:
`model.provider=custom`, `model.base_url=http://10.0.2.2:8765/v1`,
`model.default=local`, `model.api_key=local`, `model.context_length=8192`.
Su endpoint escribe `.env` y `config.yaml`; el `settings` es el camino correcto
(el endpoint no acepta un campo `provider` suelto).

## 6. Token de la API de control
Su invitado espera un `api_token=` en la línea de comandos del kernel y exige
`Authorization: Bearer`. Generamos 24 bytes aleatorios en cada arranque; nada
queda fijo en la imagen ni en el APK.

## 7. Puertos reenviados
`hostfwd=tcp:127.0.0.1:17080-:7080` (API de control) y
`hostfwd=tcp:127.0.0.1:18642-:8642` (API del agente). Solo en loopback: nada
queda expuesto a la red local.

## 8. Arranque sin pantalla y sin teclado
`-nographic` con `console=ttyAMA0` y `quiet`. La app lee la salida del kernel
solo para el registro de diagnóstico.

## 9. Memoria y núcleos
`-m 1536 -smp 4`, por debajo de lo que pide el teléfono para no matar la app por
falta de memoria con el modelo cargado.

## 10. Prueba en el runner
Agregamos `prueba-hermes.sh`: arranca el invitado con QEMU (TCG, sin KVM),
configura el proveedor contra un `llama-server` nativo del runner, arranca el
agente y le pide una frase. Si no contesta, el workflow falla y no publica.
Esto es lo que pidió Sam: no se publica sin ver a Hermes contestando.

## 11. Sin su APK de ejemplo ni su imagen publicada
No se copia nada binario del proyecto original: ni el APK `HermesLinux-1.2.3`,
ni `base.qcow2` de su release. Solo su receta y sus scripts del invitado, que
son MIT.
