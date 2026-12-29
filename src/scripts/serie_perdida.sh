#!/usr/bin/env bash
# Escenario 2 (entrega garantizada de senales criticas con 30 % de mensajes perdidos), para 205m05. En segundo plano:
#   nohup bash scripts/serie_perdida.sh > resultados/experimentos/serie_perdida_$(date +%Y%m%d).log 2>&1 &
# Modo seco (imprime las 6 corridas con sus parametros, no ejecuta nada ni necesita credenciales):
#   bash scripts/serie_perdida.sh --seco
# 3 pares (p1, p2, p3); orden alternado como en A1: p1 y p3 monolito y luego distribuida, p2 al reves.
# Cada corrida es la de factor 30 de serie_a1_media_rafaga.sh (600 s, semilla 42, 30 operadores, sonda 780 s,
# drenaje 120 s, misma ventana de datos y mismas criticas programadas) con repositorio jdbc y limpiar_bd.sh antes de
# cada corrida; lo unico que cambia es el enlace medidor -> sistema: Fallos.Perdida=0.3 (CanalConFallos).
# Opcional (variables de entorno): corte del enlace. Por defecto no hay corte (CORTE_SEG=0). El protocolo deja
# PENDIENTE el instante de inicio del corte y si la perdida va al envio, al acuse o a ambos; por eso son variables:
#   CORTE_SEG=60 CORTE_INICIO_SEG=<s> PERDER_ACK=0.3  bash scripts/serie_perdida.sh
# Esta serie es la parte de PERDIDA DEL 30 % del Escenario 2. El protocolo define tambien un corte de 60 s; aqui queda en 0
# porque el instante de inicio esta PENDIENTE. Si CORTE_SEG>0 el motivo incluye latencia_restablecimiento_no_evaluada.
# NO se reanuda: si la carpeta de una corrida ya existe, la serie se detiene; para repetir use otra SERIE o FECHA.
# Por corrida deja, ademas de la evidencia de experimento_ingesta.sh (que ya escribe parametros.txt):
# parametros_serie.txt, clientes_serie.txt (SHA-256 de .cfg y
# jars), conteo_bd*.csv y veredicto.csv / veredicto.txt. El veredicto separa dos cosas:
#   VALIDA = el experimento se ejecuto bien (sin FALLIDA.txt, con conteo_bd.csv, criticas emitidas > 0).
#   CUMPLE_E2 / NO_CUMPLE_E2 = el sistema cumple el criterio del Escenario 2: 100 % de las criticas emitidas
#   registradas (id distintos) y 0 duplicados. En el monolito 'faltantes' cuenta filas (cota inferior) y NO_CUMPLE_E2 es el
#   resultado esperado: no hay Reliable Messaging. Sin conteo_bd_criticas.csv o conteo_bd_duplicados.csv, o si
#   experimento_ingesta.sh sale con error, la corrida es INVALIDA (ni CUMPLE ni NO_CUMPLE). Las pendientes (sin acuse al cierre) se informan aparte.
# Se detiene ante la primera corrida no VALIDA. Una corrida NO_CUMPLE_E2 no detiene la serie: es un resultado.
set -euo pipefail

SECO=0
if [[ "${1:-}" == --seco ]]; then SECO=1; fi

# ---- Variables (se pueden sobrescribir con el entorno) ----
HOME_AMI=${HOME_AMI:-$HOME/ami}
CONFIG_DIR=${CONFIG_DIR:-$HOME_AMI/config-a1f-8000}   # puertos 8000-8150 (ver LEEME de scripts)
DATASET=${DATASET:-$HOME/ami_datos/dataset_anual_completo}
INDICE=${INDICE:-$HOME_AMI/indice}
EVENTOS_F30=${EVENTOS_F30:-$HOME_AMI/eventos_a1_f30_20261119.csv}
FECHA=${FECHA:-$(date +%Y%m%d)}
SERIE=${SERIE:-perdida-$FECHA}
PERDIDA=${PERDIDA:-0.3}              # Escenario 2: 30 % de mensajes perdidos (por lote en monolito, por senal en distribuida)
PERDER_ACK=${PERDER_ACK:-0.0}        # PENDIENTE del protocolo: perdida del acuse; 0.0 = solo se pierde el envio
CORTE_SEG=${CORTE_SEG:-0}            # 0 = sin corte; el Escenario 2 menciona 60 s
CORTE_INICIO_SEG=${CORTE_INICIO_SEG:-0}
BASE_EXP=resultados/experimentos
GLOBAL="$BASE_EXP/${SERIE}_resumen_perdida.csv"
CABECERA='etiqueta,destino,id_corrida,criticas_emitidas,criticas_confirmadas,criticas_sin_confirmar,criticas_invalidas,criticas_reintentos,criticas_registradas_distintas,duplicados,faltantes,aceptados_simulador,lecturas_bd,validez,cumple_e2,motivo'

