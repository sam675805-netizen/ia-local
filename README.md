# Mundo Cubos IA — APK con el modelo dentro

App Android con dos modelos de lenguaje adentro, sin internet, sin cuenta y sin
servicios de pago. La app deja elegir cuál se carga: **Qwen3 1.7B** (mejor
calidad) o **Qwen3 0.6B** (más rápido). Nunca están los dos en memoria: al
cambiar, la app se recarga y solo trae el elegido.

- Paquete: `com.mundocubos.ia` · Android 8.0 o superior (minSdk 26)
- Peso del APK: ~2,0 GB (los modelos van dentro; no se descarga nada al usarla)
- Instalación: descargar el APK del release, permitir "instalar apps desconocidas" y abrir.

## Cómo se compila (GitHub Actions)

El APK se arma solo. No hace falta Android Studio ni Gradle.

1. Actions → **APK IA local** → *Run workflow*.
2. El trabajo baja el motor (transformers.js 3.8.1 y onnxruntime-web 1.21.0) y
   los dos modelos desde Hugging Face, comprueba el tamaño y el sha256 de cada
   archivo, compila con `android/build.sh`, firma y publica el APK como asset del
   release.

Secretos que necesita el repositorio (Settings → Secrets and variables → Actions):

| Secreto | Qué es |
|---|---|
| `KEYSTORE_B64` | la llave `.jks` en base64 (`base64 -w0 llave.jks`) |
| `KEYSTORE_PASS` | la contraseña de la llave |
| `KEYSTORE_ALIAS` | opcional; por defecto `mundocubos` |

Sin la misma llave, Android no deja instalar el APK encima del anterior.

## Estructura

```
android/            MainActivity, ProveedorArchivos, manifiesto, build.sh
ia/site/            index.html, app.js, trabajador.js (el motor corre en un hilo aparte)
.github/workflows/  apk.yml
```

Los modelos y el motor no se guardan en el repositorio: se bajan en cada
compilación y se verifican. Así el repositorio es chico y nadie compila una
versión distinta a la probada.

## Lo que la app hace y lo que no

- Responde y redacta en español, sin red.
- Puede compartir una imagen por el menú de Android con el texto como leyenda
  (`AndroidIA.compartirImagen`).
- No es un agente que decide: 1.7B elige mal las herramientas y se repite.
- No corre con la app cerrada: el modelo vive en la vista web.
