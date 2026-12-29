#!/usr/bin/env bash
# Escenario 4a: tiempo de restablecimiento desde la parada de la ingesta hasta la primera lectura persistida
# por la instancia nueva (solo SELECT, via ConsultaSqlMain).
#   bash scripts/cronometraje_4a.sh <id_corrida> <instante_cero_epoch_ms> <salida.csv> <umbral_hueco_ms>
# El umbral es OBLIGATORIO: no hay valor por defecto valido. Con Factor bajo las lecturas llegan cada 30000 ms y un
# umbral pequeno tomaria el intervalo normal entre lotes como "hueco" y desplazaria el resultado. Elijalo mayor que
# el intervalo normal entre lotes persistidos (30 s / Factor, mas margen) y menor que el restablecimiento esperado.
# <salida.csv> relativo se interpreta desde proyecto/src (el script hace cd a esa carpeta).
# restablecimiento_ms = fin del primer hueco >= umbral entre filas persistidas posteriores al cero; sin hueco, la
# primera fila. Use restablecimiento_ms solo si hubo hueco (ts_fin_primer_hueco no vacio: la instancia vieja persistio
# algo despues de "salir"); si no, use primera_fila_ms. La tabla no guarda que instancia escribio cada fila.
# El instante cero se anota al ejecutar "salir" en la maquina de origen:  date +%s%3N   (GNU date, Linux)
# Sin instante cero se puede usar la consulta sql/consultas/restablecimiento_4a.sql
# (hueco mas largo por corrida) con ConsultaSqlMain.
# Variables: AMI_BD_URL, AMI_BD_USUARIO y AMI_BD_CLAVE (nunca en argumentos).
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/distribuida_comun.sh"
# El umbral es obligatorio: sin el, el script falla y explica como elegirlo
if (( $# < 4 )); then
    echo 'Falta <umbral_hueco_ms> (obligatorio). Uso: bash scripts/cronometraje_4a.sh <id_corrida> <instante_cero_epoch_ms (13 cifras)> <salida.csv> <umbral_hueco_ms>' >&2
    echo 'Elija el umbral mayor que el intervalo normal entre lotes persistidos (30000 ms / Factor, mas margen) y menor que el tiempo de restablecimiento esperado;' >&2
    echo 'con Factor bajo las lecturas llegan cada 30000 ms y un umbral pequeno confundiria ese intervalo con el hueco.' >&2
    exit 1
fi
UMBRAL=$4
if (( $# > 4 )) || [[ ! "$1" =~ ^[a-zA-Z0-9][a-zA-Z0-9._-]*$ || ! "$2" =~ ^[0-9]{13}$ || "$3" != *.csv \
      || ! "$UMBRAL" =~ ^[0-9]{1,9}$ ]]; then
    echo 'Uso: bash scripts/cronometraje_4a.sh <id_corrida> <instante_cero_epoch_ms (13 cifras)> <salida.csv> <umbral_hueco_ms>' >&2
    exit 1
fi
ID=$1; CERO=$2; SALIDA=$3
[[ -n "${AMI_BD_URL:-}" && -n "${AMI_BD_USUARIO:-}" ]] || { error 'Exporte AMI_BD_URL y AMI_BD_USUARIO'; exit 1; }
[[ -n "${AMI_BD_CLAVE:-}" ]] || { error 'Exporte AMI_BD_CLAVE (nunca en argumentos ni archivos)'; exit 1; }
LIB=arquitectura-distribuida/repositorio/build/install/repositorio/lib
[[ -d "$LIB" ]] || { error 'Falta installDist del repositorio'; exit 1; }
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
sed -e "s/__ID_CORRIDA__/$ID/g" -e "s/__CERO_MS__/$CERO/g" -e "s/__UMBRAL_MS__/$UMBRAL/g" \
    sql/consultas/restablecimiento_4a_desde_cero.sql.plantilla > "$TMP/consulta.sql"
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "$LIB/*" ami.comun.persistencia.ConsultaSqlMain "$TMP/consulta.sql" "$SALIDA"
# Muestra siempre ambas medidas (el CSV tiene cabecera y una fila; sin comas dentro de los valores)
awk -F, 'NR==1{for(i=1;i<=NF;i++)c[$i]=i} NR==2{print "primera_fila_ms=" $c["primera_fila_ms"] "  restablecimiento_ms=" $c["restablecimiento_ms"] "  ts_fin_primer_hueco=" $c["ts_fin_primer_hueco"]}' "$SALIDA"
echo "Si restablecimiento_ms esta vacio, no hubo lecturas persistidas despues del instante cero para $ID."
echo "Si ts_fin_primer_hueco esta vacio, no hubo hueco >= $UMBRAL ms: use primera_fila_ms (restablecimiento_ms coincide con ella)."