EXP_PID=
# SIGINT/SIGTERM: detener el experimento hijo (su orquestador apaga los servicios).
interrumpir() {
    trap '' INT TERM
    echo "INTERRUMPIDA $(date -Is)"
    [[ -z "$EXP_PID" ]] || kill "$EXP_PID" 2>/dev/null || true
    wait 2>/dev/null || true
    echo SERIE_DETENIDA
    exit 143
}
trap interrumpir INT TERM

# Imprime el comando (modo seco) o lo ejecuta.
correr() {
    if (( SECO )); then printf 'CMD:'; printf ' %q' "$@"; printf '\n'; else "$@"; fi
}

# Parametros del simulador de la corrida (los mismos en modo seco y real), uno por linea.
parametros_simulador() {
    printf '%s\n' --Simulador.Modo=replay --Simulador.Semilla=42 --Simulador.Factor=30 \
        --Simulador.DuracionSeg=600 --Simulador.Desde=2025-01-31 --Simulador.Hasta=2025-02-02 \
        --Simulador.Transformadores=todos --Simulador.Terminal=false --Simulador.TerminalesCampo=2 \
        --Simulador.TerminalCadenciaTicks=10 --Simulador.ProbCritico=0.0 --Simulador.EventosProgramados="$EVENTOS_F30" \
        --Dataset.Carpeta="$DATASET" --Indice.Carpeta="$INDICE" \
        --Fallos.Perdida="$PERDIDA" --Fallos.PerderAck="$PERDER_ACK" \
        --Fallos.CorteInicioSeg="$CORTE_INICIO_SEG" --Fallos.CorteSeg="$CORTE_SEG"
}

# Ultimo valor de la columna $2 del CSV $1 ("" si falta).
columna() {
    [[ -s "$1" ]] || return 0
    awk -F, -v c="$2" '{sub(/\r$/,"")} NR==1{for(i=1;i<=NF;i++) if($i==c) k=i; next} NF>0 && k{v=$k} END{print v}' "$1"
}

if (( SECO )); then
    echo "MODO SECO: no se ejecuta nada. Serie $SERIE, config $CONFIG_DIR, eventos $EVENTOS_F30"
