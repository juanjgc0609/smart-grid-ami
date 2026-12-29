#!/usr/bin/env bash
# Orquesta corridas locales; los lanzadores existentes administran los servicios.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/distribuida_comun.sh"
uso() {
    echo 'Uso: bash scripts/experimento_ingesta.sh --destino monolito|distribuida --modo memoria|jdbc --etiqueta ID --repeticiones N [--trabajadores N] [--sonda SEGUNDOS] [--sonda-vigilancia SEG] [--operadores N] [--al-fallar abortar|continuar] [--drenar SEGUNDOS] [--antes-de-cada-rep "comando"] [--despues-de-cada-rep "comando"] -- [--Simulador.Propiedad=valor ...]'
}
DESTINO= MODO= ETIQUETA= REPETICIONES= TRABAJADORES=1 SONDA=0 SONDA_VIGILANCIA=0 OPERADORES=30 AL_FALLAR=abortar DRENAR=0 ANTES= DESPUES=
while (( $# )); do
    case "$1" in
        --help|-h) uso; exit 0;;
        --) shift; break;;
        --destino|--modo|--etiqueta|--repeticiones|--trabajadores|--sonda|--sonda-vigilancia|--operadores|--al-fallar|--drenar|--antes-de-cada-rep|--despues-de-cada-rep)
            (( $# >= 2 )) || { error "Falta valor para $1"; exit 1; }
            case "$1" in
                --destino) DESTINO=$2;; --modo) MODO=$2;; --etiqueta) ETIQUETA=$2;;
                --repeticiones) REPETICIONES=$2;; --trabajadores) TRABAJADORES=$2;;
                --sonda) SONDA=$2;; --sonda-vigilancia) SONDA_VIGILANCIA=$2;; --operadores) OPERADORES=$2;; --al-fallar) AL_FALLAR=$2;;
                --drenar) DRENAR=$2;; --antes-de-cada-rep) ANTES=$2;; --despues-de-cada-rep) DESPUES=$2;;
            esac; shift 2;;
        *) error "Opcion desconocida: $1"; uso; exit 1;;
    esac
