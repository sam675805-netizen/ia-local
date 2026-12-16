# Mundo Cubos Agente — PicoClaw con el modelo adentro

Una app de Android que abre con un agente y un modelo de lenguaje ya puestos, sin
Termux, sin cuentas y sin internet.

- PicoClaw (`sipeed/picoclaw` v0.3.1, MIT) corre dentro de la app.
- Trae dentro **Qwen3 1.7B** (Q4_K_M, 1,11 GB): se sirve en
  `http://127.0.0.1:8765/v1` con interfaz compatible con OpenAI.
- Arriba de la pantalla se ve **qué modelo está usando y cuánto pesa**, y hay un
  botón para cambiar.

## Los modelos que puede usar

| Modelo | Dónde está | Peso |
|---|---|---|
| Qwen3 1.7B (Q4_K_M) | dentro de la app, ya puesto | 1,11 GB |
| Qwen3 4B (Q4_K_M) | se baja la primera vez que se elige | 2,50 GB |

- Al bajar el 4B, la app comprueba el tamaño y el sha256 antes de usarlo. Si no
  cuadra, borra el archivo y avisa: **nunca se usa un modelo que no coincida**.
- El techo es este teléfono: **8 GB de memoria, hasta 4B**. Un 7B u 8B no cabe; la
  app lo dice en pantalla al elegir modelo.

## Si algo falla la primera vez

La app **no se queda muda**. Mientras arranca muestra en pantalla en qué paso va
y, si algo se atora, deja a la vista el registro con lo que dijo el proceso.

Si ves un mensaje de error o una pantalla parada:

1. Toma una captura de pantalla completa (con el registro visible).
2. Mándala junto con el modelo de teléfono y la versión de Android.

Con esa captura se sabe exactamente en qué paso se atoró, sin adivinar.

Los tres puntos que pueden pedir ajuste en el primer arranque, y que la captura
va a delatar:

- el puerto del panel (la app prueba 3001, 8080, 18800 y 8000);
- las banderas con las que arranca el servidor del modelo;
- si PicoClaw migra su configuración a `.security.yml` al primer arranque.

## Cómo está armada

```
agente/android/MainActivity.java   arranca todo, elige y baja modelos, muestra el panel
agente/android/build.sh            compila sin Gradle
agente/android/traer-libs.sh       baja binarios y modelo con sha256 comprobado
```

- Los binarios viajan en `lib/arm64-v8a/` con nombre de librería. Android los
  extrae al instalar a su carpeta nativa, que es la única desde la que deja
  ejecutarlos (desde Android 10 no se puede ejecutar nada desde la carpeta de
  datos de la app).
- El modelo incluido va en `assets/` sin comprimir y se copia una sola vez a la
  carpeta de la app, porque el servidor necesita una ruta real.
- No se pide ningún permiso de archivos: la app no lee nada fuera de su carpeta.

## Requisitos

- Android 8.0 o superior, arm64.
- Con el 1.7B: unos 2,4 GB libres (APK de 1,14 GB más la copia del modelo).
- Con el 4B: unos 5 GB libres.
