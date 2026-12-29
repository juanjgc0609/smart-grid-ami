#!/usr/bin/env bash
# Inicia el cliente web del operador (Spring Boot + React) contra la distribuida o el monolito.
# Uso: scripts/iniciar_web.sh [distribuida|monolito] [opciones]
#   --registro IP:PUERTO   registro en otra maquina (distribuida), p. ej. 192.168.113.64:8000
#   --callback IP          IP de ESTA maquina para los callbacks del Observer (obligatoria si los servicios
#                          corren en otra maquina; con 127.0.0.1 estado-red no podria avisar)
#   --puerto N             puerto HTTP (8090 por defecto; en 205m05 use uno < 9000, fuera del rango efimero)
#   --abierto              escucha en 0.0.0.0 (por defecto 127.0.0.1: se entra por tunel SSH)
#   --fondo                en segundo plano: log en resultados/logs/cliente-web.log, pid en resultados/pids/cliente-web.pid
# Requisito: ./gradlew :cliente-web:bootJar  (deja cliente-web/build/libs/cliente-web.jar)
# Detener:   kill "$(cat resultados/pids/cliente-web.pid)"   (o Ctrl+C si no se uso --fondo)
set -euo pipefail

SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$SRC"

DESTINO=distribuida
if [[ $# -gt 0 && "$1" != --* ]]; then DESTINO=$1; shift; fi
case "$DESTINO" in
    distribuida) CFG="${AMI_CONFIG_DIR:-config}/cliente-web.cfg";;
    monolito) CFG="${AMI_CONFIG_DIR:-config}/cliente-web-monolito.cfg";;
    *) echo "Destino desconocido: $DESTINO (distribuida o monolito)" >&2; exit 1;;
esac

ARGS=("--ami.web.cfg=$CFG")
FONDO=0
while [[ $# -gt 0 ]]; do
    case "$1" in
        --registro)
            [[ $# -ge 2 && "$2" =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}:[0-9]+$ ]] || { echo 'Uso: --registro IP:PUERTO' >&2; exit 1; }
            ARGS+=("--ami.web.registro-proxy=RegistroServicios:tcp -h ${2%:*} -p ${2#*:}"); shift 2;;
        --callback)
            [[ $# -ge 2 && "$2" =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}$ ]] || { echo 'Uso: --callback IP' >&2; exit 1; }
            ARGS+=("--ami.web.callback=tcp -h $2"); shift 2;;
        --puerto)
            [[ $# -ge 2 && "$2" =~ ^[0-9]+$ ]] || { echo 'Uso: --puerto N' >&2; exit 1; }
            ARGS+=("--server.port=$2"); shift 2;;
        --abierto) ARGS+=("--server.address=0.0.0.0"); shift;;
        --fondo) FONDO=1; shift;;
        *) echo "Opcion desconocida: $1" >&2; exit 1;;
    esac
done

JAR="cliente-web/build/libs/cliente-web.jar"
[ -f "$CFG" ] || { echo "No existe $CFG" >&2; exit 1; }
[ -f "$JAR" ] || { echo "Falta $JAR: ejecute ./gradlew :cliente-web:bootJar" >&2; exit 1; }

if (( FONDO )); then
    mkdir -p resultados/logs resultados/pids
    nohup java -jar "$JAR" "${ARGS[@]}" > resultados/logs/cliente-web.log 2>&1 &
    echo $! > resultados/pids/cliente-web.pid
    echo "cliente-web en segundo plano (pid $!); log en resultados/logs/cliente-web.log"
else
    exec java -jar "$JAR" "${ARGS[@]}"
fi
