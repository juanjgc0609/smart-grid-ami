#!/usr/bin/env bash
# Consumidor externo (R14): consulta indices de calidad e historial de consumo de UNA zona.
# Uso:     AMI_CLAVE=<clave> scripts/iniciar_consumidor_externo.sh [monolito|distribuida] <usuario> <zona> <mesDesde> <mesHasta>
# Ejemplo: AMI_CLAVE=regulador01 scripts/iniciar_consumidor_externo.sh distribuida regulador01 Z1 1 12
# La clave va SIEMPRE en la variable de entorno AMI_CLAVE, nunca como argumento (se veria en la lista de procesos).
# Requisito: ./gradlew :consumidor-externo:installDist
# Codigos de salida: 0 bien, 1 error, 2 acceso denegado.
set -euo pipefail

SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$SRC"

DESTINO="${1:-monolito}"
shift || true
CFG="${AMI_CONFIG_DIR:-config}/consumidor-externo-${DESTINO}.cfg"
BIN="consumidor-externo/build/install/consumidor-externo/bin/consumidor-externo"

[ -f "$CFG" ] || { echo "No existe $CFG (use monolito o distribuida)" >&2; exit 1; }
[ -x "$BIN" ] || { echo "Falta $BIN: ejecute ./gradlew :consumidor-externo:installDist" >&2; exit 1; }
[ -n "${AMI_CLAVE:-}" ] || { echo "Defina la variable de entorno AMI_CLAVE con la clave del usuario" >&2; exit 1; }

exec "$BIN" "$CFG" "$@"
