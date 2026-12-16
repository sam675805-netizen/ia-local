#!/bin/bash
# Baja llama.cpp (para servir el modelo nativo) y el modelo, con sha256 comprobado.
set -e
AQUI="$(cd "$(dirname "$0")" && pwd)"
TRAB="$(mktemp -d)"; trap 'rm -rf "$TRAB"' EXIT
mkdir -p "$AQUI/libs" "$AQUI/assets/modelo"; cd "$TRAB"
comprobar() { R=$(sha256sum "$1" | cut -d' ' -f1); [ "$R" = "$2" ] || { echo "sha256 distinto en $1"; exit 1; }; }
echo "1/2 llama.cpp para Android (Termux) y dependencias"
B=https://packages.termux.dev/apt/termux-main/pool/main
curl -sSfL --retry 3 -o llama.deb  "$B/l/llama-cpp/llama-cpp_1.1.1-4_aarch64.deb"
curl -sSfL --retry 3 -o libcxx.deb "$B/libc/libc++/libc++_30_aarch64.deb"
curl -sSfL --retry 3 -o spawn.deb  "$B/liba/libandroid-spawn/libandroid-spawn_0.3_aarch64.deb"
curl -sSfL --retry 3 -o ssl.deb    "$B/o/openssl/openssl_1:4.1.1_aarch64.deb"
comprobar llama.deb  36c23fea0cc0e1daadc6c14c2672efd083abd1135557b1f3edab9719c58c3c79
comprobar libcxx.deb 53d0b84a7ba7459024257cb94d5b136fe13ef858567f65a8064b35950799f2ca
comprobar spawn.deb  7988fa788ef48ab5da9660443905a2e4099ac36221739d72f5c39acc644b4d1c
comprobar ssl.deb    7fc9cc8ce4e8212cabb70d782dbfdebffab1a42a5f9aee15b706be19e51a5368
for d in llama libcxx spawn ssl; do mkdir -p x_$d && (cd x_$d && ar x ../$d.deb && tar xf data.tar.xz); done
U=data/data/com.termux/files/usr
cp x_llama/$U/bin/llama-server "$AQUI/libs/libllama-server.so"
for f in libllama-server-impl libllama-common libmtmd libllama libggml libggml-base libggml-cpu-android_armv8.0_1 libggml-cpu-android_armv8.2_1 libggml-cpu-android_armv9.2_1; do cp "x_llama/$U/lib/$f.so" "$AQUI/libs/"; done
cp x_ssl/$U/lib/libssl.so.4 x_ssl/$U/lib/libcrypto.so.4 "$AQUI/libs/"
cp x_libcxx/$U/lib/libc++_shared.so "$AQUI/libs/"
cp x_spawn/$U/lib/libandroid-spawn.so "$AQUI/libs/"
chmod +x "$AQUI/libs"/*.so
echo "2/2 modelo Qwen3 1.7B Q4_K_M"
curl -sSfL --retry 3 -o gguf "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf"
comprobar gguf b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897
mv gguf "$AQUI/assets/modelo/qwen3-1.7b.gguf"
echo "listo: $(ls "$AQUI/libs" | wc -l) archivos en libs/"
