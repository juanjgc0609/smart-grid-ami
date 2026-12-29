#!/usr/bin/env bash
# Series locales y secuenciales: no admite dos analiticas a la vez.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/distribuida_comun.sh"
uso() {
    echo 'Uso: bash scripts/experimento_analitica.sh --destino monolito|distribuida --modo memoria|jdbc --etiqueta ID --repeticiones N [--trabajadores "1 2 4 8"] [--antes-de-cada-rep "comando"] [--despues-de-cada-rep "comando"] [--limite SEG] [--espera-trabajadores SEG] [--caida-esperada SERVICIO] [--al-fallar abortar|continuar] -- [--Lanzador.Propiedad=valor ...]'
}
rechazar() {
    error "$*"
    exit 1
}
DESTINO=
MODO=
ETIQUETA=
REPETICIONES=
LISTA=1
LISTA_EXPLICITA=false
ANTES=
DESPUES=
LIMITE=3600
ESPERA_TRABAJADORES=10
CAIDA_ESPERADA=   # servicio que un inyector externo (inyectar_caida.sh) debe matar durante la corrida
AL_FALLAR=abortar
if (( $# == 0 )); then
    uso >&2
    rechazar 'Faltan argumentos'
fi
while (( $# )); do
    case "$1" in
        --help|-h)
            uso
            exit 0
            ;;
        --)
            shift
            break
            ;;
        --destino|--modo|--etiqueta|--repeticiones|--trabajadores|--antes-de-cada-rep|--despues-de-cada-rep|--limite|--espera-trabajadores|--caida-esperada|--al-fallar)
            (( $# >= 2 )) || rechazar "Falta valor para $1"
            case "$1" in
                --destino) DESTINO=$2 ;;
                --modo) MODO=$2 ;;
                --etiqueta) ETIQUETA=$2 ;;
                --repeticiones) REPETICIONES=$2 ;;
                --trabajadores)
                    LISTA=$2
                    LISTA_EXPLICITA=true
                    ;;
                --antes-de-cada-rep) ANTES=$2 ;;
                --despues-de-cada-rep) DESPUES=$2 ;;
                --limite) LIMITE=$2 ;;
                --espera-trabajadores) ESPERA_TRABAJADORES=$2 ;;
                --caida-esperada) CAIDA_ESPERADA=$2 ;;
                --al-fallar) AL_FALLAR=$2 ;;
            esac
            shift 2
            ;;
        *)
            uso >&2
            rechazar "Opcion desconocida: $1"
            ;;
    esac
