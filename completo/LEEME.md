# Entorno Linux completo — con el modelo adentro y prueba de punta a punta

Esta es la segunda entrega: la que dice si el camino sirve. Lleva Linux (QEMU), el
modelo Qwen3 1.7B dentro del APK, y una prueba que pregunta al modelo desde dentro
del invitado y muestra la respuesta **y cuántos segundos tardó**.

Todavía **no** trae el agente Hermes. Primero se comprueba que el Linux arranca y
que alcanza al modelo; el agente entra después, sobre algo que ya funciona.

## Los pasos que muestra la pantalla

1. Preparando el disco del sistema… (la primera vez, 15-30 s)
2. Preparando el modelo… (la primera vez copia 1,1 GB)
3. Arrancando el modelo local (Qwen3 1.7B)…
4. Arrancando Linux (QEMU)…
5. Esperando al invitado y su prueba contra el modelo…
6. Listo: el invitado alcanzó el modelo.

En el paso 6 la pantalla muestra, en dos líneas, **la respuesta del modelo y los
segundos que tardó**. Ese número es el que decide si esto sirve o no.

## Si algo falla

La app no se queda muda: el paso actual queda marcado, y debajo está el registro
de QEMU y del modelo, con un botón para volver a verlo.

Si ves un error o se queda mucho rato en un paso:

1. Toma una captura de pantalla completa, con el registro visible.
2. Mándala junto con el modelo del teléfono y la versión de Android.

## Cómo está repartido el trabajo

- **El invitado** (Alpine + QEMU) hace lo que es texto y lógica: Python, y después
  el agente. Aguanta ir emulado.
- **El modelo** corre **nativo** en el teléfono: `llama-server` en `127.0.0.1:8765`.
  El invitado lo ve en `10.0.2.2:8765`, que es el host desde dentro de QEMU.
- La app solo ejecuta `libqemu.so` y `libllama-server.so` desde la carpeta nativa
  del APK, la única con permiso de ejecución. Todo lo demás corre dentro de la
  máquina virtual o en el proceso del modelo.

## Qué lleva dentro

- QEMU para arm64 y las 70 librerías que usa de verdad.
- Kernel e initramfs de Alpine virt para arm64.
- Disco ext4 de 700 MB (comprimido a 21,6 MB) con Alpine, Python 3.12 y la prueba
  que se ejecuta al arrancar.
- llama.cpp para Android y el modelo Qwen3 1.7B Q4_K_M (1.107.409.472 bytes).
- Nada más. No se descarga nada al abrir.

## Requisitos

- Android 8.0 o superior, arm64.
- Unos 2,5 GB libres: 1,17 GB del APK, 700 MB del disco y 1,1 GB del modelo copiado.
- 2 GB de RAM para el invitado, más lo que pida el modelo.

## Lo que no está probado

El APK se compiló y se firmó, y se verificó que las librerías cierren sus
dependencias, que el disco se arme con Python y la prueba dentro, y que el modelo
tenga el tamaño exacto. **Nunca se ejecutó**: donde se armó no hay teléfono ni
emulador arm64.

Los puntos donde puede atorarse el primer arranque, y que el registro va a delatar:
que el initramfs de Alpine encuentre el disco como `/dev/vda`, que al kernel virt no
le falte un módulo, que el servicio `local` de OpenRC ejecute la prueba, y el tiempo
real de descompresión y de copia del modelo.
