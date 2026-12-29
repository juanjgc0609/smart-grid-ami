#!/usr/bin/env bash
# Para el monolito iniciado con iniciar_monolito.sh --fondo.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/distribuida_comun.sh"
[[ $# == 0 ]] || { error "Uso: scripts/detener_monolito.sh"; exit 1; }
bloquear
detener monolito
