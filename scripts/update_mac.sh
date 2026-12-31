#!/bin/bash
# Pone al día Side Screen en este Mac: descarga los cambios, compila y cambia la
# app de Aplicaciones. Si algo falla, la app instalada se queda como estaba.
set -euo pipefail

# En una función para que git pull pueda cambiar este mismo archivo sin romperlo.
main() {
    cd "$(dirname "$0")/.."
    git pull --ff-only

    local log
    log=$(mktemp)
    echo "Compilando (puede tardar unos minutos)..."
    if ! SIDESCREEN_NATIVE=1 ./scripts/build_mac.sh >"$log" 2>&1; then
        echo "No ha compilado. Copia esto:"
        grep "error:" "$log" | sort -u || tail -20 "$log"
        # Al compilar se cierra: se vuelve a abrir la que había.
        open /Applications/SideScreen.app || true
        exit 1
    fi

    pkill -x SideScreen || true
    rm -rf /Applications/SideScreen.app
    cp -R SideScreen.app /Applications/
    open /Applications/SideScreen.app
    echo "Listo. Revisa los permisos de Grabación de pantalla y Accesibilidad."
}

main "$@"
exit
