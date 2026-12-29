#!/usr/bin/env bash
# Borra datos de corridas; conserva topologia, usuarios y referencia.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/distribuida_comun.sh"
uso() {
    echo 'Uso: bash scripts/limpiar_bd.sh   (sin argumentos)'
    echo 'Variables: AMI_BD_URL, AMI_BD_USUARIO, AMI_BD_CLAVE y AMI_LIMPIAR_CONFIRMA (= nombre de la base).'
    echo 'ATENCION: vacia TODAS las corridas de la base indicada.'
}
if [[ $# -gt 0 ]]; then
    if [[ "$1" == --help || "$1" == -h ]]; then
        uso
        exit 0
    fi
    error "Este script no admite argumentos: $*"
    uso >&2
    exit 1
fi
if [[ -z "${AMI_BD_URL:-}" || -z "${AMI_BD_USUARIO:-}" ]]; then
    error 'Exporte AMI_BD_URL y AMI_BD_USUARIO antes de limpiar'
    exit 1
fi
# No aceptar credenciales embebidas en la URL que se va a mostrar.
if [[ "$AMI_BD_URL" == *'?'* || "$AMI_BD_URL" == *'@'* || "$AMI_BD_URL" == *';'* ]]; then
    error 'Use una URL JDBC sin parametros ni credenciales; la clave va por AMI_BD_CLAVE'
    exit 1
fi
if [[ -z "${AMI_BD_CLAVE:-}" ]]; then
    error 'Exporte AMI_BD_CLAVE (nunca en argumentos ni archivos)'
    exit 1
fi
# La URL debe ser exactamente jdbc:postgresql://host[:puerto]/base (sin parametros ni credenciales).
if ! [[ "$AMI_BD_URL" =~ ^jdbc:postgresql://[^/?@\;:]+(:[0-9]+)?/[A-Za-z0-9_]+$ ]]; then
    error "La URL debe ser jdbc:postgresql://host:puerto/base (solo letras, digitos y _ en la base): $AMI_BD_URL"
    exit 1
fi
# La maquina es compartida: se exige confirmar el nombre de la base que se va a vaciar.
BASE_DATOS=${AMI_BD_URL##*/}
if [[ "${AMI_LIMPIAR_CONFIRMA:-}" != "$BASE_DATOS" ]]; then
    error "Confirme la base a vaciar: export AMI_LIMPIAR_CONFIRMA=$BASE_DATOS"
    exit 1
fi
shopt -s nullglob
for archivo in "$RUNTIME"/*.pid; do
    pid=
    read -r pid < "$archivo" || true
    if vivo "$pid"; then
        error "Detenga los procesos antes de limpiar: $archivo"
        exit 1
    fi
done
LIB=arquitectura-distribuida/repositorio/build/install/repositorio/lib
JARS=("$LIB"/*.jar)
if (( ${#JARS[@]} == 0 )); then
    error 'Falta installDist del repositorio'
    exit 1
fi
printf 'Limpiando datos de corridas en %s (usuario %s)\n' "$AMI_BD_URL" "$AMI_BD_USUARIO"
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "$LIB/*" ami.comun.persistencia.EjecutorSql sql/04_limpiar_corridas.sql
