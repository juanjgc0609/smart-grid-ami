#!/usr/bin/env bash
# Inicia el simulador de medidores (Edge AMI Simulator).
# Uso: scripts/iniciar_simulador.sh [monolito|distribuida] [--Propiedad=valor ...]
#   Ejemplo: scripts/iniciar_simulador.sh monolito --Simulador.Factor=10 --Simulador.IdCorrida=prueba1
# Requisito: ./gradlew :simulador-ami:installDist
set -euo pipefail

SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$SRC"

DESTINO="monolito"
if [[ $# -gt 0 && "$1" != --* ]]; then
    DESTINO="$1"
    shift
fi
CFG="${AMI_CONFIG_DIR:-config}/simulador-${DESTINO}.cfg"
BIN="simulador-ami/build/install/simulador-ami/bin/simulador-ami"

[ -f "$CFG" ] || { echo "No existe $CFG (use monolito o distribuida)" >&2; exit 1; }
[ -x "$BIN" ] || { echo "Falta $BIN: ejecute ./gradlew :simulador-ami:installDist" >&2; exit 1; }

exec "$BIN" "$CFG" "$@"