done
[[ "$DESTINO" == monolito || "$DESTINO" == distribuida ]] || { uso; exit 1; }
[[ "$MODO" == memoria || "$MODO" == jdbc ]] || { uso; exit 1; }
[[ "$ETIQUETA" =~ ^[a-zA-Z0-9][a-zA-Z0-9._-]*$ ]] || { error 'Etiqueta invalida'; exit 1; }
natural "$REPETICIONES" && natural "$TRABAJADORES" && natural "$OPERADORES" || { error 'Los conteos deben ser enteros positivos'; exit 1; }
[[ "$SONDA" == 0 ]] || natural "$SONDA" || { error '--sonda requiere segundos positivos'; exit 1; }
[[ "$SONDA_VIGILANCIA" == 0 ]] || natural "$SONDA_VIGILANCIA" || { error '--sonda-vigilancia requiere segundos positivos'; exit 1; }
[[ "$DRENAR" == 0 ]] || natural "$DRENAR" || { error '--drenar requiere segundos positivos'; exit 1; }
[[ "$AL_FALLAR" == abortar || "$AL_FALLAR" == continuar ]] || { error '--al-fallar invalido'; exit 1; }
[[ "$MODO" != jdbc || -n "${AMI_BD_CLAVE:-}" ]] || { error 'Exporte AMI_BD_CLAVE para JDBC'; exit 1; }
shopt -s nullglob
CONFIGURACIONES=("${AMI_CONFIG_DIR:-config}"/*.cfg)
(( ${#CONFIGURACIONES[@]} > 0 )) || { error "No hay ningun .cfg en ${AMI_CONFIG_DIR:-config}"; exit 1; }
# Evitar guardar credenciales de una configuracion personalizada en las evidencias.
for cfg in "${CONFIGURACIONES[@]}"; do
    if ! awk -F= '/^[[:space:]]*[^#=]*(Clave|Password|password)[[:space:]]*=/ {v=substr($0,index($0,"=")+1); gsub(/[[:space:]\r]/,"",v); if(v!="") exit 1}' "$cfg"; then
        error 'Una configuracion contiene una clave; use exclusivamente variables de entorno'; exit 1
    fi
done
# No se permite cambiar la identidad, las rutas administradas ni introducir claves.
EXTRAS=("$@")
for arg in "${EXTRAS[@]}"; do
    [[ "$arg" == --*=* ]] || { error 'Cada propiedad debe tener forma --Nombre=valor'; exit 1; }
    case "$arg" in
        --Simulador.IdCorrida=*|--Simulador.Outbox=*|--Simulador.Destino=*|--Resultados.Carpeta=*|--Ice.Config=*|--*Clave=*|--*Password=*|--*password=*)
            error 'Propiedad reservada o credencial en argumentos'; exit 1;;
    esac
done
REPETICIONES=$((10#$REPETICIONES)); TRABAJADORES=$((10#$TRABAJADORES)); OPERADORES=$((10#$OPERADORES))
SONDA=$((10#$SONDA)); DRENAR=$((10#$DRENAR)); SONDA_VIGILANCIA=$((10#$SONDA_VIGILANCIA))
# Aviso: solo se conoce la duracion del simulador si va en los extras.
for arg in "${EXTRAS[@]}"; do
    if [[ "$arg" =~ ^--Simulador\.DuracionSeg=([0-9]+)$ ]] && (( SONDA > 0 && SONDA < 10#${BASH_REMATCH[1]} )); then
        echo "ADVERTENCIA: --sonda ($SONDA s) dura menos que el simulador (${BASH_REMATCH[1]} s)." >&2
    fi
done
# Reiniciar el servidor no limpia PostgreSQL: sin limpieza las repeticiones jdbc no son independientes.
ADVERTENCIA=
if [[ "$MODO" == jdbc && -z "$ANTES" ]]; then
    ADVERTENCIA='ADVERTENCIA: modo jdbc sin --antes-de-cada-rep; PostgreSQL conserva datos entre repeticiones y la serie NO es valida.'
    echo "$ADVERTENCIA" >&2
fi
[[ -f "${AMI_CONFIG_DIR:-config}/simulador-$DESTINO.cfg" && -f "${AMI_CONFIG_DIR:-config}/sonda.cfg" ]] || { error 'Falta configuracion del simulador o sonda'; exit 1; }
# Fallar antes de crear una serie si no se puede registrar el entorno.
# Con Git se usa la revision real; en un despliegue copiado sin .git (p. ej. 205m05) se exige
# VERSION_GIT.txt en proyecto/src con la revision desplegada.
if GIT_HEAD=$(git rev-parse HEAD 2>/dev/null); then
    CON_GIT=1
elif [[ -s VERSION_GIT.txt ]]; then
    CON_GIT=0; GIT_HEAD="$(head -n 1 VERSION_GIT.txt | tr -d $'\r\n') (de VERSION_GIT.txt)"
else
    error 'No hay repositorio Git ni VERSION_GIT.txt: no se puede registrar la revision'; exit 1
fi
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -version >/dev/null 2>&1
# No apropiarse de un despliegue ajeno ni sobrescribir evidencias previas.
for archivo in "$RUNTIME"/*.pid; do
    read -r pid < "$archivo" || true
    if vivo "${pid:-}"; then error "Hay un proceso administrado vivo: $archivo"; exit 1; fi
done
BASE="resultados/experimentos/$ETIQUETA/$DESTINO"
for ((r=1; r<=REPETICIONES; r++)); do
    [[ ! -e "$BASE/r$r" && ! -e "$SRC/outbox/$ETIQUETA-$DESTINO-r$r" ]] || {
        error "Ya existe la repeticion r$r o su outbox; use otra etiqueta"; exit 1;
    }
done
mkdir -p "$RUNTIME"
mkdir "$RUNTIME/.experimento" 2>/dev/null || { error 'Ya hay un experimento en curso'; exit 1; }
ACTIVA=false CARPETA= SIM_PID= SONDA_PID= FALLOS=0 DETENIDA=false
NOMBRES=()
fallar() { printf '%s\n' "$*" >> "$CARPETA/FALLIDA.txt"; error "$*"; }
parar_cliente() {
    local pid=$1 inicio=$SECONDS
    [[ -n "$pid" ]] || return 0
    if vivo "$pid"; then kill "$pid" 2>/dev/null || true; fi
    while vivo "$pid" && (( SECONDS - inicio < ESPERA )); do sleep 0.2; done
    if vivo "$pid"; then kill -KILL "$pid" 2>/dev/null || true; fi
    wait "$pid" 2>/dev/null || true
}
cerrar() {
    "$ACTIVA" || return 0
    parar_cliente "$SIM_PID"; SIM_PID=
    parar_cliente "$SONDA_PID"; SONDA_PID=
    # La parada normal escribe la fila final. Si falla, marcar y liberar TODOS
    # los procesos propios; una salida forzada nunca se considera una medida valida.
    if ! "$DETENIDA"; then
        # DETENIDA se pone al terminar el apagado: si una interrupcion lo corta, la reentrada vuelve a llamar a detener (idempotente)
        if ! bash "$SRC/scripts/detener_${DESTINO}.sh" >> "$CARPETA/orquestacion.log" 2>&1; then
            fallar 'Fallo el apagado ordenado; se fuerza la salida (metricas finales incompletas).'
            for archivo in "$RUNTIME"/*.pid; do
                read -r pid < "$archivo" || true
                parar_cliente "${pid:-}"
            done
            # Reutilizar la limpieza existente cuando ya no quedan procesos vivos.
            bash "$SRC/scripts/detener_${DESTINO}.sh" >> "$CARPETA/orquestacion.log" 2>&1 || true
        fi
        DETENIDA=true
    fi
    mkdir -p "$CARPETA/logs"
    for nombre in ${NOMBRES[@]+"${NOMBRES[@]}"}; do
        [[ ! -f "$LOGS/$nombre.log" ]] || cp "$LOGS/$nombre.log" "$CARPETA/logs/"
    done
    ACTIVA=false
}
salida() {
    local codigo=$?
    trap - EXIT; trap '' INT TERM   # un segundo Ctrl+C no debe interrumpir la limpieza
    if "$ACTIVA"; then fallar "Interrupcion o error de orquestacion (salida $codigo)"; cerrar; fi
    rmdir "$RUNTIME/.experimento" 2>/dev/null || true
    exit "$codigo"
}
trap salida EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
# Se calcula una sola vez (cwd = proyecto/src) y sin contar las carpetas de salida de la propia serie.
if (( CON_GIT == 1 )); then
    CAMBIOS=$(git status --porcelain -- . ':(exclude)resultados' ':(exclude)outbox' | awk 'END{print NR}')
    if (( CAMBIOS == 0 )); then GIT_ESTADO=limpio; else GIT_ESTADO="con cambios sin confirmar ($CAMBIOS archivos)"; fi
else
    GIT_ESTADO='desconocido (despliegue sin .git)'
fi
for ((r=1; r<=REPETICIONES; r++)); do
    ID="$ETIQUETA-$DESTINO-r$r"
    CARPETA="$BASE/r$r"
    mkdir -p "$CARPETA/simulador" "$CARPETA/servicios" "$CARPETA/config" "$CARPETA/sonda"
    NOMBRES=()
    ACTIVA=true
    DETENIDA=false
    # Copias de configuracion: solo cambia el destino de los CSV, no el protocolo.
    for cfg in "${AMI_CONFIG_DIR:-config}"/*.cfg; do
        cp "$cfg" "$CARPETA/config/"
    done
    for cfg in "$CARPETA/config/"*.cfg; do
        # Java de Windows no traduce rutas /c/... leidas dentro de un .cfg.
        printf '\nAmi.ResultadosCarpeta=%s\n' "resultados/experimentos/$ETIQUETA/$DESTINO/r$r/servicios" >> "$cfg"
    done
    cp "${AMI_CONFIG_DIR:-config}/simulador-$DESTINO.cfg" "$CARPETA/config/simulador-usado.cfg"
    cp "${AMI_CONFIG_DIR:-config}/sonda.cfg" "$CARPETA/config/sonda-usada.cfg"
    SIM=(bash "$SRC/scripts/iniciar_simulador.sh" "$DESTINO" "${EXTRAS[@]}" "--Simulador.IdCorrida=$ID" --Simulador.Outbox=outbox "--Resultados.Carpeta=$CARPETA/simulador")
    NOMBRES=(monolito)
    if [[ "$DESTINO" == distribuida ]]; then
        NOMBRES=("${ORDEN[@]:0:8}")
        for ((i=1; i<=TRABAJADORES; i++)); do NOMBRES+=("analitica-trabajador-$i"); done
        INICIO=(bash "$SRC/scripts/iniciar_distribuida.sh" "--$MODO" --trabajadores "$TRABAJADORES")
    else
        cfg=monolito.cfg; [[ "$MODO" != memoria ]] || cfg=monolito-memoria.cfg
        INICIO=(bash "$SRC/scripts/iniciar_monolito.sh" --fondo "$CARPETA/config/$cfg")
    fi
    {
        printf 'fecha=%s\nhostname=%s\n' "$(date -Iseconds)" "$(hostname)"
        printf 'git_head=%s\n' "$GIT_HEAD"
        printf 'git_estado=%s\n' "$GIT_ESTADO"
        printf 'java:\n'; "${JAVA_HOME:+$JAVA_HOME/bin/}java" -version 2>&1
        printf 'destino=%s\nmodo_datos=%s\nrepeticion=%s\ntrabajadores=%s\nsonda_seg=%s\nsonda_vigilancia_seg=%s\noperadores=%s\nal_fallar=%s\nAMI_ESPERA_SEG=%s\ndrenar_seg=%s\nantes_de_cada_rep=%s\ndespues_de_cada_rep=%s\n' "$DESTINO" "$MODO" "$r" "$TRABAJADORES" "$SONDA" "$SONDA_VIGILANCIA" "$OPERADORES" "$AL_FALLAR" "$ESPERA" "$DRENAR" "${ANTES:-(ninguno)}" "${DESPUES:-(ninguno)}"
        [[ -z "$ADVERTENCIA" ]] || printf '%s\n' "$ADVERTENCIA"
        printf 'comando_servidor='; printf '%q ' "${INICIO[@]}"; printf '\n'
        printf 'comando_simulador='; printf '%q ' "${SIM[@]}"; printf '\n'
    } > "$CARPETA/parametros.txt"
    # Los lanzadores los sobrescriben; retirar restos evita copiar un log antiguo
    # si el arranque falla antes de llegar a ese servicio.
    for nombre in "${NOMBRES[@]}"; do rm -f "$LOGS/$nombre.log"; done
    ACTIVA=true
    : > "$CARPETA/orquestacion.log"
    # Limpieza del estado (p. ej. truncar tablas) antes de arrancar; si falla no se arranca nada.
    if [[ -n "$ANTES" ]] && ! bash -c "$ANTES" >> "$CARPETA/orquestacion.log" 2>&1; then
        fallar 'Fallo --antes-de-cada-rep; no se arranco el servidor'
        NOMBRES=()   # no se arranco nada: el cierre no debe reportar "servicio no vivo" por cada uno
    elif ! AMI_CONFIG_DIR="$CARPETA/config" "${INICIO[@]}" >> "$CARPETA/orquestacion.log" 2>&1; then
        fallar 'No arranco el servidor completo'
    else
        if (( SONDA > 0 )); then
            PROBE=(bash "$SRC/scripts/iniciar_sonda.sh" "--Sonda.IdCorrida=$ID" "--Sonda.CarpetaSalida=$CARPETA/sonda" "--Sonda.DuracionSeg=$SONDA" "--Sonda.Operadores=$OPERADORES")
            (( SONDA_VIGILANCIA == 0 )) || PROBE+=("--Cliente.VigilanciaSeg=$SONDA_VIGILANCIA")
            # El puerto del registro se toma de la config en uso (registro.cfg), no va fijo.
            if [[ "$DESTINO" == distribuida ]]; then
                endpoint_cfg "${AMI_CONFIG_DIR:-config}/registro.cfg" Registro
                PROBE+=(--Cliente.Modo=registro "--Registro.Proxy=RegistroServicios:tcp -h 127.0.0.1 -p $PUERTO")
            fi
            { printf 'comando_sonda='; printf '%q ' "${PROBE[@]}"; printf '\n'; } >> "$CARPETA/parametros.txt"
            : > "$CARPETA/sonda.log"   # existe antes de lanzar la sonda: el bucle de espera lo lee enseguida
            "${PROBE[@]}" > "$CARPETA/sonda.log" 2>&1 & SONDA_PID=$!
            inicio=$SECONDS
            until [[ "$(cat "$CARPETA/sonda.log" 2>/dev/null || true)" == *" operadores suscritos; midiendo "* ]]; do
                if ! vivo "$SONDA_PID" || (( SECONDS - inicio >= ESPERA )); then fallar 'La sonda no confirmo suscripciones'; break; fi
                sleep 0.2
            done
        fi
        if [[ ! -f "$CARPETA/FALLIDA.txt" ]]; then
            [[ ! -e "$SRC/outbox/$ID" ]] || fallar 'El outbox aparecio antes de lanzar el simulador'
        fi
        if [[ ! -f "$CARPETA/FALLIDA.txt" ]]; then
            "${SIM[@]}" > "$CARPETA/simulador.log" 2>&1 & SIM_PID=$!
            if wait "$SIM_PID"; then :; else codigo=$?; fallar "El simulador termino con codigo $codigo"; parar_cliente "$SONDA_PID"; SONDA_PID=; fi
            SIM_PID=
            if [[ -n "$SONDA_PID" ]]; then
                if wait "$SONDA_PID"; then :; else codigo=$?; fallar "La sonda termino con codigo $codigo"; fi
                SONDA_PID=
            fi
            # Drenaje: dar tiempo a la cola y al procesador de la distribuida antes de apagar.
            [[ -f "$CARPETA/FALLIDA.txt" ]] || (( DRENAR == 0 )) || sleep "$DRENAR"
            [[ -f "$CARPETA/simulador/resumen_$ID.csv" ]] || fallar 'Falta el resumen del simulador'
        fi
    fi
    # Detectar tambien servicios que murieron durante la corrida.
    for nombre in ${NOMBRES[@]+"${NOMBRES[@]}"}; do
        pid=
        [[ ! -f "$RUNTIME/$nombre.pid" ]] || read -r pid < "$RUNTIME/$nombre.pid" || true
        vivo "$pid" || fallar "Servicio no vivo antes del cierre: $nombre"
    done
    cerrar
    # Con los servicios ya detenidos: recoger evidencia (p. ej. conteo_bd.sh) antes de la limpieza siguiente.
    if [[ -n "$DESPUES" && ! -f "$CARPETA/FALLIDA.txt" ]]; then
        ACTIVA=true   # si llega una interrupcion durante el gancho, la repeticion queda marcada
        if ! AMI_REP_DIR="$SRC/$CARPETA" AMI_REP_ETIQUETA="$ETIQUETA" AMI_REP_DESTINO="$DESTINO" AMI_REP_ID_CORRIDA="$ID" \
            bash -c "$DESPUES" >> "$CARPETA/orquestacion.log" 2>&1; then
            fallar 'Fallo --despues-de-cada-rep'
        fi
        ACTIVA=false
    fi
    if [[ -f "$CARPETA/FALLIDA.txt" ]]; then
        FALLOS=$((FALLOS+1))
        [[ "$AL_FALLAR" == continuar ]] || break
    fi
done
(( FALLOS == 0 ))
