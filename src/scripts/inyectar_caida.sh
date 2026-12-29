#!/usr/bin/env bash
# Inyector de caidas (Escenarios A1f y A2d): mata UN servicio con kill -9 en un instante medido y, si se pide,
# lo relanza con la misma configuracion y el mismo puerto. Se lanza en paralelo con experimento_ingesta.sh o
# experimento_analitica.sh (en segundo plano, ANTES o justo despues de ellos): espera a que exista la evidencia
# de la corrida en <carpeta> y no crea nada en <carpeta> hasta entonces (los orquestadores rechazan carpetas existentes).
#   bash scripts/inyectar_caida.sh --carpeta <rN> --servicio <nombre> --sincronizar simulador|lanzador|arranque \
#        --matar-en SEG [--relanzar-tras SEG] [--reintento-relanzar SEG] [--plazo-relanzar SEG] --modo jdbc|memoria [--plazo SEG]
# --sincronizar fija el instante cero:
#   simulador = primera linea de <rN>/simulador.log (el simulador ya cargo el indice y empieza a emitir)
#   lanzador  = aparece <rN>/lanzador.log (se crea al lanzar el lanzador de analitica)
#   arranque  = aparece "Arranque completado" en <rN>/orquestacion.log (monolito: "monolito vivo")
# <rN> relativo se interpreta desde proyecto/src. Servicio: cualquiera del despliegue (registro, cola, ingesta,
# procesador-eventos, estado-red, ..., analitica-trabajador-N, monolito). El relanzamiento solo existe para los que
# arranca iniciar_distribuida.sh por nombre y para el monolito (no para analitica-trabajador-N).
# Salida: <rN>/caida.txt (clave=valor), cuya ultima linea es CAIDA_OK o "CAIDA_FALLIDA: motivo".
# Instantes en epoch ms (GNU date); t_escuchando_ms tiene la resolucion del sondeo de arrancar() (0,2 s).
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/distribuida_comun.sh"
uso() {
    echo 'Uso: bash scripts/inyectar_caida.sh --carpeta <rN> --servicio <nombre> --sincronizar simulador|lanzador|arranque --matar-en SEG [--relanzar-tras SEG] [--reintento-relanzar SEG] [--plazo-relanzar SEG] --modo jdbc|memoria [--plazo SEG]'
}
CARPETA= SERVICIO= SINC= MATAR_EN= RELANZAR= MODO= PLAZO=600 REINTENTO=2 PLAZO_RELANZAR=120
while (( $# )); do
    case "$1" in
        --help|-h) uso; exit 0;;
        --carpeta|--servicio|--sincronizar|--matar-en|--relanzar-tras|--modo|--plazo|--reintento-relanzar|--plazo-relanzar)
            (( $# >= 2 )) || { error "Falta valor para $1"; exit 1; }
            case "$1" in
                --carpeta) CARPETA=${2%/};; --servicio) SERVICIO=$2;; --sincronizar) SINC=$2;;
                --matar-en) MATAR_EN=$2;; --relanzar-tras) RELANZAR=$2;; --modo) MODO=$2;; --plazo) PLAZO=$2;;
                --reintento-relanzar) REINTENTO=$2;; --plazo-relanzar) PLAZO_RELANZAR=$2;;
            esac; shift 2;;
        *) error "Opcion desconocida: $1"; uso; exit 1;;
    esac
done
NUM='^[0-9]+(\.[0-9]+)?$'
[[ -n "$CARPETA" && -n "$SERVICIO" ]] || { uso; exit 1; }
[[ "$SINC" == simulador || "$SINC" == lanzador || "$SINC" == arranque ]] || { error '--sincronizar invalido'; exit 1; }
[[ "$MODO" == memoria || "$MODO" == jdbc ]] || { error '--modo invalido'; exit 1; }
[[ "$MATAR_EN" =~ $NUM ]] || { error '--matar-en requiere segundos'; exit 1; }
[[ -z "$RELANZAR" || "$RELANZAR" =~ $NUM ]] || { error '--relanzar-tras requiere segundos'; exit 1; }
natural "$REINTENTO" || { error '--reintento-relanzar requiere segundos enteros positivos'; exit 1; }
natural "$PLAZO_RELANZAR" || { error '--plazo-relanzar requiere segundos enteros positivos'; exit 1; }
natural "$PLAZO" || { error '--plazo requiere segundos enteros positivos'; exit 1; }
[[ "$SERVICIO" =~ ^[a-z0-9-]+$ ]] || { error 'Nombre de servicio invalido'; exit 1; }
if [[ -n "$RELANZAR" && "$SERVICIO" == analitica-trabajador-* ]]; then
    error 'El relanzamiento de un trabajador suelto no esta soportado'; exit 1
