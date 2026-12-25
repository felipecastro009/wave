# Resolve o SDK do Android do host e exporta ANDROID_HOME, ANDROID_SDK_ROOT e ADB.
# Um SDK só vale se tiver platform-tools/adb executável e o mesmo aapt que o
# qa/onboarding-gate.py escolhe: build-tools/<versão>/aapt pelo último caminho em
# ordem lexicográfica (o gate ordena os caminhos e pega o último; não é semântica
# de "versão mais nova"). A descoberta aqui é mais ampla que a do gate, que lê
# apenas ANDROID_HOME ou o padrão do macOS: o resultado chega ao gate já exportado.
#
# Uso: . qa/android-env.sh
#        descobre, exporta e falha se não houver SDK
#      export WAVE_ANDROID_ENV_DEFINE_ONLY=1; . qa/android-env.sh
#        só define as funções, sem descobrir nem exportar
#
# Glob não é usado de propósito: glob sem correspondência é erro no zsh, e as
# actions do t3.json rodam em zsh. O find leva -L para atravessar build-tools
# que seja symlink, como o glob do gate faria.

wave_android_aapt() {
    [ -d "$1/build-tools" ] || return 1
    wave_pick=$(find -L "$1/build-tools" -mindepth 2 -maxdepth 2 -name aapt 2>/dev/null | sort | tail -1)
    [ -n "$wave_pick" ] || return 1
    [ -f "$wave_pick" ] && [ -x "$wave_pick" ] || return 1
    printf '%s\n' "$wave_pick"
}

wave_android_sdk_ok() {
    [ -n "${1:-}" ] || return 1
    [ -f "$1/platform-tools/adb" ] && [ -x "$1/platform-tools/adb" ] || return 1
    wave_android_aapt "$1" >/dev/null || return 1
    return 0
}

wave_android_sdk_find() {
    for wave_candidate in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" \
        "${HOMEBREW_PREFIX:-/opt/homebrew}/share/android-commandlinetools" \
        "${HOME}/Library/Android/sdk"; do
        wave_android_sdk_ok "$wave_candidate" || continue
        printf '%s\n' "$wave_candidate"
        return 0
    done
    return 1
}

if [ -z "${WAVE_ANDROID_ENV_DEFINE_ONLY:-}" ]; then
    if ! WAVE_ANDROID_SDK=$(wave_android_sdk_find); then
        echo "SDK do Android não encontrado: nenhum candidato tem platform-tools/adb e o aapt de build-tools. Defina ANDROID_HOME." >&2
        return 1 2>/dev/null || exit 1
    fi
    ANDROID_HOME=$WAVE_ANDROID_SDK
    ANDROID_SDK_ROOT=$WAVE_ANDROID_SDK
    ADB=${WAVE_ANDROID_SDK}/platform-tools/adb
    export ANDROID_HOME ANDROID_SDK_ROOT ADB WAVE_ANDROID_SDK
fi
