#!/usr/bin/env bash
# Apaga en orden inverso. No fuerza la salida: conserva PID si vence el plazo.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/distribuida_comun.sh"
[[ $# == 0 ]] || { error "Uso: scripts/detener_distribuida.sh"; exit 1; }
bloquear
shopt -s nullglob
# Primero todos los trabajadores, tambien si se uso otro N en la ultima corrida.
archivos=("$RUNTIME"/analitica-trabajador-*.pid)
for (( i=${#archivos[@]}-1; i>=0; i-- )); do
    nombre=${archivos[i]##*/}; nombre=${nombre%.pid}
    [[ "$nombre" == *.entrada ]] && continue
    detener "$nombre" || exit 1
done
for (( i=${#ORDEN[@]}-2; i>=0; i-- )); do detener "${ORDEN[i]}" || exit 1; done
echo 'Distribuida detenida'