fi
if [[ -n "$RELANZAR" && "$SERVICIO" != monolito ]]; then
    adaptador "$SERVICIO" >/dev/null || exit 1
fi

ahora_ms() { date +%s%3N; }
# 0 si hay algo escuchando en el puerto (conexion local TCP con /dev/tcp de bash).
puerto_ocupado() { bash -c "exec 3<>/dev/tcp/127.0.0.1/$1" 2>/dev/null; }
# Comprueba que el PID es un java (Linux: /proc/<pid>/comm; Git Bash: cmdline).
es_java() {
    local p=$1 texto=
    if [[ -r "/proc/$p/comm" ]]; then texto=$(< "/proc/$p/comm"); fi
    if [[ "$texto" != *java* && -r "/proc/$p/cmdline" ]]; then texto=$(tr '\0' ' ' < "/proc/$p/cmdline" 2>/dev/null || true); fi
    [[ "$texto" == *java* ]]
}
# Ya termino lo que se estaba midiendo (resumen del simulador o CSV del lanzador)?
terminado() {
    shopt -s nullglob
    local r=("$CARPETA"/simulador/resumen_*.csv)
    case "$SINC" in
        simulador) (( ${#r[@]} > 0 ));;
        lanzador) [[ -s "$CARPETA/analitica/lanzador_analitica.csv" ]];;
        *) return 1;;
    esac
}
registrar() { printf '%s\n' "$*" >> "$CARPETA/caida.txt"; }
fallar_caida() { registrar "CAIDA_FALLIDA: $*"; error "CAIDA_FALLIDA: $*"; exit 1; }
# El experimento sigue en marcha mientras exista el directorio de bloqueo de los orquestadores.
activo() { [[ -d "$RUNTIME/.experimento" && ! -f "$CARPETA/FALLIDA.txt" ]]; }

# 1) Esperar el instante cero (sondeo 0,2 s con plazo).
inicio=$SECONDS
patron='Arranque completado'; [[ "$SERVICIO" != monolito ]] || patron='monolito vivo'
while :; do
    case "$SINC" in
        simulador) [[ -s "$CARPETA/simulador.log" ]] && break;;
        lanzador) [[ -e "$CARPETA/lanzador.log" ]] && break;;
        arranque) [[ -f "$CARPETA/orquestacion.log" ]] && grep -q "$patron" "$CARPETA/orquestacion.log" && break;;
    esac
    (( SECONDS - inicio < PLAZO )) || { error "No se alcanzo la sincronizacion '$SINC' en ${PLAZO}s ($CARPETA)"; exit 1; }
    sleep 0.2
done
T_SYNC=$(ahora_ms)
: > "$CARPETA/caida.txt"
registrar "carpeta=$CARPETA"
registrar "servicio=$SERVICIO"
registrar "modo=$MODO"
registrar "sincronizar=$SINC"
registrar "matar_en_s=$MATAR_EN"
registrar "relanzar_tras_s=${RELANZAR:-(no)}"
registrar "t_sync_ms=$T_SYNC"

# 2) Esperar el instante de la caida y comprobar que todo sigue en pie.
sleep "$MATAR_EN"
if terminado; then
    registrar 'CAIDA_TARDIA=1'
    fallar_caida 'CAIDA_TARDIA: el simulador/lanzador ya habia terminado al llegar el instante'
fi
activo || fallar_caida 'el experimento ya no esta activo (FALLIDA.txt o sin bloqueo) al llegar el instante'
[[ -f "$RUNTIME/$SERVICIO.pid" && -f "$RUNTIME/$SERVICIO.puerto" ]] || fallar_caida "no hay $SERVICIO.pid/.puerto en $RUNTIME"
read -r PID < "$RUNTIME/$SERVICIO.pid" || true
read -r PUERTO < "$RUNTIME/$SERVICIO.puerto" || true
vivo "${PID:-}" || fallar_caida "el PID ${PID:-?} de $SERVICIO no esta vivo antes de la caida"
es_java "$PID" || fallar_caida "el PID $PID de $SERVICIO no es un proceso java"
# Maquina compartida: solo se mata un proceso propio. Su linea de comandos debe nombrar este repo ($SRC, tambien en
# forma C:/... de Git Bash) o la config de la corrida, y su .pid debe ser posterior al bloqueo del experimento.
# Si /proc/<pid>/cmdline no existe se omite solo la comprobacion de la linea de comandos.
# es_de_este_despliegue PID: 0 si su linea de comandos nombra este repo o la config de la corrida (o si no hay /proc).
es_de_este_despliegue() {
    [[ -r "/proc/$1/cmdline" ]] || return 0
    local linea src_mixto=$SRC
    linea=$(tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null || true)
    if command -v cygpath >/dev/null 2>&1; then src_mixto=$(cygpath -m "$SRC"); fi
    [[ "$linea" == *"$SRC"* || "$linea" == *"$src_mixto"* || "$linea" == *"$CARPETA/config"* ]]
}
if [[ -r "/proc/$PID/cmdline" ]]; then
    es_de_este_despliegue "$PID" \
        || fallar_caida "el PID $PID no es de este despliegue (su linea de comandos no nombra $SRC ni $CARPETA/config); no se mata nada"
