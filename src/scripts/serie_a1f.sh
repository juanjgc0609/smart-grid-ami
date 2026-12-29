#!/usr/bin/env bash
# Escenario A1f (caida de un servicio durante la ingesta, con relanzamiento), para 205m05. En segundo plano:
#   nohup bash scripts/serie_a1f.sh > resultados/experimentos/serie_a1f_$(date +%Y%m%d).log 2>&1 &
# 3 pares; en cada par se mata, una vez, cada uno de: procesador-eventos, cola, ingesta, estado-red (distribuida)
# y monolito. Orden dentro del par: p1 y p3 en ese orden, p2 al reves (alternado, como en A1).
# Cada corrida es la de factor 30 de serie_a1_media_rafaga.sh (600 s, semilla 42, 30 operadores, drenaje 120 s, misma ventana)
# con inyectar_caida.sh: kill -9 a 120 s del inicio del simulador y relanzamiento 30 s despues (misma config y puerto).
# La sonda usa Cliente.VigilanciaSeg=2 en estado-red y monolito (re-suscripcion de los operadores).
# Tras cada corrida (antes de la limpieza de la siguiente): cronometraje_4a.sh con umbral 5000 ms
# (> 1000 ms de intervalo normal entre lotes = 30000/30 y < 30 s de caida; decision 13 del protocolo),
# cruce_receptores.sh y una fila en <etiqueta>/resumen_a1f.csv (y en resultados/experimentos/<SERIE>_resumen_a1f.csv).
# Se detiene ante la primera corrida fallida. Reanudar con la misma SERIE omite las que ya tienen resumen_a1f.csv.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/distribuida_comun.sh"   # cd a proyecto/src, RUNTIME, vivo()

# ---- Variables (se pueden sobrescribir con el entorno) ----
CONFIG_DIR=${CONFIG_DIR:-$HOME/ami/config-a1f-8000}   # puertos 8000-8150 (bajo el rango efimero de 205m05, ver LEEME); se crea con config_puertos_bajos.sh
DATASET=${DATASET:-$HOME/ami_datos/dataset_anual_completo}
INDICE=${INDICE:-$HOME/ami/indice}
EVENTOS_F30=${EVENTOS_F30:-$HOME/ami/eventos_a1_f30_20261119.csv}   # eventos programados de factor 30 (se reutiliza si existe)
SERIE=${SERIE:-a1f-$(date +%Y%m%d)}
# Encabezado de resumen_a1f.csv (una sola definicion: la usan resumir y la comprobacion del CSV global).
CABECERA='etiqueta,servicio,destino,id_corrida,t_kill_ms,criticas_emitidas,criticas_confirmadas,criticas_reintentos,criticas_registradas_distintas,duplicados,aceptados_simulador,lecturas_bd,lecturas_bd_menos_aceptados,restablecimiento_ms,primera_fila_ms,ts_fin_primer_hueco,escuchando_menos_kill_ms,resuscripciones_sonda,perdidas_sonda,primera_reconexion_ms,primera_reconexion_menos_kill_ms,estado_recuperado,validez,intentos_relanzar,criticas_sin_confirmar,criticas_perdidas,criticas_invalidas'
SERVICIOS=(procesador-eventos cola ingesta estado-red monolito)
MATAR_EN=120
RELANZAR_TRAS=30
UMBRAL_HUECO_MS=5000
GLOBAL="resultados/experimentos/${SERIE}_resumen_a1f.csv"
BASE_EXP=${BASE_EXP:-resultados/experimentos}   # solo lo cambia --solo-resumir
RESUMEN_LOCAL=resumen_a1f.csv
# Ultimo valor de la columna $2 del CSV $1 ("" si falta el archivo).
columna() {
    [[ -s "$1" ]] || return 0
    awk -F, -v c="$2" '{sub(/\r$/,"")} NR==1{for(i=1;i<=NF;i++) if($i==c) k=i; next} NF>0 && k{v=$k} END{print v}' "$1"
}
# Valor de una clave de caida.txt.
clave() { grep -m1 "^$2=" "$1/caida.txt" 2>/dev/null | cut -d= -f2- | tr ',' ';' || true; }

