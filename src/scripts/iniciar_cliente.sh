#!/usr/bin/env bash
# Inicia la consola del operador.
# Uso: scripts/iniciar_cliente.sh [monolito|distribuida] [--Propiedad=valor ...]
# Requisito: ./gradlew :cliente-operador:installDist
set -euo pipefail

SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$SRC"

DESTINO="${1:-monolito}"
shift || true
CFG="${AMI_CONFIG_DIR:-config}/cliente-${DESTINO}.cfg"
BIN="cliente-operador/build/install/cliente-operador/bin/cliente-operador"

[ -f "$CFG" ] || { echo "No existe $CFG (use monolito o distribuida)" >&2; exit 1; }
[ -x "$BIN" ] || { echo "Falta $BIN: ejecute ./gradlew :cliente-operador:installDist" >&2; exit 1; }

exec "$BIN" "$CFG" "$@"
