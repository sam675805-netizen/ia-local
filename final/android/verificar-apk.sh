#!/bin/bash
# Comprueba, sobre el APK ya construido, que el invitado va a poder arrancar en el
# teléfono. Es la prueba que faltaba: el fallo real fue
#   CANNOT LINK EXECUTABLE libqemu.so: library "libz.so.1" not found
# porque Android solo extrae a nativeLibraryDir los archivos de lib/<abi>/ que
# terminan en .so, y libz.so.1 no termina en .so.
#
# Uso: bash verificar-apk.sh <archivo.apk>
set -e
APK="${1:?falta el APK}"
TRAB=$(mktemp -d); trap 'rm -rf "$TRAB"' EXIT
cd "$TRAB"
unzip -q "$APK" -d x || { echo "FALLA: no pude abrir el APK"; exit 1; }

sistema="libc.so libm.so libdl.so liblog.so libandroid.so libnativehelper.so libnativewindow.so libGLESv2.so libEGL.so libOpenSLES.so libjnigraphics.so libvulkan.so libstdc++.so"

fallos=0
for ej in libqemu.so libllama-server.so; do
    if [ ! -f "x/lib/arm64-v8a/$ej" ]; then
        echo "FALLA: no está lib/arm64-v8a/$ej en el APK"
        fallos=$((fallos+1)); continue
    fi
    echo "== $ej: librerías que pide =="
    readelf -d "x/lib/arm64-v8a/$ej" | grep NEEDED | sed 's/.*\[//;s/\]//' | sort > "necesita-$ej.txt"
    while read -r n; do
        case " $sistema " in *" $n "*) continue ;; esac
        if [ -f "x/assets/libs/$n" ]; then
            echo "   OK      $n"
        else
            echo "   FALTA   $n  (el enlazador la va a pedir y no está en assets/libs)"
            fallos=$((fallos+1))
        fi
    done < "necesita-$ej.txt"
done

for lista in necesarias-qemu.txt necesarias-llama.txt; do
    [ -f "x/assets/libs/$lista" ] || continue
    while read -r n; do
        [ -n "$n" ] || continue
        if [ ! -f "x/assets/libs/$n" ]; then
            echo "FALLA: $lista nombra $n y no está en assets/libs"
            fallos=$((fallos+1))
        fi
    done < "x/assets/libs/$lista"
    echo "== $lista: revisada =="
done

# Nada con nombre versionado puede quedarse solo en lib/: Android no lo extrae.
for f in x/lib/arm64-v8a/*; do
    case "$(basename "$f")" in
        *.so) ;;
        *) echo "FALLA: $(basename "$f") está en lib/ y no termina en .so (Android no lo extrae)"; fallos=$((fallos+1)) ;;
    esac
done

echo "== resumen =="
echo "   librerías como assets: $(ls x/assets/libs 2>/dev/null | wc -l)"
echo "   ejecutables en lib/: $(ls x/lib/arm64-v8a 2>/dev/null | wc -l)"
if [ "$fallos" -gt 0 ]; then
    echo "RESULTADO: FALLA ($fallos problemas). El invitado no va a arrancar así."
    exit 1
fi
echo "RESULTADO: OK — todas las librerías que piden los ejecutables están en el APK."
