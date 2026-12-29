#!/usr/bin/env bash
# Inicia el monolito (linea base).
# Uso: scripts/iniciar_monolito.sh [ruta-al-cfg] [--Propiedad=valor ...]
#   Experimentos (por defecto), con PostgreSQL (en 205m05), usa config/monolito.cfg (Ami.Repositorio=jdbc):
#       export AMI_BD_CLAVE=...   (la clave no se escribe en archivos)
#       scripts/iniciar_monolito.sh
#   Pruebas locales SIN PostgreSQL (no usar para medir), usa config/monolito-memoria.cfg:
#       scripts/iniciar_monolito.sh config/monolito-memoria.cfg
# Requisito: ./gradlew :monolito-base:installDist
set -euo pipefail

SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$SRC"

# --fondo habilita logs, PID y apagado desde detener_monolito.sh.
FONDO=false
if [[ "${1:-}" == --fondo ]]; then FONDO=true; shift; fi

# Si el primer argumento no empieza por "--", es la ruta del .cfg; si no, se usa el de los experimentos.
if [ "$#" -gt 0 ] && [ "${1#--}" = "$1" ]; then
    CFG="$1"
    shift
else
    CFG="${AMI_CONFIG_DIR:-config}/monolito.cfg"
fi
BIN="monolito-base/build/install/monolito-base/bin/monolito-base"

[ -f "$CFG" ] || { echo "No existe $CFG" >&2; exit 1; }
[ -x "$BIN" ] || { echo "Falta $BIN: ejecute ./gradlew :monolito-base:installDist" >&2; exit 1; }

if "$FONDO"; then
    source "$SRC/scripts/distribuida_comun.sh"
    bloquear
    endpoint_cfg "$CFG" Monolito
    # Para este modo el puerto lo determina el cfg, no una sobrescritura.
    for argumento in "$@"; do
        [[ "$argumento" != --Monolito.Endpoints=* ]] || { error "En --fondo configure Monolito.Endpoints en el cfg"; exit 1; }
    done
    arrancar monolito "$BIN" "$CFG" "$PUERTO" "$@"
else
    exec "$BIN" "$CFG" "$@"
fi