else
    cd "$(dirname "${BASH_SOURCE[0]}")/.."        # proyecto/src
    export AMI_BD_URL=${AMI_BD_URL:-jdbc:postgresql://localhost:5544/smartgrid}
    export AMI_BD_USUARIO=${AMI_BD_USUARIO:-ami}
    if [[ -z "${AMI_BD_CLAVE:-}" ]]; then AMI_BD_CLAVE="$(cat "$HOME/pg_ami/credencial.txt")"; fi
    export AMI_BD_CLAVE
    export AMI_CONFIG_DIR="$CONFIG_DIR"
    [[ -f "$CONFIG_DIR/registro.cfg" ]] || { echo "ERROR: falta la configuracion en $CONFIG_DIR" >&2; exit 1; }
    [[ -e "$EVENTOS_F30" ]] || { echo "ERROR: falta $EVENTOS_F30 (se genera con generar_eventos_programados.sh, ver serie_a1f.sh)" >&2; exit 1; }
    if [[ -s "$GLOBAL" && "$(head -n 1 "$GLOBAL" | tr -d '\r')" != "$CABECERA" ]]; then
        echo "ERROR: $GLOBAL tiene otro encabezado; use otra SERIE" >&2; exit 1
    fi
fi

# Puertos de escucha (*.Endpoints) libres antes de empezar; sin ss se avisa y se sigue (como serie_a1f.sh).
if (( ! SECO )); then
    if command -v ss >/dev/null 2>&1; then
        LISTEN_ACTUAL=$(ss -ltn 2>/dev/null || true)
        for cfg in "$CONFIG_DIR"/*.cfg; do
            for p in $(grep -E '^[A-Za-z]+\.Endpoints=' "$cfg" | grep -oE -e '-p[[:space:]]+[0-9]+' | grep -oE '[0-9]+' || true); do
                if grep -qE ":$p[[:space:]]" <<< "$LISTEN_ACTUAL"; then echo "ERROR: el puerto $p ($cfg) ya esta ocupado; no se lanza nada" >&2; exit 1; fi
            done
        done
    else
        echo 'AVISO: no hay ss; no se comprueba que los puertos de escucha esten libres'
    fi
fi

# Escribe parametros_serie.txt y clientes_serie.txt (SHA-256 de configuracion y jars) de la corrida.
registrar_parametros() {
    local etiqueta=$1 destino=$2 base=$3
    mkdir -p "$base"
    {
        echo "fecha=$(date -Is)"; echo "serie=$SERIE"; echo "etiqueta=$etiqueta"; echo "destino=$destino"
        echo "maquina=$(hostname)"; echo "version=$(head -n 1 VERSION_GIT.txt 2>/dev/null || echo desconocida)"
        echo "config_dir=$CONFIG_DIR"; echo "factor=30 duracion_s=600 semilla=42 sonda_s=780 drenaje_s=120 operadores=30"
        echo "perdida=$PERDIDA perder_ack=$PERDER_ACK corte_seg=$CORTE_SEG corte_inicio_seg=$CORTE_INICIO_SEG"
        echo "eventos=$EVENTOS_F30"
        echo "alcance=parte de perdida del 30 % del Escenario 2; corte de 60 s del protocolo: corte_seg=$CORTE_SEG (inicio PENDIENTE)"
    } > "$base/parametros_serie.txt"
    {
        sha256sum config/simulador-"$destino".cfg config/sonda.cfg 2>/dev/null || true
        sha256sum "$CONFIG_DIR"/*.cfg 2>/dev/null || true
        sha256sum simulador-ami/build/install/simulador-ami/lib/*.jar 2>/dev/null || true
    } > "$base/clientes_serie.txt"
}

# Calcula el veredicto de una corrida a partir de su evidencia y lo guarda en veredicto.csv / veredicto.txt.
resumir() {
    local etiqueta=$1 destino=$2 base=$3 id=$4 codigo=${5:-0}
    local crit=("$base"/simulador/criticas_*.csv) res=("$base"/simulador/resumen_*.csv)
    local ok=CONFIRMADO col=4 emitidas="" confirmadas="" sin_conf="" invalidas="" reint="" acept="" distintas="" dup="" lect="" faltantes=""
    local validez=VALIDA cumple=NO_CUMPLE_E2 motivo=""
    if [[ "$destino" == monolito ]]; then ok=ACEPTADO; col=3; fi   # monolito: sin id_mensaje, se cuentan filas
    if [[ -f "${crit[0]}" ]]; then
        # INVALIDA = nunca enviada: no cuenta como emitida.
        read -r emitidas confirmadas sin_conf invalidas < <(awk -F, -v ok="$ok" '{sub(/\r$/,"")} NR==1{for(i=1;i<=NF;i++) if($i=="resultado") k=i; next} NF>0{ if (k && $k=="INVALIDA") inv++; else { e++; if (k && $k==ok) c++; else s++ } } END{print e+0, c+0, s+0, inv+0}' "${crit[0]}")
        # Registradas: id_mensaje distintos de los codigos inyectados (columna $col de conteo_bd_criticas.csv).
        if [[ -s "$base/conteo_bd_criticas.csv" ]]; then
            distintas=$(awk -F, -v c="$col" -v id="$id" '{sub(/\r$/,"")} FNR==1{next} FILENAME==ARGV[1]{cod[$6]=1; next} ($1==id && $2 in cod){n+=$c} END{print n+0}' "${crit[0]}" "$base/conteo_bd_criticas.csv")
        fi
    fi
    if [[ -f "${res[0]}" ]]; then reint=$(columna "${res[0]}" criticas_reintentos); acept=$(columna "${res[0]}" aceptados); fi
    if [[ -f "$base/conteo_bd_duplicados.csv" ]]; then dup=$(awk 'NR>1 && NF>0{n++} END{print n+0}' "$base/conteo_bd_duplicados.csv"); fi
    lect=$(columna "$base/conteo_bd.csv" lecturas)
    if [[ "$emitidas" =~ ^[0-9]+$ && "$distintas" =~ ^[0-9]+$ ]]; then faltantes=$(( emitidas - distintas )); fi
    # Validez del experimento (no del sistema).
    if (( codigo != 0 )); then validez=INVALIDA; motivo+="experimento salida $codigo;"; fi
    if [[ ! -s "$base/conteo_bd_criticas.csv" ]]; then validez=INVALIDA; motivo+="sin conteo_bd_criticas.csv;"; fi
    if [[ ! -f "$base/conteo_bd_duplicados.csv" ]]; then validez=INVALIDA; motivo+="sin conteo_bd_duplicados.csv;"; fi
    if awk "BEGIN{exit !($CORTE_SEG > 0)}"; then motivo+="latencia_restablecimiento_no_evaluada;"; fi
    if [[ -e "$base/FALLIDA.txt" ]]; then validez=INVALIDA; motivo+="FALLIDA.txt;"; fi
    if [[ ! -s "$base/conteo_bd.csv" ]]; then validez=INVALIDA; motivo+="sin conteo_bd.csv;"; fi
    if ! [[ "$emitidas" =~ ^[0-9]+$ ]] || (( emitidas == 0 )); then validez=INVALIDA; motivo+="sin criticas emitidas;"; fi
    # Cumplimiento del Escenario 2: 100 % registradas y 0 duplicados (el monolito cuenta filas, ver protocolo).
    if [[ "$validez" == VALIDA && "$faltantes" == 0 && "$dup" == 0 ]]; then
        cumple=CUMPLE_E2
    elif [[ "$validez" == VALIDA ]]; then
        motivo+="faltantes=${faltantes:-?} duplicados=${dup:-?};"
    fi
    local fila="$etiqueta,$destino,$id,$emitidas,$confirmadas,$sin_conf,$invalidas,$reint,$distintas,$dup,$faltantes,$acept,$lect,$validez,$cumple,$motivo"
    printf '%s\n%s\n' "$CABECERA" "$fila" > "$base/veredicto.csv"
    { echo "$cumple"; echo "$validez"; } > "$base/veredicto.txt"
    [[ -s "$GLOBAL" ]] || printf '%s\n' "$CABECERA" > "$GLOBAL"
    printf '%s\n' "$fila" >> "$GLOBAL"
    echo "VEREDICTO $etiqueta: $validez / $cumple $motivo"
    [[ "$validez" == VALIDA ]]
}

ejecutar() {
    local destino=$1 par=$2 etiqueta base id extras
    etiqueta="$SERIE-p$par-$destino"
    base="$BASE_EXP/$etiqueta/$destino/r1"
    id="$etiqueta-$destino-r1"
    if (( ! SECO )) && [[ -e "$BASE_EXP/$etiqueta" ]]; then
        echo "ERROR: ya existe $BASE_EXP/$etiqueta; use otra SERIE (FECHA=...)" >&2; return 1
    fi
    echo "INICIO $(date -Is) $etiqueta ($destino, par $par): perdida=$PERDIDA ack=$PERDER_ACK corte=${CORTE_SEG}s desde ${CORTE_INICIO_SEG}s"
    mapfile -t extras < <(parametros_simulador)
    # limpiar_bd.sh antes de cada corrida (AMI_LIMPIAR_CONFIRMA va solo en esa linea, nunca exportada).
    local codigo=0
    if (( SECO )); then
        correr bash scripts/experimento_ingesta.sh --destino "$destino" --modo jdbc --etiqueta "$etiqueta" \
        --repeticiones 1 --trabajadores 1 --operadores 30 --sonda 780 --drenar 120 --al-fallar abortar \
        --antes-de-cada-rep 'AMI_LIMPIAR_CONFIRMA=smartgrid bash scripts/limpiar_bd.sh' \
        --despues-de-cada-rep "bash scripts/conteo_bd.sh $base/conteo_bd.csv" -- "${extras[@]}"
        echo "FIN (seco) $etiqueta"; return 0
    fi
    bash scripts/experimento_ingesta.sh --destino "$destino" --modo jdbc --etiqueta "$etiqueta"         --repeticiones 1 --trabajadores 1 --operadores 30 --sonda 780 --drenar 120 --al-fallar abortar         --antes-de-cada-rep 'AMI_LIMPIAR_CONFIRMA=smartgrid bash scripts/limpiar_bd.sh'         --despues-de-cada-rep "bash scripts/conteo_bd.sh $base/conteo_bd.csv" -- "${extras[@]}" &
    EXP_PID=$!
    wait "$EXP_PID" || codigo=$?
    EXP_PID=
    registrar_parametros "$etiqueta" "$destino" "$base"
    resumir "$etiqueta" "$destino" "$base" "$id" "$codigo" || { echo "FALLO $etiqueta: corrida no VALIDA"; return 1; }
    echo "FIN $(date -Is) $etiqueta"
}

for par in 1 2 3; do
    if (( par % 2 )); then destinos=(monolito distribuida); else destinos=(distribuida monolito); fi
    for destino in "${destinos[@]}"; do
        ejecutar "$destino" "$par" || { echo SERIE_DETENIDA; exit 1; }
    done
done
echo SERIE_FINALIZADA
