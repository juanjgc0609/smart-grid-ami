#!/usr/bin/env bash
# Exporta a CSV la evidencia de la base (solo lectura): sirve para guardarla ANTES de limpiar_bd.sh.
#   bash scripts/conteo_bd.sh salida.csv              conteos por corrida + vistas de metricas y duplicados
#   bash scripts/conteo_bd.sh --balances salida.csv   corrida_analitica + balances de transformador y circuito
# Con salida.csv los demas archivos llevan sufijo: salida_metricas.csv, salida_duplicados.csv, salida_criticas.csv (eventos por codigo),
# salida_balance_transformador.csv, salida_balance_circuito.csv.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/distribuida_comun.sh"
uso() {
    echo 'Uso: bash scripts/conteo_bd.sh [--balances] <archivo_salida.csv>'
    echo 'Variables: AMI_BD_URL, AMI_BD_USUARIO y AMI_BD_CLAVE. Solo ejecuta SELECT.'
}
MODO=conteo
if [[ "${1:-}" == --help || "${1:-}" == -h ]]; then
    uso
    exit 0
fi
if [[ "${1:-}" == --balances ]]; then
    MODO=balances
    shift
fi
if [[ $# != 1 || "$1" != *.csv ]]; then
    uso >&2
    error 'Indique un unico archivo de salida terminado en .csv'
    exit 1
fi
SALIDA=$1
if [[ -z "${AMI_BD_URL:-}" || -z "${AMI_BD_USUARIO:-}" ]]; then
    error 'Exporte AMI_BD_URL y AMI_BD_USUARIO'
    exit 1
fi
if [[ -z "${AMI_BD_CLAVE:-}" ]]; then
    error 'Exporte AMI_BD_CLAVE (nunca en argumentos ni archivos)'
    exit 1
fi
# Una ruta relativa se cuenta desde proyecto/src (distribuida_comun.sh cambia a esa carpeta); use rutas absolutas en ganchos.
BASE=${SALIDA%.csv}
if [[ "$MODO" == conteo ]]; then
    CONSULTAS=(
        sql/consultas/conteo_corridas.sql "$SALIDA"
        sql/consultas/metricas_corrida.sql "${BASE}_metricas.csv"
        sql/consultas/duplicados_criticos.sql "${BASE}_duplicados.csv"
        sql/consultas/criticas_corrida.sql "${BASE}_criticas.csv"
    )
else
    CONSULTAS=(
        sql/consultas/corrida_analitica.sql "$SALIDA"
        sql/consultas/balance_transformador.sql "${BASE}_balance_transformador.csv"
        sql/consultas/balance_circuito.sql "${BASE}_balance_circuito.csv"
    )
fi
LIB=arquitectura-distribuida/repositorio/build/install/repositorio/lib
JARS=("$LIB"/*.jar)
if (( ${#JARS[@]} == 0 )); then
    error 'Falta installDist del repositorio'
    exit 1
fi
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "$LIB/*" ami.comun.persistencia.ConsultaSqlMain "${CONSULTAS[@]}"
