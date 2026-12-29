#!/usr/bin/env bash
# Copia un directorio de configuracion y lo adapta a UNA maquina del despliegue repartido (Experimento B):
#   - en las lineas "<Adaptador>.Endpoints=": -h 127.0.0.1 (o localhost) -> -h IP_PROPIA (los servicios se anuncian
#     en el registro con ese host, asi que con 127.0.0.1 otras maquinas no los alcanzarian; NO se usa 0.0.0.0);
#   - en las lineas "Registro.Proxy=" (y cualquier clave con RegistroServicios:...): -h -> -h IP_REGISTRO;
#   - en sonda.cfg: Callback.Endpoints=tcp -h IP_PROPIA (se crea la clave si falta), para que los servicios
#     puedan devolver los callbacks a esta maquina.
# Las lineas comentadas (#) no se tocan; los puertos tampoco. Falla si DESTINO existe.
#   bash scripts/config_por_host.sh ~/ami/config-a1f-8000 ~/ami/config-b-ingA 192.168.113.66 192.168.113.64
set -euo pipefail
[[ $# -eq 4 ]] || { echo 'Uso: bash scripts/config_por_host.sh ORIGEN DESTINO IP_PROPIA IP_REGISTRO'; exit 1; }
ORIGEN=${1%/} DESTINO=${2%/} IP_PROPIA=$3 IP_REGISTRO=$4
IP='^[0-9]{1,3}(\.[0-9]{1,3}){3}$'
[[ "$IP_PROPIA" =~ $IP && "$IP_REGISTRO" =~ $IP ]] || { echo 'ERROR: las IP deben ser a.b.c.d' >&2; exit 1; }
[[ -d "$ORIGEN" ]] || { echo "ERROR: no existe $ORIGEN" >&2; exit 1; }
[[ ! -e "$DESTINO" ]] || { echo "ERROR: $DESTINO ya existe" >&2; exit 1; }
cp -r "$ORIGEN" "$DESTINO"
shopt -s nullglob
LOCAL='-h[[:space:]]+(127\.0\.0\.1|localhost)'
for cfg in "$DESTINO"/*.cfg; do
    # sed -b conserva los fin de linea (CRLF) tal cual.
    sed -b -E -i \
        -e "/^[A-Za-z]+\.Endpoints=/ s/$LOCAL/-h $IP_PROPIA/g" \
        -e "/^Registro\.Proxy=|^[^#]*RegistroServicios:/ s/$LOCAL/-h $IP_REGISTRO/g" "$cfg"
done
# La sonda recibe callbacks: su Callback.Endpoints debe anunciar la IP de ESTA maquina.
SONDA="$DESTINO/sonda.cfg"
if [[ -f "$SONDA" ]]; then
    if grep -qE '^Callback\.Endpoints=' "$SONDA"; then
        sed -b -E -i "s/^Callback\.Endpoints=.*/Callback.Endpoints=tcp -h $IP_PROPIA/" "$SONDA"
    else
        printf '\nCallback.Endpoints=tcp -h %s\n' "$IP_PROPIA" >> "$SONDA"
    fi
fi
# Verificacion: ningun Endpoints ni Registro.Proxy (sin comentar) puede conservar 127.0.0.1 o localhost.
fallo=0
for cfg in "$DESTINO"/*.cfg; do
    malas=$(grep -nE '^(([A-Za-z]+\.Endpoints=)|(Registro\.Proxy=)|([^#]*RegistroServicios:))' "$cfg" | grep -E '127\.0\.0\.1|localhost' || true)
    if [[ -n "$malas" ]]; then echo "ERROR: queda 127.0.0.1/localhost en $cfg:" >&2; echo "$malas" >&2; fallo=1; fi
done
# Resumen: lineas relevantes por archivo.
echo "Config $DESTINO (host propio $IP_PROPIA, registro $IP_REGISTRO)"
for cfg in "$DESTINO"/*.cfg; do
    lineas=$(grep -E '^([A-Za-z]+\.Endpoints=|Registro\.Proxy=|Callback\.Endpoints=)' "$cfg" | tr -d '\r' | tr '\n' '|' || true)
    echo "  $(basename "$cfg"): ${lineas:-(sin Endpoints ni Registro.Proxy)}"
done
exit $fallo
