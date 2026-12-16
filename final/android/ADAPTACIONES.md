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

## 8 bis. Puente para la nube (clave del proveedor)

La receta original espera que el usuario escriba la llave de un proveedor de
pago dentro del invitado. Nosotros dejamos el modelo local como camino normal y
añadimos, opcional, un proveedor en la nube con la clave del dueño del teléfono:

- El invitado no habla con el modelo sino con un **puente** en la app
  (`127.0.0.1:8766`, que el invitado ve como `10.0.2.2:8766`). El puente reenvía
  al servidor del modelo local (`127.0.0.1:8765`) o al proveedor elegido, según
  el ajuste. Así cambiar de uno a otro es instantáneo y no hay que tocar el
  `config.yaml` del invitado ni reiniciar el agente.
- La clave **no entra en el invitado**: el invitado sigue con `api_key=local` y
  el puente pone la del proveedor solo en la llamada a ese proveedor. En el
  teléfono queda cifrada (AES-256/GCM con llave del AndroidKeyStore).
- Si el proveedor falla, esa misma petición se contesta con el modelo local y se
  avisa en el chat. Nunca se deja al agente sin respuesta.

Nada de esto modifica Hermes ni su imagen: es código nuestro alrededor.

## 8. Arranque sin pantalla y sin teclado
`-nographic` con `console=ttyAMA0` y `quiet`. La app lee la salida del kernel
solo para el registro de diagnóstico.

## 9. Memoria y núcleos
`-m 1024 -smp 4`. El invitado va con 1 GB porque el modelo de 1,7B vive fuera de
el, en el proceso de la app, y con 1,5 GB el conjunto no cabia en un telefono de
8 GB. La prueba del runner usa el mismo valor, asi que lo que se prueba es lo
que se publica.

## 10. Prueba en el runner
Agregamos `prueba-hermes.sh`: arranca el invitado con QEMU (TCG, sin KVM),
configura el proveedor contra un `llama-server` nativo del runner, arranca el
agente y le pide una frase. Si no contesta, el workflow falla y no publica.
Esto es lo que pidió Sam: no se publica sin ver a Hermes contestando.

## 11. Cómo se monta la raíz (y por qué falló el primer intento)
Su receta crea el sistema de archivos directamente sobre el archivo
(`mke2fs -t ext4` sobre `base.raw`, sin tabla de particiones) y lo convierte a
qcow2 comprimido. Con eso, la raíz es el disco entero: `root=/dev/vda`. Nuestra
primera prueba arrancaba sobre un overlay de 2G encima de un sistema de archivos
de 6G, así que el invitado veía un disco más chico del que decía la cabecera
ext4 y el montaje fallaba con `Invalid argument`, cayendo a la shell de
emergencia del initramfs. Ahora la prueba copia el disco tal cual, como hace su
propia prueba, y `traer-entorno.sh` decide la línea de arranque mirando la imagen
(`assets/arranque.conf`: `ROOT_DEV`, `ROOT_FSTYPE`) y la deja también para la app.

## 12. Diagnóstico de la imagen en el repo
`traer-entorno.sh` deja `imagen-info.txt` con `qemu-img info`, `sfdisk -d`,
`fdisk -l`, `blkid -p` y `dumpe2fs -h` del disco recién construido. La prueba
copia eso, la línea de kernel completa y los resultados en `prueba-hermes.txt`,
que se sube al repo.

## 13. Piso de ventana de contexto de Hermes: bajado a 8.192
Hermes rechaza el modelo si la ventana declarada es menor que 64.000 tokens:
`agent/model_metadata.py:318` (`MINIMUM_CONTEXT_LENGTH = 64_000`), aplicado en
`agent/agent_init.py:1886` (`_enforce_minimum_context`, error en `:1899`, llamada
en `:2301`), en el tag `v2026.9.14`, que es el que instala la receta.

**Es una politica de Hermes, no un requisito del modelo**: el comentario del
propio codigo dice que el piso existe "for reliable tool-calling". Los Qwen3 que
usamos llegan de verdad a 40.960 tokens, asi que ningun telefono podia cumplir
las dos cosas.

Por eso la app, dentro del invitado y antes de arrancar el agente, cambia esa
constante a **8.192**. La app sigue eligiendo la ventana mas alta que quepa
(escalera 65.536 a 4.096), asi que un telefono holgado no pierde nada: el piso
solo decide cuando un telefono apretado puede arrancar en vez de negarse.
Los otros usos de la constante son umbrales derivados de ella (compresion,
cache de sondas locales, guardia de cambio de contexto), asi que bajan juntos.

