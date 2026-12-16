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

## La nube con tu propia clave

Además del Qwen que va dentro, la app puede contestar con un proveedor en la
nube usando la clave del dueño del teléfono. Botón **Nube: clave y proveedor**:

- **Proveedor**: OpenRouter, Groq, u otro compatible con OpenAI (se escribe su
  dirección). La dirección y el modelo de cada uno se pueden cambiar.
- **Clave**: se pega una vez. Se guarda **cifrada** en el teléfono con una llave
  AES-256 que vive en el almacén de llaves de Android y que no se puede sacar de
  ahí; lo que queda escrito es solo el texto cifrado. Después de guardada no se
  puede ver: solo aparece **Cambiar clave** (y **Borrar clave**).
- **Con qué contesta**: se elige entre el Qwen de dentro del teléfono y la nube.
  Se cambia cuando se quiera, sin reinstalar y sin reiniciar la app.

**Cómo está armado.** El invitado no habla con el modelo: habla con un puente
que corre en la app, en `127.0.0.1:8766` (el invitado lo ve en `10.0.2.2:8766`).
El puente mira el ajuste y reenvía la petición al servidor del modelo local o al
proveedor elegido. Por eso cambiar de uno a otro es instantáneo y no hay que
reconfigurar nada dentro del Linux.

**Si la nube falla, contesta el modelo local.** Clave que el proveedor rechaza,
sin internet, HTTP 400 o más, o el proveedor no contesta: el puente lo dice en
el chat ("la nube no aceptó la petición (HTTP 401: Invalid API Key): contesta el
modelo local") y esa misma pregunta la contesta el Qwen de dentro. La app nunca
se queda muda.

**La clave no sale de ahí.** El invitado sigue mandando `api_key=local`; el
puente la cambia por la del proveedor solo en la llamada a ese proveedor. La
clave no se escribe en el registro, no va al invitado y no sale en el informe de
diagnóstico (se tacha si apareciera).

**Probar** hace una llamada de verdad: primero a la lista de modelos del
proveedor (prueba dirección y clave) y después una petición mínima de chat con
el modelo elegido. La respuesta se enseña tal cual; si la clave no sirve, se ve
el mensaje del proveedor. Si el proveedor devuelve su lista de modelos y todavía
no hay modelo elegido, se elige de esa lista (así no hay que adivinar nombres).

Límites que conviene saber:
- Con la nube, la conversación sale del teléfono: la atiende el proveedor que se
  elija, con las condiciones y el costo de ese proveedor.
- La ventana de contexto que se le declara a Hermes sigue siendo la que cabe en
  el teléfono; para conversaciones muy largas no se le pide al proveedor todo lo
  que podría dar.
- Si el teléfono no tiene memoria para el modelo local pero sí para el Linux, la
  app arranca igual en modo nube; si además la nube falla, avisa de que no hay
  modelo local con el que seguir.

## Actualizaciones desde la app

La app revisa sola si hay versión nueva y la instala sin salir de ella: nada de
abrir el navegador ni buscar el enlace. Es la misma pieza que ya usa CENESPHE
(`Actualizador.java`), puesta aquí sin cambiarla de fondo.

- Al abrir, y cada vez que la app vuelve a primer plano, baja
  `manifiesto-hermes.json` de la página publicada (un archivo de menos de un
  kilobyte) y compara la versión de ahí con la que trae el APK instalado.
- Si hay una más nueva, sale una franja arriba: "Hay una versión nueva de
  Hermes (hermes-13)". Al tocarla, la baja con la barra de progreso y abre el
  instalador de Android.
- Si Android todavía no le ha dado permiso a la app para instalar apps
  desconocidas, la app lleva a esa pantalla y al volver sigue con la
  instalación. Sin ese permiso Android no deja instalar, y se dice tal cual.
- Antes de instalar comprueba que el archivo que bajó tenga un `versionCode`
  mayor que el instalado: si no, lo borra y avisa en vez de instalar algo igual
  o más viejo.
- Si no hay red, o la página no dice qué versión hay, se dice y la app sigue
  funcionando igual. Nunca se queda esperando.
- Un APK de estos pesa más de un giga: si no hay espacio, se avisa antes de
  empezar (cuánto hace falta y cuánto hay) en vez de llenar el teléfono.

La versión de este APK se lee del propio paquete (no está escrita a mano): el
`versionCode` y el nombre del release, el mayor de los dos. El `versionCode` lo
pone el workflow con el número del release (`hermes-13` → 13), que es lo que
Android exige para instalar encima y lo que la app compara.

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

## Si algo no arranca
La pantalla dice en una frase qué está pasando ("copiando el sistema", "arrancando
Linux", "listo") y, si falla, qué falló. Abajo hay un botón **Compartir informe**:
arma un archivo de texto con lo técnico del arranque (versión, memoria libre,
librerías presentes y cuáles faltan, línea de arranque, código de salida de QEMU y
las últimas 40 líneas del registro) y lo manda por donde elijas. No lleva datos
personales ni el token del invitado. Funciona también cuando la app falló.

## Licencias
Botón **Licencias** dentro de la app, y el archivo `LICENSE` del repositorio.
Incluye piezas MIT de Hermes-Android-Linux (Copyright (c) 2026 AI2TH) y Hermes
Agent de Nous Research sin modificar. Los detalles de qué cambiamos están en
`ADAPTACIONES.md`.

## Si algo falla
La pantalla muestra el registro de arranque. Los errores típicos:
- "no hay memoria": cerrar otras apps antes de arrancar.
- "el invitado no levantó": el registro trae la salida del kernel.
