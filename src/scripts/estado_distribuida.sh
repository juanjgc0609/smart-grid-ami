#!/usr/bin/env bash
# Estado por PID (no prueba disponibilidad remota de ICE).
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/distribuida_comun.sh"
printf '%-28s %-10s %-8s %s\n' SERVICIO PID PUERTO ESTADO
for servicio in "${ORDEN[@]}"; do
    nombres=("$servicio")
    if [[ "$servicio" == analitica-trabajador ]]; then
        nombres=()
        shopt -s nullglob
        for archivo in "$RUNTIME"/analitica-trabajador-*.pid; do
            nombre=${archivo##*/}; nombre=${nombre%.pid}
            [[ "$nombre" == *.entrada ]] || nombres+=("$nombre")
        done
        if (( ${#nombres[@]} == 0 )); then nombres=(analitica-trabajador); fi
    fi
    for nombre in "${nombres[@]}"; do
        pid=-; puerto=-; estado=detenido
        if [[ -f "$RUNTIME/$nombre.pid" ]]; then
            read -r pid < "$RUNTIME/$nombre.pid" || true
            if [[ -f "$RUNTIME/$nombre.puerto" ]]; then read -r puerto < "$RUNTIME/$nombre.puerto" || true; fi
            if vivo "$pid"; then estado=vivo; else estado='detenido (PID obsoleto)'; fi
        fi
        printf '%-28s %-10s %-8s %s\n' "$nombre" "$pid" "$puerto" "$estado"
    done
done
