#!/usr/bin/env bash
# Funciones compartidas. Se carga con source; no inicia servicios por si sola.
SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$SRC"
RUNTIME="$SRC/resultados/pids"
LOGS="$SRC/resultados/logs"
ORDEN=(registro repositorio cola estado-red analitica-maestro acceso procesador-eventos ingesta analitica-trabajador)

error() { echo "ERROR: $*" >&2; }
natural() { [[ "$1" =~ ^[0-9]+$ && ${#1} -le 5 ]] && (( 10#$1 > 0 )); }
vivo() { [[ "$1" =~ ^[0-9]+$ ]] && kill -0 "$1" 2>/dev/null; }

adaptador() {
    case "$1" in
        registro) echo Registro;; repositorio) echo Repositorio;; cola) echo Cola;;
        ingesta) echo Ingesta;; procesador-eventos) echo Procesador;;
        estado-red) echo EstadoRed;; acceso) echo Acceso;;
        analitica-maestro) echo Maestro;; analitica-trabajador) echo Trabajador;;
        monolito) echo Monolito;; *) error "Servicio desconocido: $1"; return 1;;
    esac
}

# Lee el endpoint del cfg, sin ejecutar su contenido como codigo bash.
endpoint_cfg() {
    local linea clave valor
    ENDPOINT=""
    while IFS= read -r linea || [[ -n "$linea" ]]; do
        linea=${linea%$'\r'}
        clave=${linea%%=*}; valor=${linea#*=}
        if [[ "$clave" == "$2.Endpoints" ]]; then ENDPOINT=$valor; fi
    done < "$1"
    [[ "$ENDPOINT" =~ -p[[:space:]]+([0-9]+) ]] || { error "Falta puerto en $1 ($2.Endpoints)"; return 1; }
    PUERTO=${BASH_REMATCH[1]}
    CAMPO_PUERTO=${BASH_REMATCH[0]}
    (( 10#$PUERTO >= 1 && 10#$PUERTO <= 65535 )) || { error "Puerto invalido en $1"; return 1; }
}

# El directorio evita dos operaciones simultaneas sobre los PID.
bloquear() {
    mkdir -p "$RUNTIME" "$LOGS"
    mkdir "$RUNTIME/.operacion" 2>/dev/null || {
        error "Otra operacion esta en curso. Si fue interrumpida, revise los procesos antes de retirar $RUNTIME/.operacion"; return 1;
    }
    trap 'rmdir "$RUNTIME/.operacion"' EXIT
}

limpiar_pid() {
    local nombre=$1 alimentador=""
    if [[ -f "$RUNTIME/$nombre.entrada.pid" ]]; then
        read -r alimentador < "$RUNTIME/$nombre.entrada.pid" || true
        if vivo "$alimentador"; then kill "$alimentador" 2>/dev/null || true; fi
    fi
    rm -f "$RUNTIME/$nombre.pid" "$RUNTIME/$nombre.puerto" \
        "$RUNTIME/$nombre.entrada.pid" "$RUNTIME/$nombre.entrada"
}

arrancar() {
    local nombre=$1 bin=$2 cfg=$3 puerto=$4 pid="" alimentador inicio
    shift 4
    if [[ -f "$RUNTIME/$nombre.pid" ]]; then
        read -r pid < "$RUNTIME/$nombre.pid" || true
        if vivo "$pid"; then error "$nombre ya esta vivo (PID $pid); detengalo antes de reiniciar"; return 1; fi
        limpiar_pid "$nombre"
    fi
    [[ -x "$bin" ]] || { error "Falta $bin; ejecute ./gradlew installDist"; return 1; }
    [[ -f "$cfg" ]] || { error "No existe $cfg"; return 1; }
    : > "$RUNTIME/$nombre.entrada"
    : > "$LOGS/$nombre.log"
    # Un archivo seguido por tail funciona tambien en Git Bash, sin FIFO ni terminal.
    # nohup evita que cerrar la consola mate al servicio. El lanzador hace exec java.
    exec 3< <(trap "" INT; exec nohup tail -n +1 -f -s 0.2 "$RUNTIME/$nombre.entrada" 2>/dev/null)
    alimentador=$!
    printf '%s\n' "$alimentador" > "$RUNTIME/$nombre.entrada.pid"
    nohup "$bin" "$cfg" "$@" <&3 >"$LOGS/$nombre.log" 2>&1 &
    pid=$!
    exec 3<&-
    printf '%s\n' "$pid" > "$RUNTIME/$nombre.pid"
    printf '%s\n' "$puerto" > "$RUNTIME/$nombre.puerto"
    inicio=$SECONDS
    while (( SECONDS - inicio < ESPERA )); do
        if ! vivo "$pid"; then
            error "$nombre termino durante el arranque; revise $LOGS/$nombre.log"
            limpiar_pid "$nombre"
            return 1
        fi
        # ArranqueServicio imprime esto despues de activar y anunciar el adaptador.
        if [[ "$(<"$LOGS/$nombre.log")" == *" escuchando en "* ]]; then
            echo "$nombre vivo: PID $pid, puerto $puerto"
            return 0
        fi
        sleep 0.2
    done
    error "$nombre no confirmo el arranque en ${ESPERA}s; revise $LOGS/$nombre.log"
    # Conservar el PID permite detener tambien un arranque que quedo bloqueado.
    return 1
}

detener() {
    local nombre=$1 pid="" inicio
    [[ -f "$RUNTIME/$nombre.pid" ]] || return 0
    read -r pid < "$RUNTIME/$nombre.pid" || true
    if vivo "$pid"; then
        [[ -f "$RUNTIME/$nombre.entrada" ]] || { error "Falta entrada de $nombre; se conserva PID $pid"; return 1; }
        printf 'salir\n' >> "$RUNTIME/$nombre.entrada"
        inicio=$SECONDS
        while vivo "$pid"; do
            if (( SECONDS - inicio >= ESPERA )); then
                error "$nombre sigue vivo tras ${ESPERA}s (PID $pid). Se conservan sus archivos; revise el log y reintente."
                return 1
            fi
            sleep 0.2
        done
        echo "$nombre detenido con salir"
    else
        echo "$nombre ya estaba detenido"
    fi
    limpiar_pid "$nombre"
}

ESPERA=${AMI_ESPERA_SEG:-45}
natural "$ESPERA" || { error "AMI_ESPERA_SEG debe ser entero positivo (hasta 99999)"; exit 1; }
ESPERA=$((10#$ESPERA))
