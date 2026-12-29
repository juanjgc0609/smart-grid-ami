#!/usr/bin/env bash
# Escenario A2c (analitica anual con ingesta activa): lanza el lanzador de analitica UNA vez, a SEG segundos del
# inicio del simulador, mientras experimento_ingesta.sh mantiene la ingesta en marcha. Se ejecuta en segundo plano,
# en paralelo con el orquestador, y no crea nada en <carpeta> hasta que el simulador empieza (los orquestadores
# rechazan carpetas existentes). Mide cuando empieza y cuando termina la analitica.
#   bash scripts/lanzar_analitica_en.sh --carpeta <rN> --lanzar-en SEG --trabajadores N [--solo-marcar]
#        [--plazo SEG=1800] [--limite SEG=1500] [-- --Lanzador.Propiedad=valor ...]
# --solo-marcar: caso CONTROL; no lanza nada, solo anota el instante en que se habria lanzado (t_lanzar_ms).
# <rN> relativo se interpreta desde proyecto/src. El id de corrida (etiqueta del lanzador) se deduce de la ruta
# <etiqueta>/<destino>/rN, igual que en experimento_ingesta.sh: <etiqueta>-<destino>-rN.
# Exige AMI_CLAVE en el entorno (salvo con --solo-marcar). La configuracion es <rN>/config/lanzador-analitica.cfg
# (la copia el orquestador). Salida: <rN>/analitica.txt (clave=valor); ultima linea ANALITICA_OK, MARCA_OK o
# "ANALITICA_FALLIDA: motivo". Codigo de salida 0 si OK, 1 si fallo.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/distribuida_comun.sh"
uso() {
    echo 'Uso: bash scripts/lanzar_analitica_en.sh --carpeta <rN> --lanzar-en SEG --trabajadores N [--solo-marcar] [--plazo SEG] [--limite SEG] [-- --Lanzador.Propiedad=valor ...]'
}
CARPETA= LANZAR_EN= TRABAJADORES= SOLO_MARCAR=false PLAZO=1800 LIMITE=1500
while (( $# )); do
    case "$1" in
        --help|-h) uso; exit 0;;
        --) shift; break;;
        --solo-marcar) SOLO_MARCAR=true; shift;;
        --carpeta|--lanzar-en|--trabajadores|--plazo|--limite)
            (( $# >= 2 )) || { error "Falta valor para $1"; exit 1; }
            case "$1" in
                --carpeta) CARPETA=${2%/};; --lanzar-en) LANZAR_EN=$2;; --trabajadores) TRABAJADORES=$2;;
                --plazo) PLAZO=$2;; --limite) LIMITE=$2;;
            esac; shift 2;;
        *) error "Opcion desconocida: $1"; uso; exit 1;;
    esac
