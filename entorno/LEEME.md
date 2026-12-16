# Entorno Linux — prueba de arranque

Una app de Android que lleva un Linux de verdad dentro: QEMU levanta un Alpine con
Python en el propio teléfono. Sin root, sin Termux, sin cuentas y sin internet.

**Esto es una prueba, no el producto final.** Sirve para saber si el Linux arranca
en este teléfono antes de bajar la versión completa, que pesa más de un giga y trae
el agente adentro. Aquí todavía no hay agente ni chat ni modelo.

## La primera vez tarda, y es normal

Al abrir por primera vez, la app descomprime el disco del sistema: **entre 15 y 30
segundos**. Va a decir "Preparando el disco del sistema la primera vez…" y quedarse
ahí un rato. No está colgada.

Después de esa vez ya no vuelve a tardar: el disco queda en la carpeta de la app y
arranca directo.

Los pasos que muestra en pantalla, en orden:

1. Preparando el disco del sistema la primera vez…
2. Arrancando Linux (QEMU)…
3. Esperando a que el invitado arranque…
4. Linux corriendo dentro de la app.

## Si algo falla

La app **no se queda muda**: deja a la vista el registro de QEMU, y hay un botón
para volver a verlo.

Si ves un mensaje de error o se queda mucho rato en un paso:

1. Toma una captura de pantalla completa, con el registro visible.
2. Mándala junto con el modelo del teléfono y la versión de Android.

Con esa captura se sabe en qué paso se atoró, sin adivinar. Los tres puntos que
pueden fallar y que el registro va a delatar:

- si el initramfs de Alpine encuentra el disco como `/dev/vda`;
- si al kernel virt le falta algún módulo;
- cuánto tarda de verdad la descompresión en este teléfono.

## Qué lleva dentro

- QEMU para arm64 (de los paquetes de Termux) y solo las librerías que usa.
- Kernel e initramfs de Alpine virt para arm64.
- Un disco ext4 de 700 MB comprimido a 21,6 MB, con Alpine y Python 3.12.
- Nada más. No hay agente, ni modelo, ni conexión a internet.

## Cómo está armada

```
entorno/android/MainActivity.java    arranca QEMU y muestra los pasos y el registro
entorno/android/build.sh             compila sin Gradle
entorno/android/traer-entorno.sh     baja QEMU y Alpine y arma el disco, con sha256 comprobado
```

- La app solo ejecuta `libqemu.so` desde la carpeta nativa del APK, que es la única
  con permiso de ejecución. Todo lo demás corre dentro de la máquina virtual, así
  que no hace falta ningún truco de versión de Android.
- El modelo, cuando lo haya, **no** vivirá dentro del invitado: correrá nativo en el
  teléfono y el invitado lo verá en `10.0.2.2` (el host para QEMU).

## Requisitos

- Android 8.0 o superior, arm64.
- Unos 800 MB libres: 56 MB del APK más los 700 MB del disco ya descomprimido.
- 2 GB de RAM para el invitado mientras corre.
