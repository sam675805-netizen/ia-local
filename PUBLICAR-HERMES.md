# Publicar la app de Hermes

Quinto entregable, independiente de los otros cuatro (`apk.yml`,
`picoclaw.yml`, `entorno.yml`, `entorno-completo.yml`). No toca ningún workflow
existente y usa su propio tag y su propio asset.

## Archivos
Todo esto va al repo privado `ia-local`, respetando rutas:

```
.github/workflows/hermes.yml            <- workflow nuevo
final/android/MainActivity.java
final/android/Nube.java
final/android/PuenteNube.java
final/android/AndroidManifest.xml
final/android/strings.xml
final/android/icono/ic_launcher.png
final/android/build.sh
final/android/traer-entorno.sh
final/android/traer-modelo.sh
final/android/prueba-hermes.sh
final/android/ADAPTACIONES.md
final/android/LEEME.md
final/android/LICENSE
```

No subir `libs/` ni `assets/`: el workflow los construye. No subir ningún
`.so`, ningún `.qcow2` ni ningún modelo.

## Secretos (ya están puestos)
- `KEYSTORE_B64` — la llave de firma en base64.
- `KEYSTORE_PASS`, `KEYSTORE_ALIAS`.

## Cómo se dispara
Desde Actions, `APK Hermes` → Run workflow, con el nombre del release (por
ejemplo `hermes-1`). O empujando un tag que empiece con `hermes-`.

## Qué hace el workflow, en orden
1. Instala QEMU de usuario y de sistema, binfmt de aarch64, `qemu-img`, `mke2fs`.
2. Compila `llama-server` nativo y baja Qwen3 0.6B para la prueba.
3. `traer-entorno.sh`: clona la receta MIT y **construye el disco con Hermes
   dentro**; baja QEMU arm64 de Termux y solo las librerías que usa.
4. `traer-modelo.sh`: librerías de llama.cpp.
5. `prueba-hermes.sh`: arranca el invitado, configura el proveedor, arranca el
   agente y le pide una frase. Va dentro de `timeout -k 30 900`, el paso tiene
   tope de 20 minutos y el script tiene su propio limite de 840 s con vigilante:
   no puede quedarse esperando. Cada espera tiene presupuesto (300 s para la API
   de control, 300 s para el agente, el resto para la pregunta) y cada llamada a
   `curl` lleva `-m`.
6. **Verifica el APK** (`verificar-apk.sh`): que los ejecutables estén en
   `lib/arm64-v8a/` y que cada librería que piden exista en `assets/libs/` con su
   nombre exacto. Si falta una, no se publica (así se escapó el `libz.so.1`).
7. **Escribe el diagnóstico en el repo** y lo sube (ver abajo).
8. Si la prueba y la verificación pasaron: compila, firma y publica. Si no: corta
   sin publicar.

## Dónde queda el diagnóstico
Quien publica no puede leer los logs de los pasos ni los artifacts, así que el
workflow deja archivos de texto en la raíz del repo y los sube en la misma
corrida:

- `prueba-hermes.txt` — el principal: pregunta, respuesta cruda, versión de
  Hermes, últimas 40 líneas del log del agente, últimas 40 del arranque de QEMU,
  el entorno donde corrió (rutas, permisos, si están qemu/curl), la fase donde
  quedó y el motivo.
- `prueba-hermes-respuesta.txt` — la respuesta tal cual, sin nada más.
- `prueba-hermes-agente.log`, `prueba-hermes-version.txt` — log del agente y
  versión.
- `prueba-salida.txt`, `construccion.txt` — salida completa de la prueba y de la
  construcción del disco.
- `final/android/imagen-info.txt` — `qemu-img info`, tabla de particiones
  (`sfdisk -d`, `fdisk -l`), tipo de sistema de archivos (`blkid -p`) y cabecera
  ext4 (`dumpe2fs -h`) del disco construido, más `arranque.conf` con la línea de
  arranque que se decidió.

Se sube a `main`; si la corrida viene de un tag y no entra, queda en la rama
`diagnostico-hermes`.

## Si algo falla
Leer `prueba-hermes.txt`: dice la fase exacta y el motivo. No hace falta adivinar.

## Tamaño
El paso "Tamaño" solo apunta números en el log (APK, disco, librerías y el total
con cada modelo). No corta la compilación: el teléfono tiene ~23 GB libres y
caben los dos modelos.

## Si la prueba falla
Bajar el artifact `prueba-hermes` (trae la salida y el log del agente) y mirar
el último paso del log de QEMU. No publicar a mano: primero tiene que contestar.