fi
[[ "$RUNTIME/$SERVICIO.pid" -nt "$RUNTIME/.experimento" ]] \
    || fallar_caida "$SERVICIO.pid es anterior al bloqueo del experimento (proceso ajeno o resto de otra corrida); no se mata nada"
[[ "$PUERTO" =~ ^[0-9]+$ ]] || fallar_caida "puerto invalido para $SERVICIO: ${PUERTO:-}"

# 3) kill -9, esperar a que muera (<= 10 s) y a que se libere el puerto (<= 10 s).
INICIO_PROC=$(date -r "$RUNTIME/$SERVICIO.pid" +%s)   # el PID se escribe justo al lanzar el proceso
T_KILL=$(ahora_ms)
kill -9 "$PID" 2>/dev/null || true
T_MUERTO=$T_KILL
limite=$SECONDS
while vivo "$PID"; do
    (( SECONDS - limite < 10 )) || fallar_caida "el PID $PID sigue vivo 10 s despues de kill -9"
    # Git Bash: si kill -9 no libero el java.exe, usar el PID de Windows.
    if (( SECONDS - limite >= 2 )) && [[ -r "/proc/$PID/winpid" ]]; then
        taskkill //F //PID "$(< "/proc/$PID/winpid")" >/dev/null 2>&1 || true
    fi
    sleep 0.1
done
T_MUERTO=$(ahora_ms)
limite=$SECONDS
while puerto_ocupado "$PUERTO"; do
    (( SECONDS - limite < 10 )) || fallar_caida "el puerto $PUERTO sigue ocupado 10 s despues de la caida"
    sleep 0.2
done
registrar "pid_antes=$PID"
registrar "puerto=$PUERTO"
registrar "uptime_s=$(( T_KILL / 1000 - INICIO_PROC ))"
registrar "t_kill_ms=$T_KILL"
registrar "t_muerto_ms=$T_MUERTO"
mkdir -p "$CARPETA/logs"
# arrancar() vacia el log al relanzar: se conserva el de antes de la caida.
if [[ -f "$LOGS/$SERVICIO.log" ]]; then
    cp "$LOGS/$SERVICIO.log" "$CARPETA/logs/$SERVICIO.antes-caida.log"
    registrar "log_antes_caida=logs/$SERVICIO.antes-caida.log"
fi

# 4) Sin relanzamiento: terminar.
if [[ -z "$RELANZAR" ]]; then
    registrar 'relanzado=no'
    registrar 'CAIDA_OK'
    echo "CAIDA_OK ($SERVICIO caido, sin relanzar)"
    exit 0
fi

# 5) Relanzar con la misma configuracion y puerto, si la corrida sigue. Si el arranque falla (p. ej. el puerto aun no
# se puede reutilizar tras el kill), se reintenta cada --reintento-relanzar s hasta --plazo-relanzar s desde el primer intento.
sleep "$RELANZAR"
if [[ "$SERVICIO" == monolito ]]; then
    cfg=monolito.cfg; [[ "$MODO" != memoria ]] || cfg=monolito-memoria.cfg
    ORDEN_RELANZAR=(bash "$SRC/scripts/iniciar_monolito.sh" --fondo "$CARPETA/config/$cfg")
else
    ORDEN_RELANZAR=(bash "$SRC/scripts/iniciar_distribuida.sh" "--$MODO" "$SERVICIO")