done
[[ -n "$CARPETA" ]] || { uso; exit 1; }
[[ "$LANZAR_EN" =~ ^[0-9]+(\.[0-9]+)?$ ]] || { error '--lanzar-en requiere segundos'; exit 1; }
natural "$TRABAJADORES" || { error '--trabajadores requiere un entero positivo'; exit 1; }
natural "$PLAZO" || { error '--plazo requiere segundos enteros positivos'; exit 1; }
natural "$LIMITE" || { error '--limite requiere segundos enteros positivos'; exit 1; }
TRABAJADORES=$((10#$TRABAJADORES)); PLAZO=$((10#$PLAZO)); LIMITE=$((10#$LIMITE))
# Los extras no pueden cambiar la identidad, las rutas ni las credenciales (mismas reglas que experimento_analitica.sh).
EXTRAS=("$@")
for arg in ${EXTRAS[@]+"${EXTRAS[@]}"}; do
    [[ "$arg" == --*=* ]] || { error 'Cada propiedad debe tener forma --Nombre=valor'; exit 1; }
    case "$arg" in
        --Lanzador.Trabajadores=*|--Lanzador.Etiqueta=*|--Lanzador.EscribirCsv=*|--Ami.ResultadosCarpeta=*|--Ice.Config=*|--*Clave=*|--*Password=*|--*password=*)
            error 'Propiedad reservada o credencial en argumentos'; exit 1;;
    esac
done
if ! "$SOLO_MARCAR"; then
    [[ -n "${AMI_CLAVE:-}" ]] || { error 'Exporte AMI_CLAVE; nunca pase la clave en argumentos'; exit 1; }
fi
BIN=cliente-operador/build/install/cliente-operador/bin/lanzador-analitica

ahora_ms() { date +%s%3N; }
registrar() { printf '%s\n' "$*" >> "$CARPETA/analitica.txt"; }
LANZ_PID=
# Detiene al lanzador: TERM y, a los 10 s, KILL.
parar_lanzador() {
    [[ -n "$LANZ_PID" ]] || return 0
    local inicio=$SECONDS
    if vivo "$LANZ_PID"; then kill "$LANZ_PID" 2>/dev/null || true; fi
    while vivo "$LANZ_PID" && (( SECONDS - inicio < 10 )); do sleep 0.2; done
    if vivo "$LANZ_PID"; then kill -KILL "$LANZ_PID" 2>/dev/null || true; fi
    wait "$LANZ_PID" 2>/dev/null || true
    LANZ_PID=
}
fallar_analitica() { parar_lanzador; registrar "ANALITICA_FALLIDA: $*"; error "ANALITICA_FALLIDA: $*"; exit 1; }
SLEEP_PID=
interrumpir() { trap '' INT TERM; [[ -z "$SLEEP_PID" ]] || kill "$SLEEP_PID" 2>/dev/null || true; parar_lanzador; exit 143; }
trap interrumpir INT TERM
# El experimento sigue en marcha mientras exista el directorio de bloqueo de los orquestadores.
activo() { [[ -d "$RUNTIME/.experimento" && ! -f "$CARPETA/FALLIDA.txt" ]]; }
# El simulador ya termino cuando aparece su resumen.
simulador_termino() {
    shopt -s nullglob
    local r=("$CARPETA"/simulador/resumen_*.csv)
    (( ${#r[@]} > 0 ))
}

# 1) Sincronizacion: primera linea no vacia de <rN>/simulador.log (el simulador ya cargo el indice y emite).
inicio=$SECONDS
while :; do
    [[ -s "$CARPETA/simulador.log" ]] && grep -q '[^[:space:]]' "$CARPETA/simulador.log" && break
    (( SECONDS - inicio < PLAZO )) || { error "No aparecio $CARPETA/simulador.log en ${PLAZO}s"; exit 1; }
    sleep 0.2
done
T_SYNC=$(ahora_ms)
: > "$CARPETA/analitica.txt"
registrar "carpeta=$CARPETA"
registrar "trabajadores=$TRABAJADORES"
registrar "lanzar_en_s=$LANZAR_EN"
registrar "t_sync_ms=$T_SYNC"

# 2) Esperar el instante y comprobar que la corrida sigue viva.
sleep "$LANZAR_EN" & SLEEP_PID=$!   # en segundo plano + wait: el trap actua enseguida
wait "$SLEEP_PID"; SLEEP_PID=
T_LANZAR=$(ahora_ms)
if simulador_termino; then fallar_analitica 'el simulador ya habia terminado al llegar el instante de lanzar'; fi
activo || fallar_analitica 'el experimento ya no esta activo (FALLIDA.txt o sin bloqueo) al llegar el instante'
registrar "t_lanzar_ms=$T_LANZAR"

# 3) Control: solo se marca el instante.
if "$SOLO_MARCAR"; then
    registrar 'MARCA_OK'
    echo "MARCA_OK (control: t_lanzar_ms=$T_LANZAR)"
    exit 0
fi

# 4) Lanzar la analitica en segundo plano (misma orden que experimento_analitica.sh) y vigilarla cada 0,2 s.
[[ -x "$BIN" ]] || fallar_analitica "falta $BIN; ejecute ./gradlew installDist"
[[ -f "$CARPETA/config/lanzador-analitica.cfg" ]] || fallar_analitica "falta $CARPETA/config/lanzador-analitica.cfg"
D_DESTINO=$(basename "$(dirname "$CARPETA")"); D_ETIQUETA=$(basename "$(dirname "$(dirname "$CARPETA")")")
ID="$D_ETIQUETA-$D_DESTINO-$(basename "$CARPETA")"
mkdir -p "$CARPETA/analitica"
CLIENTE=("$BIN" "$CARPETA/config/lanzador-analitica.cfg" --Lanzador.MesDesde=1 --Lanzador.MesHasta=12 --Lanzador.Transformadores= \
    ${EXTRAS[@]+"${EXTRAS[@]}"} "--Lanzador.Trabajadores=$TRABAJADORES" "--Lanzador.Etiqueta=$ID" --Lanzador.EscribirCsv=1 \
    "--Ami.ResultadosCarpeta=$CARPETA/analitica")
{ printf 'comando_lanzador='; printf '%q ' "${CLIENTE[@]}"; printf '\n'; } >> "$CARPETA/analitica.txt"
"${CLIENTE[@]}" > "$CARPETA/lanzador.log" 2>&1 &
LANZ_PID=$!
T_FIN= T_SIM_FIN= CODIGO=0
inicio=$SECONDS
while :; do
    if ! vivo "$LANZ_PID"; then
        T_FIN=$(ahora_ms)
        wait "$LANZ_PID" || CODIGO=$?
        LANZ_PID=
        break
    fi
    if [[ -z "$T_SIM_FIN" ]] && simulador_termino; then T_SIM_FIN=$(ahora_ms); fi
    activo || fallar_analitica 'el experimento dejo de estar activo mientras corria la analitica'
    (( SECONDS - inicio < LIMITE )) || fallar_analitica "el lanzador excedio el limite de ${LIMITE}s y se detuvo"
    sleep 0.2
done
if [[ -z "$T_SIM_FIN" ]] && simulador_termino; then T_SIM_FIN=$(ahora_ms); fi
registrar "t_fin_ms=$T_FIN"
registrar "t_sim_fin_ms=$T_SIM_FIN"
registrar "codigo_lanzador=$CODIGO"
(( CODIGO == 0 )) || fallar_analitica "el lanzador termino con codigo $CODIGO (vea lanzador.log)"
if [[ -n "$T_SIM_FIN" ]] && (( T_FIN > T_SIM_FIN )); then
    fallar_analitica 'tardia: la analitica termino despues que el simulador'
fi
registrar 'ANALITICA_OK'
echo "ANALITICA_OK (t_lanzar_ms=$T_LANZAR t_fin_ms=$T_FIN)"