done
[[ "$DESTINO" == monolito || "$DESTINO" == distribuida ]] || rechazar 'Destino invalido'
[[ "$MODO" == memoria || "$MODO" == jdbc ]] || rechazar 'Modo invalido'
[[ "$ETIQUETA" =~ ^[a-zA-Z0-9][a-zA-Z0-9._-]*$ ]] || rechazar 'Etiqueta invalida'
natural "$REPETICIONES" || rechazar 'Repeticiones debe ser entero positivo'
[[ "$AL_FALLAR" == abortar || "$AL_FALLAR" == continuar ]] || rechazar '--al-fallar invalido'
natural "$LIMITE" || rechazar '--limite debe ser un entero positivo de segundos'
LIMITE=$((10#$LIMITE))
[[ "$ESPERA_TRABAJADORES" == 0 ]] || natural "$ESPERA_TRABAJADORES" || rechazar '--espera-trabajadores debe ser un entero de segundos'
ESPERA_TRABAJADORES=$((10#$ESPERA_TRABAJADORES))
if [[ "$DESTINO" == monolito ]] && "$LISTA_EXPLICITA"; then
    rechazar '--trabajadores solo corresponde a distribuida'
fi
[[ -n "${AMI_CLAVE:-}" ]] || rechazar 'Exporte AMI_CLAVE; nunca pase la clave en argumentos'
[[ "$MODO" != jdbc || -n "${AMI_BD_CLAVE:-}" ]] || rechazar 'Exporte AMI_BD_CLAVE para JDBC'
REPETICIONES=$((10#$REPETICIONES))
[[ "$LISTA" != *$'\n'* && "$LISTA" != *$'\r'* ]] || rechazar 'La lista de trabajadores debe ocupar una sola linea'
read -r -a VALORES <<< "$LISTA"
(( ${#VALORES[@]} > 0 )) || rechazar 'Lista de trabajadores vacia'
TRABAJADORES=()
for n in "${VALORES[@]}"; do
    natural "$n" || rechazar 'Trabajadores debe contener enteros positivos'
    n=$((10#$n))
    for anterior in "${TRABAJADORES[@]}"; do
        [[ "$n" != "$anterior" ]] || rechazar 'Trabajadores repetidos'
    done
    TRABAJADORES+=("$n")
done
# Los extras no pueden alterar las rutas, la identidad ni las credenciales.
EXTRAS=("$@")
for arg in ${EXTRAS[@]+"${EXTRAS[@]}"}; do
    [[ "$arg" == --*=* ]] || rechazar 'Cada propiedad debe tener forma --Nombre=valor'
    case "$arg" in
        --Lanzador.Trabajadores=*|--Lanzador.Etiqueta=*|--Lanzador.EscribirCsv=*|--Ami.ResultadosCarpeta=*|--Ice.Config=*|--*Clave=*|--*Password=*|--*password=*)
            rechazar 'Propiedad reservada o credencial en argumentos'
            ;;
    esac
done
shopt -s nullglob
CONFIGURACIONES=("${AMI_CONFIG_DIR:-config}"/*.cfg)
(( ${#CONFIGURACIONES[@]} > 0 )) || rechazar 'No hay configuraciones'
for cfg in "${CONFIGURACIONES[@]}"; do
    if ! awk -F= '/^[[:space:]]*[^#=]*(Clave|Password|password)[[:space:]]*=/ {
        v=substr($0,index($0,"=")+1)
        gsub(/[[:space:]\r]/,"",v)
        if(v!="") exit 1
    }' "$cfg"; then
        rechazar 'Una configuracion contiene clave; use variables de entorno'
    fi
done
CFG_LANZADOR=lanzador-analitica.cfg
if [[ "$DESTINO" == monolito ]]; then
    CFG_LANZADOR=lanzador-analitica-monolito.cfg
fi
[[ -f "${AMI_CONFIG_DIR:-config}/$CFG_LANZADOR" ]] || rechazar 'Falta configuracion del lanzador'
BIN=cliente-operador/build/install/cliente-operador/bin/lanzador-analitica
[[ -x "$BIN" ]] || rechazar 'Falta lanzador-analitica; ejecute ./gradlew installDist'
if GIT_HEAD=$(git rev-parse HEAD 2>/dev/null); then
    CON_GIT=1
elif [[ -s VERSION_GIT.txt ]]; then
    CON_GIT=0
    GIT_HEAD="$(head -n 1 VERSION_GIT.txt | tr -d $'\r\n') (de VERSION_GIT.txt)"
else
    rechazar 'No hay Git ni VERSION_GIT.txt'
fi
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -version >/dev/null 2>&1
for archivo in "$RUNTIME"/*.pid; do
    pid=
    read -r pid < "$archivo" || true
    if vivo "$pid"; then
        rechazar "Hay un proceso administrado vivo: $archivo"
    fi
done
for n in "${TRABAJADORES[@]}"; do
    for ((r=1; r<=REPETICIONES; r++)); do
        [[ ! -e "resultados/experimentos/$ETIQUETA/analitica-$DESTINO-t$n/r$r" ]] || rechazar 'Ya existe una repeticion; use otra etiqueta'
    done
done
ADVERTENCIA=
if [[ "$MODO" == jdbc && -z "$ANTES" ]]; then
    ADVERTENCIA='ADVERTENCIA: JDBC sin limpieza entre repeticiones; la serie NO es valida.'
    echo "$ADVERTENCIA" >&2
fi
if [[ -n "$CAIDA_ESPERADA" ]]; then
    # Debe ser un servicio previsto en alguna de las configuraciones pedidas.
    valida=false
    if [[ "$DESTINO" == monolito ]]; then
        [[ "$CAIDA_ESPERADA" != monolito ]] || valida=true
    else
        for nombre in "${ORDEN[@]:0:8}"; do
            [[ "$CAIDA_ESPERADA" != "$nombre" ]] || valida=true
        done
        for n in "${TRABAJADORES[@]}"; do
            for ((i=1; i<=n; i++)); do
                [[ "$CAIDA_ESPERADA" != "analitica-trabajador-$i" ]] || valida=true
            done
        done
    fi
    "$valida" || rechazar "--caida-esperada $CAIDA_ESPERADA no es un servicio previsto para este destino y numero de trabajadores"
fi
mkdir -p "$RUNTIME"
mkdir "$RUNTIME/.experimento" 2>/dev/null || rechazar 'Ya hay un experimento en curso'
ACTIVA=false
CARPETA=
CLIENTE_PID=
DETENIDA=false   # evita apagar dos veces la misma repeticion si llega una interrupcion durante el cierre
FALLOS=0
NOMBRES=()
fallar() {
    printf '%s\n' "$*" >> "$CARPETA/FALLIDA.txt"
    error "$*"
}
parar_cliente() {
    local pid=$1 inicio=$SECONDS
    [[ -n "$pid" ]] || return 0
    if vivo "$pid"; then
        kill "$pid" 2>/dev/null || true
    fi
    while vivo "$pid" && (( SECONDS - inicio < ESPERA )); do
        sleep 0.2
    done
    if vivo "$pid"; then
        kill -KILL "$pid" 2>/dev/null || true
    fi
    wait "$pid" 2>/dev/null || true
}
cerrar() {
    "$ACTIVA" || return 0
    parar_cliente "$CLIENTE_PID"
    CLIENTE_PID=
    if ! "$DETENIDA"; then
        # DETENIDA se pone al terminar el apagado: si una interrupcion lo corta, la reentrada vuelve a llamar a detener (idempotente)
        if ! bash "$SRC/scripts/detener_${DESTINO}.sh" >> "$CARPETA/orquestacion.log" 2>&1; then
            fallar 'Fallo el apagado ordenado; metricas finales incompletas'
            for nombre in ${NOMBRES[@]+"${NOMBRES[@]}"}; do
                pid=
                if [[ -f "$RUNTIME/$nombre.pid" ]]; then
                    read -r pid < "$RUNTIME/$nombre.pid" || true
                    parar_cliente "$pid"
                fi
            done
            bash "$SRC/scripts/detener_${DESTINO}.sh" >> "$CARPETA/orquestacion.log" 2>&1 || true
        fi
        DETENIDA=true
    fi
    for nombre in ${NOMBRES[@]+"${NOMBRES[@]}"}; do
        if [[ -f "$LOGS/$nombre.log" ]]; then
            cp "$LOGS/$nombre.log" "$CARPETA/logs/"
        fi
    done
    ACTIVA=false
}
salida() {
    local codigo=$?
    trap - EXIT
    trap '' INT TERM
    if "$ACTIVA"; then
        fallar "Interrupcion o error de orquestacion (salida $codigo)"
        cerrar
    fi
    rmdir "$RUNTIME/.experimento" 2>/dev/null || true
    exit "$codigo"
}
trap salida EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
if (( CON_GIT == 1 )); then
    CAMBIOS=$(git status --porcelain -- . ':(exclude)resultados' ':(exclude)outbox' | awk 'END {print NR}')
    GIT_ESTADO="archivos con cambios sin confirmar: $CAMBIOS"
else
    GIT_ESTADO='desconocido (despliegue sin .git)'
fi
for n in "${TRABAJADORES[@]}"; do
    for ((r=1; r<=REPETICIONES; r++)); do
        ID="$ETIQUETA-analitica-$DESTINO-t$n-r$r"
        CARPETA="resultados/experimentos/$ETIQUETA/analitica-$DESTINO-t$n/r$r"
        mkdir -p "$CARPETA/config" "$CARPETA/servicios" "$CARPETA/logs" "$CARPETA/analitica"
        ACTIVA=true
        DETENIDA=false
        NOMBRES=()
        : > "$CARPETA/orquestacion.log"
        for cfg in "${CONFIGURACIONES[@]}"; do
            cp "$cfg" "$CARPETA/config/"
        done
        for cfg in "$CARPETA/config/"*.cfg; do
            printf '\nAmi.ResultadosCarpeta=%s/servicios\n' "$CARPETA" >> "$cfg"
        done
        if [[ "$DESTINO" == distribuida ]]; then
            INICIO=(bash "$SRC/scripts/iniciar_distribuida.sh" "--$MODO" --trabajadores "$n")
            PREVISTOS=("${ORDEN[@]:0:8}")
            for ((i=1; i<=n; i++)); do
                PREVISTOS+=("analitica-trabajador-$i")
            done
        else
            cfg=monolito.cfg
            if [[ "$MODO" == memoria ]]; then
                cfg=monolito-memoria.cfg
            fi
            INICIO=(bash "$SRC/scripts/iniciar_monolito.sh" --fondo "$CARPETA/config/$cfg")
            PREVISTOS=(monolito)
        fi
        CLIENTE=("$BIN" "$CARPETA/config/$CFG_LANZADOR" ${EXTRAS[@]+"${EXTRAS[@]}"} "--Lanzador.Trabajadores=$n" "--Lanzador.Etiqueta=$ID" --Lanzador.EscribirCsv=1 "--Ami.ResultadosCarpeta=$CARPETA/analitica")
        {
            printf 'fecha=%s\nhostname=%s\ngit_head=%s\ngit_estado=%s\n' "$(date -Iseconds)" "$(hostname)" "$GIT_HEAD" "$GIT_ESTADO"
            printf 'java:\n'
            "${JAVA_HOME:+$JAVA_HOME/bin/}java" -version 2>&1
            printf 'destino=%s\nmodo_datos=%s\ntrabajadores=%s\nrepeticion=%s\nal_fallar=%s\nAMI_ESPERA_SEG=%s\nantes_de_cada_rep=%s\ndespues_de_cada_rep=%s\nlimite_lanzador_seg=%s\nespera_trabajadores_seg=%s\n' "$DESTINO" "$MODO" "$n" "$r" "$AL_FALLAR" "$ESPERA" "${ANTES:-(ninguno)}" "${DESPUES:-(ninguno)}" "$LIMITE" "$ESPERA_TRABAJADORES"
            printf 'caida_esperada=%s\n' "${CAIDA_ESPERADA:-(ninguna)}"
            printf '%s\n' "$ADVERTENCIA"
            printf 'comando_servidor='
            printf '%q ' "${INICIO[@]}"
            printf '\ncomando_lanzador='
            printf '%q ' "${CLIENTE[@]}"
            printf '\n'
        } > "$CARPETA/parametros.txt"
        for nombre in "${PREVISTOS[@]}"; do
            rm -f "$LOGS/$nombre.log"
        done
        if [[ -n "$ANTES" ]] && ! bash -c "$ANTES" >> "$CARPETA/orquestacion.log" 2>&1; then
            fallar 'Fallo --antes-de-cada-rep; no se arranco el servidor'
        else
            NOMBRES=("${PREVISTOS[@]}")
            if ! AMI_CONFIG_DIR="$CARPETA/config" "${INICIO[@]}" >> "$CARPETA/orquestacion.log" 2>&1; then
                fallar 'No arranco el servidor completo'
            else
                # Los trabajadores se anuncian al maestro despues de "escuchando en" y no dejan una
                # linea propia en el log: se hace una pausa fija (--espera-trabajadores) antes del lanzador.
                if [[ "$DESTINO" == distribuida ]]; then
                    sleep "$ESPERA_TRABAJADORES"
                fi
                "${CLIENTE[@]}" > "$CARPETA/lanzador.log" 2>&1 &
                CLIENTE_PID=$!
                # Limite de tiempo: si el lanzador no termina, se detiene como en las interrupciones.
                inicio=$SECONDS
                vencido=false
                while vivo "$CLIENTE_PID"; do
                    if (( SECONDS - inicio >= LIMITE )); then
                        vencido=true
                        parar_cliente "$CLIENTE_PID"
                        break
                    fi
                    sleep 0.2
                done
                if "$vencido"; then
                    fallar "El lanzador excedio el limite de ${LIMITE}s y se detuvo"
                elif wait "$CLIENTE_PID"; then
                    [[ -s "$CARPETA/analitica/lanzador_analitica.csv" ]] || fallar 'Falta CSV del lanzador'
                else
                    codigo=$?
                    fallar "El lanzador termino con codigo $codigo"
                fi
                CLIENTE_PID=
            fi
        fi
        for nombre in ${NOMBRES[@]+"${NOMBRES[@]}"}; do
            pid=
            if [[ -f "$RUNTIME/$nombre.pid" ]]; then
                read -r pid < "$RUNTIME/$nombre.pid" || true
            fi
            if [[ -n "$CAIDA_ESPERADA" && "$nombre" == "$CAIDA_ESPERADA" ]]; then
                # La caida prevista (inyectar_caida.sh) debe haber ocurrido: el servicio tiene que estar muerto.
                if vivo "$pid"; then fallar "La caida prevista no ocurrio: $nombre sigue vivo"; fi
            else
                vivo "$pid" || fallar "Servicio no vivo antes del cierre: $nombre"
            fi
        done
        cerrar
        # Con los servicios ya detenidos: recoger evidencia (p. ej. conteo_bd.sh) antes de la limpieza siguiente.
        if [[ -n "$DESPUES" && ! -f "$CARPETA/FALLIDA.txt" ]]; then
            ACTIVA=true   # si llega una interrupcion durante el gancho, la repeticion queda marcada
            if ! AMI_REP_DIR="$SRC/$CARPETA" AMI_REP_ETIQUETA="$ETIQUETA" AMI_REP_DESTINO="$DESTINO" \
                bash -c "$DESPUES" >> "$CARPETA/orquestacion.log" 2>&1; then
                fallar 'Fallo --despues-de-cada-rep'
            fi
            ACTIVA=false
        fi
        if [[ -f "$CARPETA/FALLIDA.txt" ]]; then
            FALLOS=$((FALLOS+1))
            if [[ "$AL_FALLAR" == abortar ]]; then
                break 2
            fi
        fi
    done
done
(( FALLOS == 0 ))