# Escribe la fila de resumen de una corrida.
resumir() {
    local etiqueta=$1 servicio=$2 destino=$3 base=$4 id=$5
    local crit res tkill emitidas confirmadas reint distintas dup acept lect resta fila_hueco prim hueco escuch
    local resus perdidas reconex reconex_menos validez=OK sin_confirmar perdidas_cri invalidas ok=CONFIRMADO col=4
    [[ "$destino" != monolito ]] || { ok=ACEPTADO; col=3; }
    shopt -s nullglob
    crit=("$base"/simulador/criticas_*.csv); res=("$base"/simulador/resumen_*.csv)
    tkill=$(clave "$base" t_kill_ms)
    emitidas=; confirmadas=; sin_confirmar=; invalidas=
    if (( ${#crit[@]} > 0 )); then
        # INVALIDA = nunca enviada: no cuenta como emitida ni como sin confirmar.
        read -r emitidas confirmadas sin_confirmar invalidas < <(awk -F, -v ok="$ok" '{sub(/\r$/,"")} NR==1{for(i=1;i<=NF;i++) if($i=="resultado") k=i; next} NF>0{ if (k && $k=="INVALIDA") inv++; else { e++; if (k && $k==ok) c++; else s++ } } END{print e+0, c+0, s+0, inv+0}' "${crit[0]}")
    fi
    reint=; acept=
    if (( ${#res[@]} > 0 )); then reint=$(columna "${res[0]}" criticas_reintentos); acept=$(columna "${res[0]}" aceptados); fi
    # Registradas: distribuida = id_mensaje distintos (col 4); monolito = filas (col 3), pues sin Reliable Messaging no hay id_mensaje
    # y los duplicados por clave los da conteo_bd_duplicados.csv. Solo cuentan los codigos inyectados (VOLTAGE_SAG lo deriva el procesador).
    distintas=; [[ ! -s "$base/conteo_bd_criticas.csv" || ${#crit[@]} -eq 0 ]] || distintas=$(awk -F, -v c="$col" -v id="$id" '{sub(/\r$/,"")} FNR==1{next} FILENAME==ARGV[1]{cod[$6]=1; next} ($1==id && $2 in cod){n+=$c} END{print n+0}' "${crit[0]}" "$base/conteo_bd_criticas.csv")
    # Perdidas = emitidas validas - registradas. En monolito registradas incluye duplicados: es cota inferior de la perdida (leer con duplicados).
    perdidas_cri=; [[ ! "$emitidas" =~ ^[0-9]+$ || ! "$distintas" =~ ^[0-9]+$ ]] || perdidas_cri=$(( emitidas - distintas ))
    dup=; [[ ! -f "$base/conteo_bd_duplicados.csv" ]] || dup=$(awk 'NR>1 && NF>0{n++} END{print n+0}' "$base/conteo_bd_duplicados.csv")
    lect=$(columna "$base/conteo_bd.csv" lecturas)
    resta=; [[ -z "$lect" || -z "$acept" ]] || resta=$(( lect - acept ))
    prim=$(columna "$base/restablecimiento.csv" primera_fila_ms)
    hueco=$(columna "$base/restablecimiento.csv" restablecimiento_ms)
    fila_hueco=$(columna "$base/restablecimiento.csv" ts_fin_primer_hueco)
    # Persistencia de lecturas sin interrupcion: el cronometraje de lecturas (4a) no aplica a estos casos.
    if [[ "$servicio" == procesador-eventos || "$servicio" == estado-red ]]; then prim=no_aplica; hueco=no_aplica; fila_hueco=no_aplica; fi
    escuch=$(clave "$base" escuchando_menos_kill_ms)
    # Sonda: re-suscripciones por operador y lineas "<epoch_ms> <op> PERDIDA:|RECONEXION: ..." (SondaLatencia.registrar).
    resus=; perdidas=; reconex=; reconex_menos=
    local sonda=("$base"/sonda/resumen_*.txt)
    if (( ${#sonda[@]} > 0 )); then
        resus=$(awk '{ if (match($0, /resuscripciones=[0-9]+/)) n += substr($0, RSTART + 16, RLENGTH - 16) } END{print n+0}' "${sonda[0]}")
        perdidas=$(awk '$1 ~ /^[0-9]+$/ && $3 == "PERDIDA:" {n++} END{print n+0}' "${sonda[0]}")
        reconex=$(awk '$1 ~ /^[0-9]+$/ && $3 == "RECONEXION:" && (m == "" || $1 < m) {m = $1} END{print m}' "${sonda[0]}")
        if [[ -n "$reconex" && -n "$tkill" ]]; then reconex_menos=$(( reconex - tkill )); fi
    fi
    [[ -f "$base/caida.txt" && "$(tail -n 1 "$base/caida.txt")" == CAIDA_OK ]] || validez='caida sin CAIDA_OK'
    [[ ! -e "$base/FALLIDA.txt" ]] || validez='FALLIDA.txt'
    # Mas de un intento de relanzamiento: la caida duro mas de 30 s, que no pase como OK a secas.
    local intentos; intentos=$(clave "$base" intentos_relanzar)
    if [[ "$validez" == OK && "$intentos" =~ ^[0-9]+$ ]] && (( intentos > 1 )); then validez="OK_con_${intentos}_intentos_relanzar"; fi
    local fila="$etiqueta,$servicio,$destino,$id,$tkill,$emitidas,$confirmadas,$reint,$distintas,$dup,$acept,$lect,$resta,$hueco,$prim,$fila_hueco,$escuch,$resus,$perdidas,$reconex,$reconex_menos,$(clave "$base" estado_recuperado),$validez,$(clave "$base" intentos_relanzar),$sin_confirmar,$perdidas_cri,$invalidas"
    printf '%s\n%s\n' "$CABECERA" "$fila" > "$BASE_EXP/$etiqueta/$RESUMEN_LOCAL"
    [[ -s "$GLOBAL" ]] || printf '%s\n' "$CABECERA" > "$GLOBAL"
    printf '%s\n' "$fila" >> "$GLOBAL"
    echo "$fila"
}

# --solo-resumir: recalcula los resumenes de carpetas ya existentes (SERIE en el entorno). No lanza nada ni comprueba puertos,
# PIDs ni credenciales; escribe *_v2.csv y no toca los originales. BASE_EXP (opcional) cambia la carpeta donde buscar.
if [[ "${1:-}" == --solo-resumir ]]; then
    GLOBAL="$BASE_EXP/${SERIE}_resumen_a1f_v2.csv"; RESUMEN_LOCAL=resumen_a1f_v2.csv
    printf '%s
' "$CABECERA" > "$GLOBAL"
    for par in 1 2 3; do
        for servicio in "${SERVICIOS[@]}"; do
            etiqueta="$SERIE-p$par-$servicio"; destino=distribuida; [[ "$servicio" != monolito ]] || destino=monolito
            [[ -d "$BASE_EXP/$etiqueta/$destino/r1" ]] || continue
            resumir "$etiqueta" "$servicio" "$destino" "$BASE_EXP/$etiqueta/$destino/r1" "$etiqueta-$destino-r1" > /dev/null
        done
    done
    echo "Escrito $GLOBAL"; exit 0
fi

export AMI_BD_URL=${AMI_BD_URL:-jdbc:postgresql://localhost:5544/smartgrid}
export AMI_BD_USUARIO=${AMI_BD_USUARIO:-ami}
if [[ -z "${AMI_BD_CLAVE:-}" ]]; then AMI_BD_CLAVE="$(cat "$HOME/pg_ami/credencial.txt")"; fi
export AMI_BD_CLAVE
export AMI_CONFIG_DIR="$CONFIG_DIR"

[[ -f "$CONFIG_DIR/registro.cfg" ]] || { error "Falta la configuracion en $CONFIG_DIR"; exit 1; }
# Guarda: ningun puerto de servicio puede caer en el rango efimero (el sistema lo da a conexiones salientes y bloquearia el
# bind al relanzar). RANGO_EFIMERO="min max" permite probarlo sin /proc.
RANGO=${RANGO_EFIMERO:-}
if [[ -z "$RANGO" && -r /proc/sys/net/ipv4/ip_local_port_range ]]; then RANGO=$(< /proc/sys/net/ipv4/ip_local_port_range); fi
if [[ -z "$RANGO" ]]; then
    echo "AVISO: no se pudo leer ip_local_port_range; no se comprueba el rango efimero"
else
    read -r EF_MIN EF_MAX <<< "$RANGO"
    for cfg in "$CONFIG_DIR"/*.cfg; do
        for p in $(grep -v '^[[:space:]]*#' "$cfg" | grep -oE -e '-p[[:space:]]+[0-9]+' | grep -oE '[0-9]+' || true); do
            if (( 10#$p >= EF_MIN && 10#$p <= EF_MAX )); then
                error "Puerto $p en $cfg cae en el rango efimero $EF_MIN-$EF_MAX; use config_puertos_bajos.sh (ver LEEME)"; exit 1
            fi
        done
    done
fi
# Puertos de escucha (*.Endpoints) libres antes de empezar; sin ss se avisa y se sigue.
if command -v ss >/dev/null 2>&1; then
    LISTEN_ACTUAL=$(ss -ltn 2>/dev/null || true)   # una sola captura: evita SIGPIPE de "ss | grep -q" bajo pipefail
    for cfg in "$CONFIG_DIR"/*.cfg; do
        for p in $(grep -E '^[A-Za-z]+\.Endpoints=' "$cfg" | grep -oE -e '-p[[:space:]]+[0-9]+' | grep -oE '[0-9]+' || true); do
            if grep -qE ":$p[[:space:]]" <<< "$LISTEN_ACTUAL"; then error "El puerto $p ($cfg) ya esta ocupado; no se lanza nada"; exit 1; fi
        done
    done
else
    echo 'AVISO: no hay ss; no se comprueba que los puertos de escucha esten libres'
fi
# Un CSV global con otro encabezado mezclaria columnas.
if [[ -s "resultados/experimentos/${SERIE}_resumen_a1f.csv" && "$(head -n 1 "resultados/experimentos/${SERIE}_resumen_a1f.csv" | tr -d '\r')" != "$CABECERA" ]]; then
    error "resultados/experimentos/${SERIE}_resumen_a1f.csv tiene otro encabezado; use otra SERIE"; exit 1
fi
[[ ! -d "$RUNTIME/.experimento" ]] || { error 'Ya hay un experimento en curso'; exit 1; }
shopt -s nullglob
for archivo in "$RUNTIME"/*.pid; do
    pid=; read -r pid < "$archivo" || true
    ! vivo "$pid" || { error "Hay un proceso administrado vivo: $archivo"; exit 1; }
done
if [[ ! -e "$EVENTOS_F30" ]]; then
    bash scripts/generar_eventos_programados.sh --dataset "$DATASET" --por-zona 25 --factor 30 --salida "$EVENTOS_F30"
fi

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

ejecutar() {
    local servicio=$1 par=$2 destino=distribuida vig=0 etiqueta base id codigo=0
    [[ "$servicio" != monolito ]] || destino=monolito
    [[ "$servicio" != estado-red && "$servicio" != monolito ]] || vig=2
    etiqueta="$SERIE-p$par-$servicio"
    base="resultados/experimentos/$etiqueta/$destino/r1"
    id="$etiqueta-$destino-r1"
    if [[ -s "resultados/experimentos/$etiqueta/resumen_a1f.csv" ]]; then echo "OMITIDO $etiqueta (ya tiene resumen)"; return 0; fi
    [[ ! -e "resultados/experimentos/$etiqueta" ]] || { echo "ERROR: carpeta existe (resultados/experimentos/$etiqueta): use otra SERIE"; return 1; }
    echo "INICIO $(date -Is) $etiqueta $servicio"
    bash scripts/inyectar_caida.sh --carpeta "$base" --servicio "$servicio" --sincronizar simulador \
        --matar-en "$MATAR_EN" --relanzar-tras "$RELANZAR_TRAS" --modo jdbc --plazo 1800 &
    INY_PID=$!
    bash scripts/experimento_ingesta.sh --destino "$destino" --modo jdbc --etiqueta "$etiqueta" \
        --repeticiones 1 --trabajadores 1 --operadores 30 --sonda 780 --sonda-vigilancia "$vig" --drenar 120 --al-fallar abortar \
        --antes-de-cada-rep 'AMI_LIMPIAR_CONFIRMA=smartgrid bash scripts/limpiar_bd.sh' \
        --despues-de-cada-rep "bash scripts/conteo_bd.sh $base/conteo_bd.csv" -- \
        --Simulador.Modo=replay --Simulador.Semilla=42 --Simulador.Factor=30 \
        --Simulador.DuracionSeg=600 --Simulador.Desde=2025-01-31 --Simulador.Hasta=2025-02-02 \
        --Simulador.Transformadores=todos --Simulador.Terminal=false --Simulador.TerminalesCampo=2 \
        --Simulador.TerminalCadenciaTicks=10 --Simulador.ProbCritico=0.0 --Simulador.EventosProgramados="$EVENTOS_F30" \
        --Dataset.Carpeta="$DATASET" --Indice.Carpeta="$INDICE" \
        --Fallos.Perdida=0.0 --Fallos.PerderAck=0.0 --Fallos.CorteInicioSeg=0 --Fallos.CorteSeg=0 &
    EXP_PID=$!
    wait "$EXP_PID" || codigo=$?
    EXP_PID=
    if (( codigo != 0 )) && kill -0 "$INY_PID" 2>/dev/null; then kill "$INY_PID" 2>/dev/null || true; fi
    wait "$INY_PID" || echo "ADVERTENCIA: el inyector termino con error (vea $base/caida.txt)"
    INY_PID=
    if (( codigo != 0 )) || [[ -e "$base/FALLIDA.txt" || ! -s "$base/conteo_bd.csv" ]]; then
        echo "FALLO $(date -Is) $etiqueta (salida $codigo): evidencia ausente o corrida fallida"; return 1
    fi
    [[ "$(tail -n 1 "$base/caida.txt" 2>/dev/null)" == CAIDA_OK ]] || { echo "FALLO $etiqueta: $(tail -n 1 "$base/caida.txt" 2>/dev/null)"; return 1; }
    # Con la base aun intacta (la limpieza ocurre al inicio de la siguiente corrida).
    local tkill; tkill=$(clave "$base" t_kill_ms)
    bash scripts/cronometraje_4a.sh "$id" "$tkill" "$base/restablecimiento.csv" "$UMBRAL_HUECO_MS" > "$base/restablecimiento.log" 2>&1 \
        || echo "ADVERTENCIA: fallo cronometraje_4a.sh (vea $base/restablecimiento.log)"
    bash scripts/cruce_receptores.sh --dataset "$DATASET" --inyecciones "$base/simulador/inyecciones_$id.csv" \
        --latencias "$base/sonda/latencias_$id.csv" --resumen "$base/sonda/resumen_$id.txt" \
        --salida "$base/cruce_receptores.csv" > "$base/cruce_receptores.log" 2>&1 \
        || echo "ADVERTENCIA: fallo cruce_receptores.sh (vea $base/cruce_receptores.log)"
    resumir "$etiqueta" "$servicio" "$destino" "$base" "$id"
    echo "FIN $(date -Is) $etiqueta"
}

echo "PID $$ ; serie $SERIE ; config $CONFIG_DIR ; eventos $EVENTOS_F30"
for par in 1 2 3; do
    orden=("${SERVICIOS[@]}")
    if (( par == 2 )); then
        orden=()
        for (( i=${#SERVICIOS[@]}-1; i>=0; i-- )); do orden+=("${SERVICIOS[i]}"); done
    fi
    for servicio in "${orden[@]}"; do
        ejecutar "$servicio" "$par" || { echo SERIE_DETENIDA; exit 1; }
    done
done
echo SERIE_FINALIZADA