## 14. Librerías con nombre versionado (el fallo de hermes-7 en el teléfono)
En el teléfono, QEMU moría con
`CANNOT LINK EXECUTABLE libqemu.so: library "libz.so.1" not found`.
No era una librería ausente: era el empaquetado. Android solo extrae a
`nativeLibraryDir` los archivos de `lib/<abi>/` que terminan en `.so`, y
`libqemu.so` pide 13 librerías que no terminan así (`libz.so.1`,
`libglib-2.0.so.0`, `libzstd.so.1`, `libnettle.so.8`, `libjpeg.so.8`, ...). Esas
quedaban dentro del APK y nunca eran un archivo real.

Ahora: los dos ejecutables (`libqemu.so`, `libllama-server.so`) van en
`lib/arm64-v8a/`; todo lo demás va en `assets/libs/` **con su SONAME exacto**, y
la app las copia a `files/libs/` al arrancar y arranca QEMU con
`LD_LIBRARY_PATH` apuntando ahí. Además `verificar-apk.sh` revisa el APK ya
construido y falla si alguna librería que piden los ejecutables no está como
archivo con el nombre exacto. Esa comprobación va en el workflow antes de
publicar.

## 15. Ventana de contexto: lo que Hermes pide y lo que el teléfono puede
Hermes exige que el modelo declare al menos 64.000 tokens de ventana y rechaza
el modelo si declara menos. Los Qwen3 que ofrecemos declaran
`max_position_embeddings = 40960`, o sea que su techo real es 40.960 tokens,
por debajo del mínimo de Hermes. No hay forma honesta de cumplir las dos cosas.

Qué hacemos: a Hermes se le declara `model.context_length = 65536` (su mínimo) y
el servidor del teléfono arranca con la ventana real más grande que quepa en la
memoria libre, con el KV cache en q8_0 y `--context-shift`, así que cuando la
conversación pasa de la ventana real se pierden los turnos más viejos en vez de
dar error.

La cuenta del KV cache (28 capas, 8 cabezas KV, 128 de dimensión: 112 KiB por
token en f16, ~60 KiB en q8_0), igual para el 0.6B y el 1.7B:

| ventana | KV f16 | KV q8_0 |
|---------|--------|---------|
| 8.192   | 896 MB | ~480 MB |
| 16.384  | 1,75 GB | ~0,9 GB |
| 32.768  | 3,5 GB | ~1,8 GB |
| 65.536  | 7,0 GB | ~3,6 GB |

En el teléfono la app elige 32.768 / 16.384 / 8.192 según la RAM libre que ve
(>4,5 GB, >2,6 GB, menos) y lo apunta en el registro. En el runner de la prueba
sí se usa 65.536 de verdad.

## 16. Informe compartible desde la app
Un proveedor propio (`InformeProvider`, sin dependencias externas) deja compartir
un solo archivo, `informe.txt`, con lo técnico del arranque. Se puede usar aunque
la app haya fallado, que es cuando hace falta. El token del invitado se tacha y
la ruta de datos de la app se sustituye por `<datos-de-la-app>`.

## 17. Sin su APK de ejemplo ni su imagen publicada
No se copia nada binario del proyecto original: ni el APK `HermesLinux-1.2.3`,
ni `base.qcow2` de su release. Solo su receta y sus scripts del invitado, que
son MIT.

## 18. Piso de contexto: se baja en la imagen, no al vuelo
En la corrida 16 el script imprimio que habia dejado
`MINIMUM_CONTEXT_LENGTH = 8_192` dentro del invitado y Hermes igual exigio 64.000:

    Model local has a context window of 8,192 tokens, which is below the minimum 64,000 required
    File ".../agent/agent_init.py", line 1897, in _enforce_minimum_context

La causa no era el `sed`: el gateway de Hermes arranca solo al encender el invitado
(servicio `hermes-bootstrap` -> `init_bootstrap.sh` -> `start_agent.sh` ->
`hermes gateway run`) e importa `agent.model_metadata` en ese momento. Un modulo ya
cargado no cambia porque se edite el archivo: el proceso vivo seguia con 64.000.

Donde se aplica ahora:

