#!/usr/bin/env bash
# Inicia todos los servicios, o solo los nombres indicados, en orden de dependencias.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/distribuida_comun.sh"
MODO=memoria
TRABAJADORES=1
SELECCION=()
while (( $# )); do
    case "$1" in
        --memoria) MODO=memoria;;
        --jdbc) MODO=jdbc;;
        --trabajadores)
            [[ $# -ge 2 ]] || { error "Falta numero despues de --trabajadores"; exit 1; }
            TRABAJADORES=$2; shift;;
        --help|-h)
            echo 'Uso: scripts/iniciar_distribuida.sh [--memoria|--jdbc] [--trabajadores N] [servicio ...]'
            exit 0;;
        *) adaptador "$1" >/dev/null
            [[ "$1" != monolito ]] || { error "Use iniciar_monolito.sh"; exit 1; }
            SELECCION+=("$1");;
    esac
    shift
done
natural "$TRABAJADORES" || { error "--trabajadores requiere entero positivo"; exit 1; }
TRABAJADORES=$((10#$TRABAJADORES))
if (( ${#SELECCION[@]} == 0 )); then SELECCION=("${ORDEN[@]}"); fi
bloquear
for servicio in "${ORDEN[@]}"; do
    elegido=false
    for solicitado in "${SELECCION[@]}"; do
        if [[ "$solicitado" == "$servicio" ]]; then elegido=true; fi
    done
    "$elegido" || continue
    cfg="${AMI_CONFIG_DIR:-config}/$servicio.cfg"
    if [[ "$servicio" == repositorio && "$MODO" == memoria ]]; then
        cfg="${AMI_CONFIG_DIR:-config}/repositorio-memoria.cfg"
    fi
    [[ -f "$cfg" ]] || { error "No existe $cfg"; exit 1; }
    endpoint_cfg "$cfg" "$(adaptador "$servicio")"
    bin="arquitectura-distribuida/$servicio/build/install/$servicio/bin/$servicio"
    if [[ "$servicio" == analitica-trabajador ]]; then
        # Puerto del repositorio, leido de su cfg (los trabajadores lo saltan). endpoint_cfg pisa PUERTO: se guarda y restaura.
        PUERTO_TRAB=$PUERTO; ENDPOINT_TRAB=$ENDPOINT; CAMPO_TRAB=$CAMPO_PUERTO
        cfg_repo="${AMI_CONFIG_DIR:-config}/repositorio.cfg"
        if [[ "$MODO" == memoria ]]; then cfg_repo="${AMI_CONFIG_DIR:-config}/repositorio-memoria.cfg"; fi
        [[ -f "$cfg_repo" ]] || { error "No existe $cfg_repo (se necesita para saltar el puerto del repositorio)"; exit 1; }
        endpoint_cfg "$cfg_repo" Repositorio
        PUERTO_REPO=$((10#$PUERTO))
        PUERTO=$PUERTO_TRAB; ENDPOINT=$ENDPOINT_TRAB; CAMPO_PUERTO=$CAMPO_TRAB
        ultimo=$((10#$PUERTO + TRABAJADORES - 1))
        if (( 10#$PUERTO <= PUERTO_REPO && ultimo >= PUERTO_REPO )); then ultimo=$((ultimo + 1)); fi
        (( ultimo <= 65535 )) || { error "No hay suficientes puertos para $TRABAJADORES trabajadores"; exit 1; }
        for (( i=1; i<=TRABAJADORES; i++ )); do
            puerto=$((10#$PUERTO + i - 1))
            # Saltar el puerto reservado al repositorio.
            if (( puerto >= PUERTO_REPO && 10#$PUERTO <= PUERTO_REPO )); then puerto=$((puerto + 1)); fi
            # Conservar el host configurado y cambiar solamente el puerto.
            endpoint=${ENDPOINT/"$CAMPO_PUERTO"/-p $puerto}
            arrancar "$servicio-$i" "$bin" "$cfg" "$puerto" \
                "--Trabajador.Endpoints=$endpoint" "--Ami.IdInstancia=$servicio-${HOSTNAME:-local}-$puerto"
        done
    else
        extras=()
        if [[ "$servicio" == repositorio ]]; then extras+=("--Ami.Repositorio=$MODO"); fi
        arrancar "$servicio" "$bin" "$cfg" "$PUERTO" "${extras[@]}"
    fi
done
echo 'Arranque completado. Consulte scripts/estado_distribuida.sh'
