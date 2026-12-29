#!/usr/bin/env bash
# Experimento B (escenario 4a, reubicacion de la ingesta): restablecimiento por hora de EMISION (solo SELECT, via ConsultaSqlMain).
#   bash scripts/cronometraje_4a_emision.sh <id_corrida> <t_cero_epoch_ms> <t_muerte_epoch_ms> <salida.csv>
# t_cero  = instante en que se ordena detener la ingesta de origen; t_muerte = instante en que ya esta detenida
#           (ambos de "date +%s%3N", 13 cifras; los anota serie_b.sh en movimiento.txt).
# Salida (una fila): restablecimiento_emision_ms = min(ts_persistido) de lo emitido desde t_muerte - t_cero;
#                    fin_drenaje_viejo_ms = max(ts_persistido) de lo emitido antes de t_cero - t_cero; y los conteos.
# A diferencia de cronometraje_4a.sh no depende de un umbral de hueco: usa la marca de emision del simulador.
# Consulta: sql/consultas/restablecimiento_4a_por_emision.sql.plantilla. <salida.csv> relativo se cuenta desde proyecto/src.
# Variables: AMI_BD_URL, AMI_BD_USUARIO y AMI_BD_CLAVE (nunca en argumentos).
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/distribuida_comun.sh"
USO='Uso: bash scripts/cronometraje_4a_emision.sh <id_corrida> <t_cero_epoch_ms (13 cifras)> <t_muerte_epoch_ms (13 cifras)> <salida.csv>'
if (( $# != 4 )) || [[ ! "$1" =~ ^[a-zA-Z0-9][a-zA-Z0-9._-]*$ || ! "$2" =~ ^[0-9]{13}$ || ! "$3" =~ ^[0-9]{13}$ || "$4" != *.csv ]]; then
    echo "$USO" >&2; exit 1
fi
ID=$1; CERO=$2; MUERTE=$3; SALIDA=$4
(( MUERTE >= CERO )) || { error 't_muerte debe ser >= t_cero'; exit 1; }
[[ -n "${AMI_BD_URL:-}" && -n "${AMI_BD_USUARIO:-}" ]] || { error 'Exporte AMI_BD_URL y AMI_BD_USUARIO'; exit 1; }
[[ -n "${AMI_BD_CLAVE:-}" ]] || { error 'Exporte AMI_BD_CLAVE (nunca en argumentos ni archivos)'; exit 1; }
LIB=arquitectura-distribuida/repositorio/build/install/repositorio/lib
[[ -d "$LIB" ]] || { error 'Falta installDist del repositorio'; exit 1; }
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
sed -e "s/__ID_CORRIDA__/$ID/g" -e "s/__CERO_MS__/$CERO/g" -e "s/__MUERTE_MS__/$MUERTE/g" \
    sql/consultas/restablecimiento_4a_por_emision.sql.plantilla > "$TMP/consulta.sql"
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "$LIB/*" ami.comun.persistencia.ConsultaSqlMain "$TMP/consulta.sql" "$SALIDA"
awk -F, 'NR==1{for(i=1;i<=NF;i++)c[$i]=i} NR==2{print "restablecimiento_emision_ms=" $c["restablecimiento_emision_ms"] "  fin_drenaje_viejo_ms=" $c["fin_drenaje_viejo_ms"] "  lecturas_antes=" $c["lecturas_antes"] "  lecturas_despues=" $c["lecturas_despues"]}' "$SALIDA"
echo "Si restablecimiento_emision_ms esta vacio, no hubo lecturas emitidas desde t_muerte para $ID."