- `traer-entorno.sh`, paso 2a: inserta `piso-contexto.sh` en la receta justo despues
  de instalar Hermes y antes de `compileall` y del empaquetado. El `sed` corre dentro
  del chroot, sobre la imagen recien instalada, y a continuacion se comprueba
  importando el modulo en el invitado (`assert v == 8192`). Si la receta cambia y ya
  no aparece el punto de insercion, la construccion se detiene con un mensaje claro:
  nunca se salta el ajuste en silencio.
- `traer-entorno.sh`, paso 2c: lee el archivo del disco **ya empaquetado**
  (`debugfs` sobre `base.raw`, el mismo que va en el APK) y se detiene si el valor no
  es 8_192. No basta con que el parche se haya ejecutado: se comprueba en el disco.
- La receta queda fijada a un commit (`b1bcdc9e...`) para que el punto de insercion no
  cambie por sorpresa.
- `prueba-hermes.sh`: antes de arrancar el agente lee el valor dentro del invitado y
  se detiene si no es 8192, en vez de repetir el mismo error.
- La app ya no escribe nada: `leerPisoContexto()` solo lee el valor y lo pone en el
  informe ("piso de contexto en el invitado: N (esperado 8192)").

Lo demas que se aplica en caliente, revisado:

- Los ajustes de `config.yaml` (modelo, url, ventana) si toman efecto despues del
  arranque, porque se leen al abrir cada sesion del agente y no al importar el modulo.
  Prueba: en la corrida 16 el propio error hablaba del modelo `local` con ventana
  8.192, o sea que la config si habia llegado.
- `/agent/config` responde `restartRequired: true`, y `/agent/start` **no** reinicia un
  gateway que ya esta arriba (`start_agent.sh` sale si el pid vive). Por eso no se
  depende de un reinicio: se escribe la config y se pregunta; si algun dia un ajuste
  necesitara reinicio, la prueba lo mostraria en el estado del agente, que ahora queda
  guardado en el diagnostico.

Coste en la compilacion: dos importaciones de Python dentro del chroot (una para
resolver la ruta del modulo y otra para comprobar el valor) y una lectura del disco.
No se baja nada mas ni cambia el tamano de la imagen.

## 19. La escalera de ventanas empieza en 16.384 (medido, no supuesto)
La corrida 17 midio lo que Hermes manda en CADA peticion: casi 9.902 tokens, incluso
para "cuanto es 2+2". Unos 3.261 son la conversacion y unos 6.600 el prompt de sistema
mas las definiciones de sus herramientas. Con una ventana de 8.192 no cabe nada: el
servidor del modelo contesta "request exceeds the available context size" y el usuario
ve un error que no explica nada.

Por eso:

- La escalera queda en {65.536, 32.768, 16.384} y el peldaño minimo es 16.384
  (`CTX_MINIMO`). Se quitaron 8.192 y 4.096: un telefono que solo llegue ahi no puede
  correr Hermes, y es mejor decirlo que dejarlo esperando un error raro.
- Si no cabe el peldaño minimo, la app NO arranca el agente a medias: para y dice
  "Este teléfono no tiene memoria suficiente para el asistente. Cierra otras
  aplicaciones y vuelve a abrir." `ventanaSegunRam()` devuelve 0 en ese caso y el
  arranque se detiene justo despues de leer el piso de contexto.
- `NECESARIO_MB` se recalculo con el peldaño nuevo: 1.536 (Linux) + 1.056 (modelo
  1,7B) + 960 (cache de 16.384 en q8_0) + 240 + 300 + 200 = 4.292 MB.
- El informe lleva la memoria libre y total, el minimo necesario y el peldaño elegido
  ("ventana de contexto elegida: 16384 tokens (cache q8_0; minimo util 16384)"), para
  que la primera prueba en el telefono de Sam diga si llega.
- En la prueba del runner, el servidor del modelo y lo que se le declara al agente
  suben al mismo numero: 16.384 en los dos lados.

Sobre recortar las herramientas (los ~6.600 tokens): se puede, y sin tocar el telefono
del usuario. Hermes guarda las herramientas por plataforma en `platform_toolsets` del
`config.yaml`, y su lista por defecto para `api_server` es casi todo
(`toolsets.py`: `_HERMES_CORE_TOOLS`, con browser_*, kanban_*, homeassistant,
computer_use, image_generate, tts, delegation, cronjob...). Escribiendo una lista corta
para `api_server` se dejan de enviar esos esquemas en cada peticion. Para medirlo hay
un comando propio de Hermes, `hermes prompt-size`, que calcula el tamano sin red; la
prueba ahora lo ejecuta dentro del invitado y guarda el numero en el diagnostico.
