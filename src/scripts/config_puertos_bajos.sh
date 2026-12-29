#!/usr/bin/env bash
# Copia un directorio de configuracion y baja los puertos de servicio por debajo del rango efimero de 205m05 (9000-65000):
#   -p 10000..10999 -> -p 8000..8999  (10000 -> 8000, 10020 -> 8020, 10150 -> 8150; es restar 2000)
#   -p 11000        -> -p 8900        (monolito)
# No toca ningun otro numero (p. ej. 5544 de PostgreSQL). Falla si DESTINO existe.
#   bash scripts/config_puertos_bajos.sh ~/ami/config-a1-10150 ~/ami/config-a1f-8000
set -euo pipefail
[[ $# -eq 2 ]] || { echo 'Uso: bash scripts/config_puertos_bajos.sh ORIGEN DESTINO'; exit 1; }
ORIGEN=${1%/} DESTINO=${2%/}
[[ -d "$ORIGEN" ]] || { echo "ERROR: no existe $ORIGEN" >&2; exit 1; }
[[ ! -e "$DESTINO" ]] || { echo "ERROR: $DESTINO ya existe" >&2; exit 1; }
cp -r "$ORIGEN" "$DESTINO"
shopt -s nullglob
for cfg in "$DESTINO"/*.cfg; do
    # 10ABC -> 8ABC (restar 2000) y 11000 -> 8900; solo cuando sigue a "-p " y el numero termina ahi (CRLF se conserva).
    sed -b -E -i -e 's/(-p[[:space:]]+)10([0-9]{3})([^0-9]|$)/\18\2\3/g' \
              -e 's/(-p[[:space:]]+)11000([^0-9]|$)/\18900\2/g' "$cfg"
done
# Verificacion: puertos resultantes por archivo; ninguno puede quedar >= 9000 (salvo 5544, que es < 9000 y no se toca).
fallo=0
for cfg in "$DESTINO"/*.cfg; do
    puertos=$(grep -v '^[[:space:]]*#' "$cfg" | grep -oE -e '-p[[:space:]]+[0-9]+' | grep -oE '[0-9]+' | tr '\n' ' ' || true)
    echo "$(basename "$cfg"): ${puertos:-(sin puertos)}"
    for p in $puertos; do
        if (( 10#$p >= 9000 )); then echo "ERROR: $p >= 9000 en $cfg" >&2; fallo=1; fi
    done
done
exit $fallo