fi
T_PRIMER=$(ahora_ms)
INICIO_RELANZAR=$SECONDS
INTENTOS=0
MOTIVOS=
: > "$CARPETA/caida_relanzamiento.log"
while :; do
    if terminado; then
        registrar 'CAIDA_TARDIA=1'
        fallar_caida 'CAIDA_TARDIA: el simulador/lanzador termino antes de relanzar'
    fi
    activo || fallar_caida 'el experimento ya no esta activo al relanzar'
    INTENTOS=$(( INTENTOS + 1 ))
    T_RELANZAR=$(ahora_ms)
    echo "== intento $INTENTOS ($T_RELANZAR ms) ==" >> "$CARPETA/caida_relanzamiento.log"
    if AMI_CONFIG_DIR="$CARPETA/config" "${ORDEN_RELANZAR[@]}" >> "$CARPETA/caida_relanzamiento.log" 2>&1; then
        break
    fi
    # Intento fallido: guardar su log (arrancar() lo vacia en el siguiente) y anotar instante y motivo.
    motivo='arranque fallido'
    if [[ -f "$LOGS/$SERVICIO.log" ]]; then
        cp "$LOGS/$SERVICIO.log" "$CARPETA/logs/$SERVICIO.relanzamiento-$INTENTOS.log"
        if grep -q -e 'BindException' -e 'Address already in use' "$LOGS/$SERVICIO.log"; then motivo='BindException (puerto en uso)'; fi
    fi
    registrar "intento_relanzar_${INTENTOS}_ms=$T_RELANZAR motivo=$motivo"
    # Evidencia de quien ocupaba el puerto (p. ej. una conexion saliente que recibio ese puerto local). Sin ss no falla.
    {
        echo "-- sockets con :$PUERTO tras el intento $INTENTOS (ss -tanp) --"
        ss -tanp 2>/dev/null | grep ":$PUERTO " || echo '(ninguno o ss no disponible)'
    } >> "$CARPETA/caida_relanzamiento.log" 2>&1 || true
    OCUPANTE=$(ss -tan 2>/dev/null | grep ":$PUERTO " | head -n 1 | awk '{print $1, $4, $5}' || true)
    registrar "ocupante_intento_${INTENTOS}=${OCUPANTE:-(ninguno o ss no disponible)}"
    MOTIVOS="${MOTIVOS:+$MOTIVOS | }#$INTENTOS $motivo"
    # No dejar un proceso a medias de este intento ni un .pid que apunte a uno vivo (el original ya esta muerto).
    PID_INT=; if [[ -f "$RUNTIME/$SERVICIO.pid" ]]; then read -r PID_INT < "$RUNTIME/$SERVICIO.pid" || true; fi
    if vivo "$PID_INT" && [[ "$PID_INT" != "$PID" ]] && es_java "$PID_INT" && es_de_este_despliegue "$PID_INT"; then
        kill -9 "$PID_INT" 2>/dev/null || true
        espera_muerte=$SECONDS
        while vivo "$PID_INT" && (( SECONDS - espera_muerte < 5 )); do sleep 0.1; done
    fi
    vivo "$PID_INT" || limpiar_pid "$SERVICIO"
    if (( SECONDS - INICIO_RELANZAR + REINTENTO > PLAZO_RELANZAR )); then
        registrar "t_primer_intento_ms=$T_PRIMER"
        registrar "intentos_relanzar=$INTENTOS"
        registrar "motivo_fallos=$MOTIVOS"
        fallar_caida "no arranco el relanzamiento tras $INTENTOS intentos (vea caida_relanzamiento.log)"
    fi
    sleep "$REINTENTO"
done
registrar "t_primer_intento_ms=$T_PRIMER"
registrar "intentos_relanzar=$INTENTOS"
registrar "motivo_fallos=${MOTIVOS:-(ninguno)}"
registrar "t_relanzar_ms=$T_RELANZAR"
T_ESCUCHANDO=$(ahora_ms)
read -r PID_NUEVO < "$RUNTIME/$SERVICIO.pid" || true
registrar "t_escuchando_ms=$T_ESCUCHANDO"
registrar "pid_nuevo=$PID_NUEVO"
registrar "escuchando_menos_kill_ms=$(( T_ESCUCHANDO - T_KILL ))"
[[ "$PID_NUEVO" != "$PID" ]] || fallar_caida 'el PID nuevo coincide con el anterior'
vivo "$PID_NUEVO" || fallar_caida "el servicio relanzado (PID $PID_NUEVO) no esta vivo"
read -r PUERTO_NUEVO < "$RUNTIME/$SERVICIO.puerto" || true
[[ "$PUERTO_NUEVO" == "$PUERTO" ]] || fallar_caida "el puerto cambio: $PUERTO -> $PUERTO_NUEVO"
registrar "puerto_nuevo=$PUERTO_NUEVO"
# La recuperacion del estado (estado-red, monolito) se anuncia en el log nuevo.
RECUPERADO=
if [[ "$SERVICIO" == estado-red || "$SERVICIO" == monolito ]]; then
    limite=$SECONDS
    while (( SECONDS - limite < 5 )); do
        RECUPERADO=$(grep -m1 'estado recuperado' "$LOGS/$SERVICIO.log" 2>/dev/null || true)
        [[ -z "$RECUPERADO" ]] || break
        sleep 0.2
    done
fi
registrar "estado_recuperado=${RECUPERADO:-(no aparece)}"
registrar 'CAIDA_OK'
echo "CAIDA_OK ($SERVICIO relanzado: PID $PID -> $PID_NUEVO, puerto $PUERTO)"
