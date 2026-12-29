#!/usr/bin/env bash
# Escenario A2d (analitica con caida de un trabajador), para 205m05. Pensado para correr en segundo plano:
#   nohup bash scripts/serie_a2d.sh > resultados/experimentos/serie_a2d_$(date +%Y%m%d).log 2>&1 &
# Casos (distribuida, jdbc, 4 trabajadores, 1 repeticion cada uno, limite 3600 s):
#   control = sin fallo (referencia propia de la serie)
#   mitad   = kill -9 de analitica-trabajador-2 a 210 s del arranque del lanzador (sin relanzar)
#   inicio  = kill -9 de analitica-trabajador-2 a 12 s de "Arranque completado", con --espera-trabajadores 20 (sin relanzar)
# Orden: control-p1; luego 3 pares alternando inicio/mitad (p1: inicio,mitad; p2: mitad,inicio; p3: inicio,mitad).
# Cada corrida: experimento_analitica.sh + inyectar_caida.sh en paralelo; despues comparar_balances.sh contra la
# referencia (s15-5a, 4 trabajadores) y contra el control, y validez.txt con los criterios del caso.
# Se detiene ante la primera corrida fallida o invalida (SERIE_CONTINUAR_SI_INVALIDA=1 solo salta las invalidas).
# Reanudar: repita con la misma SERIE; los casos con validez.txt = VALIDA se omiten.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/distribuida_comun.sh"   # cd a proyecto/src, RUNTIME, vivo()

