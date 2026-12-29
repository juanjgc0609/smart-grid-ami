#!/usr/bin/env bash
# Inicia la sonda de latencia (N operadores sin interfaz). Escribe resultados/latencias_<idCorrida>.csv
# Uso: scripts/iniciar_sonda.sh [--Sonda.Operadores=30] [--Sonda.DuracionSeg=60] [--Sonda.IdCorrida=x] [--Cliente.Modo=registro ...]
# Requisito: ./gradlew :cliente-operador:installDist
set -euo pipefail

SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$SRC"

BIN="cliente-operador/build/install/cliente-operador/bin/sonda-latencia"
[ -x "$BIN" ] || { echo "Falta $BIN: ejecute ./gradlew :cliente-operador:installDist" >&2; exit 1; }

exec "$BIN" "${AMI_CONFIG_DIR:-config}/sonda.cfg" "$@"