# ---- Variables (se pueden sobrescribir con el entorno) ----
CONFIG_DIR=${CONFIG_DIR:-$HOME/ami/config-a1-10150}   # config de 205m05 con acceso en el puerto 10150
DATASET=${DATASET:-$HOME/ami_datos/dataset_anual_completo}
CSV_TELEMETRIA=${CSV_TELEMETRIA:-$DATASET/telemetria_ami_piloto.csv}   # el que se saca de la cache con dd iflag=nocache
REFERENCIA=${REFERENCIA:-resultados/experimentos/s15-5a/analitica-distribuida-t4/r1}   # balances de la medicion 5a (4 trabajadores)
SERIE=${SERIE:-a2d-$(date +%Y%m%d)}
VICTIMA=analitica-trabajador-2
TRABAJADORES=4
export AMI_BD_URL=${AMI_BD_URL:-jdbc:postgresql://localhost:5544/smartgrid}
export AMI_BD_USUARIO=${AMI_BD_USUARIO:-ami}
if [[ -z "${AMI_BD_CLAVE:-}" ]]; then AMI_BD_CLAVE="$(cat "$HOME/pg_ami/credencial.txt")"; fi
export AMI_BD_CLAVE
export AMI_CLAVE=${AMI_CLAVE:-analista01}   # usuario analista del lanzador (clave = usuario en la semilla de demostracion)
export AMI_CONFIG_DIR="$CONFIG_DIR"

[[ -f "$CONFIG_DIR/lanzador-analitica.cfg" ]] || { error "Falta $CONFIG_DIR/lanzador-analitica.cfg"; exit 1; }
[[ -f "$CSV_TELEMETRIA" ]] || { error "No existe $CSV_TELEMETRIA"; exit 1; }
[[ -s "$REFERENCIA/balances_bd_balance_transformador.csv" && -s "$REFERENCIA/balances_bd_balance_circuito.csv" ]] || {
    error "Faltan los balances de referencia en $REFERENCIA"; exit 1; }
# No debe haber otro experimento ni servicios propios vivos.
[[ ! -d "$RUNTIME/.experimento" ]] || { error 'Ya hay un experimento en curso'; exit 1; }
shopt -s nullglob
for archivo in "$RUNTIME"/*.pid; do
    pid=; read -r pid < "$archivo" || true
    ! vivo "$pid" || { error "Hay un proceso administrado vivo: $archivo"; exit 1; }
done

ANTES="AMI_LIMPIAR_CONFIRMA=smartgrid bash scripts/limpiar_bd.sh && dd if=\"$CSV_TELEMETRIA\" iflag=nocache count=0 status=none"
DESPUES='bash scripts/conteo_bd.sh --balances "$AMI_REP_DIR/balances_bd.csv"'

# SIGINT/SIGTERM sobre la serie: detener el orquestador y el inyector hijos (el orquestador apaga sus servicios).
# A mano: kill <PID de la serie>; si quedan servicios, bash scripts/detener_distribuida.sh y bash scripts/detener_monolito.sh.
EXP_PID= INY_PID=
interrumpir() {
    trap '' INT TERM
    echo "INTERRUMPIDA $(date -Is)"
    [[ -z "$INY_PID" ]] || kill "$INY_PID" 2>/dev/null || true
    [[ -z "$EXP_PID" ]] || kill "$EXP_PID" 2>/dev/null || true
    wait 2>/dev/null || true
    echo SERIE_DETENIDA
    exit 143
}
trap interrumpir INT TERM

# Ultimo valor de la columna $2 en el CSV $1 (cabecera en la primera linea).
columna() {
    awk -F, -v c="$2" '{sub(/\r$/,"")} NR==1{for(i=1;i<=NF;i++) if($i==c) k=i; next} NF>0 && k{v=$k} END{print v}' "$1"
}
# Ruta de la carpeta de una corrida de este script.
carpeta_de() { echo "resultados/experimentos/$1/analitica-distribuida-t$TRABAJADORES/r1"; }

# Comparaciones de balances de una corrida contra la referencia y contra el control.
comparar() {
    local carpeta=$1 control=$2 tipo codigo
    for tipo in transformador circuito; do
        codigo=0
        bash scripts/comparar_balances.sh "$REFERENCIA/balances_bd_balance_$tipo.csv" "$carpeta/balances_bd_balance_$tipo.csv" \
            > "$carpeta/comparacion_referencia_$tipo.txt" 2>&1 || codigo=$?
        echo "comparar con la referencia ($tipo): salida $codigo ($(tail -n 1 "$carpeta/comparacion_referencia_$tipo.txt"))"
        if [[ -n "$control" ]]; then
            codigo=0
            bash scripts/comparar_balances.sh "$control/balances_bd_balance_$tipo.csv" "$carpeta/balances_bd_balance_$tipo.csv" \
                > "$carpeta/comparacion_control_$tipo.txt" 2>&1 || codigo=$?
            echo "comparar con el control ($tipo): salida $codigo ($(tail -n 1 "$carpeta/comparacion_control_$tipo.txt"))"
        fi
    done
}

# validez.txt: una linea por criterio y al final VALIDA o INVALIDA: motivos.
validar() {
    local caso=$1 carpeta=$2 csv maestro motivos= v
    csv="$carpeta/analitica/lanzador_analitica.csv"
    maestro=("$carpeta"/servicios/analitica-maestro-*.csv)
    {
        echo "caso=$caso"
        if [[ ! -s "$csv" ]]; then echo 'lanzador_analitica.csv ausente'; echo 'INVALIDA: falta el CSV del lanzador'; return 0; fi
        local trab filas_t filas_c reasig sin omit
        trab=$(columna "$csv" trabajadores); filas_t=$(columna "$csv" filasTransformador); filas_c=$(columna "$csv" filasCircuito)
        reasig=$(columna "$csv" tareasReasignadas); sin=$(columna "$csv" filasSinCuadrar)
        omit=
        if (( ${#maestro[@]} > 0 )); then omit=$(columna "${maestro[0]}" trabajadoresOmitidos); fi
        echo "trabajadores=$trab"
        echo "filasTransformador=$filas_t"
        echo "filasCircuito=$filas_c"
        echo "tareasReasignadas=$reasig"
        echo "filasSinCuadrar=$sin"
        echo "trabajadoresOmitidos=${omit:-(sin CSV del maestro)}"
        case "$caso" in
            control)
                [[ "$trab" == 4 ]] || motivos+=" trabajadores=$trab(esperado 4);"
                [[ "$reasig" == 0 ]] || motivos+=" tareasReasignadas=$reasig(esperado 0);"
                [[ "${omit:-0}" == 0 ]] || motivos+=" trabajadoresOmitidos=$omit(esperado 0);";;
            mitad)
                grep -qx CAIDA_OK "$carpeta/caida.txt" 2>/dev/null || motivos+=' caida.txt sin CAIDA_OK;'
                ! grep -q '^CAIDA_TARDIA' "$carpeta/caida.txt" 2>/dev/null || motivos+=' la caida fue tardia (lanzador ya terminado);'
                [[ "$trab" == 4 ]] || motivos+=" trabajadores=$trab(esperado 4);"
                [[ "$reasig" =~ ^[0-9]+$ ]] && (( reasig >= 1 )) || motivos+=" tareasReasignadas=$reasig(esperado >=1);"
                [[ "$filas_t" == 960 ]] || motivos+=" filasTransformador=$filas_t(esperado 960);"
                [[ "$filas_c" == 48 ]] || motivos+=" filasCircuito=$filas_c(esperado 48);"
                [[ "$sin" == 0 ]] || motivos+=" filasSinCuadrar=$sin(esperado 0);";;
            inicio)
                grep -qx CAIDA_OK "$carpeta/caida.txt" 2>/dev/null || motivos+=' caida.txt sin CAIDA_OK;'
                [[ "$omit" == 1 ]] || motivos+=" trabajadoresOmitidos=${omit:-?}(esperado 1);"
                [[ "$trab" == 3 ]] || motivos+=" trabajadores=$trab(esperado 3);"
                [[ "$reasig" == 0 ]] || motivos+=" tareasReasignadas=$reasig(esperado 0);";;
        esac
        [[ ! -e "$carpeta/FALLIDA.txt" ]] || motivos+=' existe FALLIDA.txt;'
        # Informativo: igualdad de balances (no es criterio de validez; una diferencia es un hallazgo).
        for v in "$carpeta"/comparacion_*.txt; do echo "$(basename "$v"): $(tail -n 1 "$v")"; done
        if [[ -z "$motivos" ]]; then echo VALIDA; else echo "INVALIDA:$motivos"; fi
    } > "$carpeta/validez.txt"
    tail -n 1 "$carpeta/validez.txt"
}

# Ejecuta un caso (control|mitad|inicio) con la etiqueta dada. Devuelve 1 si hay que detener la serie.
ejecutar() {
    local caso=$1 etiqueta=$2 carpeta espera=10 extra=() inyectar=() codigo=0
    carpeta=$(carpeta_de "$etiqueta")
    if [[ -f "$carpeta/validez.txt" && "$(tail -n 1 "$carpeta/validez.txt")" == VALIDA ]]; then
        echo "OMITIDO $etiqueta (ya VALIDA)"; return 0
    fi
    [[ ! -e "$carpeta" ]] || { echo "ERROR: carpeta existe ($carpeta): use otra SERIE"; return 1; }
    case "$caso" in
        control) ;;
        mitad)
            extra=(--caida-esperada "$VICTIMA")
            inyectar=(--sincronizar lanzador --matar-en 210);;
        inicio)
            espera=20; extra=(--caida-esperada "$VICTIMA")
            inyectar=(--sincronizar arranque --matar-en 12);;
    esac
    echo "INICIO $(date -Is) $caso $etiqueta"
    if [[ "$caso" != control ]]; then
        bash scripts/inyectar_caida.sh --carpeta "$carpeta" --servicio "$VICTIMA" ${inyectar[@]+"${inyectar[@]}"} --modo jdbc --plazo 1800 &
        INY_PID=$!
    fi
    # En segundo plano + wait: asi el trap de SIGINT/SIGTERM actua de inmediato.
    bash scripts/experimento_analitica.sh --destino distribuida --modo jdbc --etiqueta "$etiqueta" \
        --trabajadores "$TRABAJADORES" --repeticiones 1 --limite 3600 --espera-trabajadores "$espera" \
        ${extra[@]+"${extra[@]}"} \
        --antes-de-cada-rep "$ANTES" --despues-de-cada-rep "$DESPUES" -- \
        --Lanzador.MesDesde=1 --Lanzador.MesHasta=12 --Lanzador.Transformadores= &
    EXP_PID=$!
    wait "$EXP_PID" || codigo=$?
    EXP_PID=
    if [[ -n "$INY_PID" ]]; then
        if (( codigo != 0 )) && kill -0 "$INY_PID" 2>/dev/null; then kill "$INY_PID" 2>/dev/null || true; fi
        wait "$INY_PID" || echo "ADVERTENCIA: el inyector termino con error (vea $carpeta/caida.txt)"
        INY_PID=
    fi
    if (( codigo != 0 )) || [[ -e "$carpeta/FALLIDA.txt" ]]; then
        echo "FALLO $(date -Is) $caso $etiqueta (salida $codigo)"; return 1
    fi
    local control=
    [[ "$caso" == control ]] || control=$(carpeta_de "$SERIE-control-p1")
    [[ -z "$control" || -s "$control/balances_bd_balance_transformador.csv" ]] || control=
    comparar "$carpeta" "$control"
    if [[ "$(validar "$caso" "$carpeta")" != VALIDA ]]; then
        echo "INVALIDA $etiqueta: $(tail -n 1 "$carpeta/validez.txt")"
        [[ "${SERIE_CONTINUAR_SI_INVALIDA:-0}" == 1 ]] || return 1
    fi
    echo "FIN $(date -Is) $caso $etiqueta"
}

echo "PID $$ ; serie $SERIE ; config $CONFIG_DIR"
ejecutar control "$SERIE-control-p1" || { echo SERIE_DETENIDA; exit 1; }
for par in 1 2 3; do
    if (( par % 2 )); then casos=(inicio mitad); else casos=(mitad inicio); fi
    for caso in "${casos[@]}"; do
        ejecutar "$caso" "$SERIE-$caso-p$par" || { echo SERIE_DETENIDA; exit 1; }
    done
done
echo SERIE_FINALIZADA
