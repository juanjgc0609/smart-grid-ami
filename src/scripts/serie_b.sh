#!/usr/bin/env bash
# Experimento B (escenario 4a): reubicar la ingesta de una maquina a otra del laboratorio, con parada ordenada.
# Se lanza desde 205m05 (repositorio + PostgreSQL + simulador + sonda). Las otras maquinas se manejan por ssh.
#   bash scripts/serie_b.sh --preparar      genera las config por maquina, copia el despliegue y compara jars
#   bash scripts/serie_b.sh --comprobar     revisa sockets, Java, puertos libres, reloj y PostgreSQL
#   bash scripts/serie_b.sh --humo          una corrida corta que no cuenta (etiqueta <SERIE>-humo)
#   nohup bash scripts/serie_b.sh > resultados/experimentos/serie_b_$(date +%Y%m%d).log 2>&1 &     (la serie)
#   bash scripts/serie_b.sh --solo-resumir  recalcula los resumenes de carpetas existentes (escribe *_v2.csv)
# Maquinas (usuario usuario): 205m05 = .65 (repositorio, simulador, sonda), 205m04 = .64 (registro, cola, estado-red,
# acceso, procesador-eventos), 205m06 = .66 (ingesta A), 205m08 = .68 (ingesta B). r1 A->B, r2 B->A, r3 A->B.
# Los sockets de control ssh los abre la PERSONA antes (el script no pide claves):
#   mkdir -p ~/ami/ssh
#   for ip in 192.168.113.64 192.168.113.66 192.168.113.68; do ssh -M -S ~/ami/ssh/$ip -o ControlPersist=6h -fN usuario@$ip; done
# Cada corrida: limpiar BD; arrancar registro, repositorio, cola/estado-red/acceso/procesador, ingesta de origen; sonda y
# simulador (misma carga que A1f); a los MOVER_EN s de la primera linea del log del simulador: t_cero, detener la ingesta
# de origen, t_muerte, arrancar la ingesta de destino, t_escuchando; esperar el fin, drenar, parar, recoger logs y medir
# (4a por huecos y por emision). Se detiene ante la primera corrida no VALIDA. Reanudar con la misma SERIE omite las
# corridas ya VALIDAS. Requiere AMI_BD_CLAVE en el entorno (nunca en archivos).
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/distribuida_comun.sh"   # cd a proyecto/src (SRC), RUNTIME, error(), vivo(), endpoint_cfg(), adaptador()

# ---- Variables (se pueden sobrescribir con el entorno) ----
SERIE=${SERIE:-b-$(date +%Y%m%d)}
CONFIG_BASE=${CONFIG_BASE:-$HOME/ami/config-a1f-8000}   # puertos 8xxx (bajo el rango efimero); rutas reales
IP_205=${IP_205:-192.168.113.65}
IP_NUCLEO=${IP_NUCLEO:-192.168.113.64}
IP_A=${IP_A:-192.168.113.66}
IP_B=${IP_B:-192.168.113.68}
USUARIO=${USUARIO:-usuario}
DIR_REMOTO=${DIR_REMOTO:-ami/src}   # relativo al home remoto
SSH_CTL=${SSH_CTL:-$HOME/ami/ssh}
REPETICIONES=${REPETICIONES:-3}
MOVER_EN=${MOVER_EN:-120}       # s desde la primera linea del log del simulador
DURACION=${DURACION:-600}
DRENAR=${DRENAR:-120}
SONDA=${SONDA:-780}             # 0 = sin sonda
EVENTOS=${EVENTOS:-$HOME/ami/eventos_a1_f30_20261119.csv}
UMBRAL_HUECO_MS=${UMBRAL_HUECO_MS:-5000}
DATASET=${DATASET:-$HOME/ami_datos/dataset_anual_completo}
INDICE=${INDICE:-$HOME/ami/indice}
CFG_205=${CFG_205:-$HOME/ami/config-b-205m05}
CFG_NUCLEO=${CFG_NUCLEO:-$HOME/ami/config-b-nucleo}
CFG_A=${CFG_A:-$HOME/ami/config-b-ingA}
CFG_B=${CFG_B:-$HOME/ami/config-b-ingB}
BASE_EXP=${BASE_EXP:-resultados/experimentos}
LIMITE_CUMPLE_MS=30000          # criterio 4a: restablecimiento por emision <= 30 s
NUCLEO_SERVICIOS=(registro cola estado-red acceso procesador-eventos)

# Encabezado unico del CSV global y del resumen de cada corrida.
CABECERA='etiqueta,origen,destino,t_cero_ms,parada_ms,arranque_ms,restablecimiento_emision_ms,restablecimiento_ms,primera_fila_ms,criticas_emitidas,criticas_registradas_distintas,duplicados,perdidos,sin_confirmar,clientes_sin_cambios,pid_simulador_constante,validez,cumple_4a'
TODAS=("$IP_205" "$IP_NUCLEO" "$IP_A" "$IP_B")

# ---- Utilidades ----
ahora_ms() { date +%s%3N; }
rol_de() { case "$1" in "$IP_205") echo 205;; "$IP_NUCLEO") echo nucleo;; "$IP_A") echo ingA;; "$IP_B") echo ingB;; *) echo "$1";; esac; }
cfg_dir_de() { case "$1" in "$IP_205") echo "$CFG_205";; "$IP_NUCLEO") echo "$CFG_NUCLEO";; "$IP_A") echo "$CFG_A";; "$IP_B") echo "$CFG_B";; esac; }
# Carpeta de config tal como la ve la maquina: ruta completa en 205m05, nombre dentro de ~/$DIR_REMOTO en las demas.
cfg_para() { if [[ "$1" == "$IP_205" ]]; then cfg_dir_de "$1"; else basename "$(cfg_dir_de "$1")"; fi; }
# Puerto de un servicio en la config de una maquina.
puerto_servicio() { ( endpoint_cfg "$(cfg_dir_de "$1")/$2.cfg" "$(adaptador "$2")"; echo "$PUERTO" ); }
# Ultimo valor de la columna $2 del CSV $1 ("" si falta).
columna() {
    [[ -s "$1" ]] || return 0
    awk -F, -v c="$2" '{sub(/\r$/,"")} NR==1{for(i=1;i<=NF;i++) if($i==c) k=i; next} NF>0 && k{v=$k} END{print v}' "$1"
}
# Valor de una clave de un archivo clave=valor.
clave() { grep -m1 "^$2=" "$1" 2>/dev/null | cut -d= -f2- | tr ',' ';' || true; }

# Ejecuta un comando en la carpeta src de la maquina $1 (stdin = /dev/null). En 205m05 es local; en las demas, ssh por el
# socket de control (la persona lo abrio antes).
ejec() {
    local ip=$1; shift
    if [[ "$ip" == "$IP_205" ]]; then ( cd "$SRC" && bash -c "$*" </dev/null )
    else ssh -n -S "$SSH_CTL/$ip" "$USUARIO@$ip" "cd ~/$DIR_REMOTO && $*"; fi
}
# Ciclo de vida: ejecuta scripts/<script> con la config de la maquina. stdin, stdout y stderr del script van a un log:
# arrancar() deja procesos en segundo plano (nohup, tail) que, si heredaran el canal ssh, impedirian que ssh vuelva.
ciclo() {
    local ip=$1; shift
    ejec "$ip" "mkdir -p resultados; { AMI_CONFIG_DIR='$(cfg_para "$ip")' bash scripts/$*; } </dev/null >>resultados/orq_b.log 2>&1; r=\$?; tail -n 6 resultados/orq_b.log; exit \$r"
}
# Lista los servicios administrados de una maquina: "VIVO nombre.pid" o "MUERTO nombre.pid".
CMD_ESTADO='for f in resultados/pids/*.pid; do [ -e "$f" ] || continue; case "$f" in *.entrada.pid) continue;; esac; read -r p < "$f"; if kill -0 "$p" 2>/dev/null; then echo "VIVO ${f##*/}"; else echo "MUERTO ${f##*/}"; fi; done; true'
estado_servicios() { ejec "$1" "$CMD_ESTADO"; }
# Desde 205m05: hay algo escuchando en ip:puerto?
escuchando() { timeout 3 bash -c "</dev/tcp/$1/$2" 2>/dev/null; }
# Diferencia de reloj (ms) de la maquina $1 respecto de 205m05, a mitad del viaje de ida y vuelta.
desfase_ms() {
    local t0 t1 r
    if [[ "$1" == "$IP_205" ]]; then echo 0; return 0; fi
    t0=$(ahora_ms); r=$(ejec "$1" 'date +%s%3N'); t1=$(ahora_ms)
    echo $(( r - (t0 + t1) / 2 ))
}
verificar_sockets() {
    local ip
    for ip in "$IP_NUCLEO" "$IP_A" "$IP_B"; do
        ssh -S "$SSH_CTL/$ip" -O check "$USUARIO@$ip" >/dev/null 2>&1 || {
            error "Socket de control ssh no vivo para $ip. Abralo: ssh -M -S $SSH_CTL/$ip -o ControlPersist=6h -fN $USUARIO@$ip"; return 1; }
    done
}

# ---- Resumen de una corrida (todo sale de los archivos de la carpeta: sirve tambien para --solo-resumir) ----
# resumir <carpeta> <archivo_global|nada> <nombre_resumen_local>
resumir() {
    local base=$1 destino_global=$2 local_csv=$3
    local etiqueta id origen destino t_cero t_muerte t_esc parada arranque resta_emi resta prim
    local emitidas= sin_confirmar= invalidas= distintas= dup= perdidos= crit res validez=VALIDA motivo=
    local clientes pidc cumple=no vivos lect nueva fila f
    shopt -s nullglob
    etiqueta=$(basename "$base"); id=$(clave "$base/movimiento.txt" id_corrida)
    origen=$(clave "$base/movimiento.txt" origen); destino=$(clave "$base/movimiento.txt" destino)
    t_cero=$(clave "$base/movimiento.txt" t_cero_ms); t_muerte=$(clave "$base/movimiento.txt" t_muerte_ms)
    t_esc=$(clave "$base/movimiento.txt" t_escuchando_ms)
    parada=; arranque=
    if [[ "$t_cero" =~ ^[0-9]+$ && "$t_muerte" =~ ^[0-9]+$ ]]; then parada=$(( t_muerte - t_cero )); fi
    if [[ "$t_muerte" =~ ^[0-9]+$ && "$t_esc" =~ ^[0-9]+$ ]]; then arranque=$(( t_esc - t_muerte )); fi
    resta_emi=$(columna "$base/restablecimiento_emision.csv" restablecimiento_emision_ms)
    resta=$(columna "$base/restablecimiento.csv" restablecimiento_ms)
    prim=$(columna "$base/restablecimiento.csv" primera_fila_ms)
    # Reutiliza la logica de A1f: criticas del simulador (INVALIDA = nunca enviada) y registradas distintas (id_mensaje).
    crit=("$base"/simulador/criticas_*.csv); res=("$base"/simulador/resumen_*.csv)
    if (( ${#crit[@]} > 0 )); then
        read -r emitidas _ sin_confirmar invalidas < <(awk -F, -v ok=CONFIRMADO '{sub(/\r$/,"")} NR==1{for(i=1;i<=NF;i++) if($i=="resultado") k=i; next} NF>0{ if (k && $k=="INVALIDA") inv++; else { e++; if (k && $k==ok) c++; else s++ } } END{print e+0, c+0, s+0, inv+0}' "${crit[0]}")
        if [[ -s "$base/conteo_bd_criticas.csv" ]]; then
            distintas=$(awk -F, -v c=4 -v id="$id" '{sub(/\r$/,"")} FNR==1{next} FILENAME==ARGV[1]{cod[$6]=1; next} ($1==id && $2 in cod){n+=$c} END{print n+0}' "${crit[0]}" "$base/conteo_bd_criticas.csv")
        fi
    fi
    if [[ "$emitidas" =~ ^[0-9]+$ && "$distintas" =~ ^[0-9]+$ ]]; then perdidos=$(( emitidas - distintas )); fi
    if [[ -f "$base/conteo_bd_duplicados.csv" ]]; then dup=$(awk 'NR>1 && NF>0{n++} END{print n+0}' "$base/conteo_bd_duplicados.csv"); fi
    clientes=$(clave "$base/control.txt" clientes_sin_cambios); pidc=$(clave "$base/control.txt" pid_simulador_constante)
    vivos=$(clave "$base/control.txt" servicios_vivos_hasta_parada)
    lect=$(columna "$base/conteo_bd.csv" lecturas)
    # La ingesta nueva (destino) recibio > 0: alguna fila de su CSV de metricas con recibidas > 0.
    nueva=0
    for f in "$base/remoto/$destino"/ingesta-*.csv; do
        if [[ "$(awk -F, 'NR==1{for(i=1;i<=NF;i++) if($i=="recibidas") k=i; next} k && $k+0>0{n++} END{print n+0}' "$f")" -gt 0 ]]; then nueva=1; fi
    done
    # Validez: servicios vivos hasta la parada, resumen del simulador, movimiento con ingesta nueva activa y conteo de la BD.
    [[ "$vivos" == si ]] || motivo+='servicio_no_vivo;'
    (( ${#res[@]} > 0 )) || motivo+='sin_resumen_simulador;'
    [[ "$t_esc" =~ ^[0-9]+$ ]] || motivo+='sin_t_escuchando;'
    (( nueva == 1 )) || motivo+='ingesta_nueva_sin_recibidas;'
    [[ -n "$lect" ]] || motivo+='sin_conteo_bd;'
    [[ ! -e "$base/FALLIDA.txt" ]] || motivo+='FALLIDA.txt;'
    [[ -z "$motivo" ]] || validez="NO_VALIDA:$motivo"
    printf 'validez=%s\nservicios_vivos_hasta_parada=%s\nresumen_simulador=%s\nt_escuchando=%s\ningesta_nueva_recibio=%s\nconteo_bd_lecturas=%s\n' \
        "$validez" "${vivos:-}" "${#res[@]}" "${t_esc:-}" "$nueva" "${lect:-}" > "$base/validez.txt"
    # cumple_4a es aparte de la validez: restablecimiento por emision <= 30 s, 0 criticas perdidas y clientes sin cambios.
    if [[ "$validez" == VALIDA && "$resta_emi" =~ ^-?[0-9]+$ && "$perdidos" =~ ^-?[0-9]+$ ]]; then
        if (( resta_emi <= LIMITE_CUMPLE_MS && perdidos == 0 )) && [[ "$clientes" == si ]]; then cumple=si; fi
    fi
    fila="$etiqueta,$origen,$destino,$t_cero,$parada,$arranque,$resta_emi,$resta,$prim,$emitidas,$distintas,$dup,$perdidos,$sin_confirmar,$clientes,$pidc,$validez,$cumple"
    printf '%s\n%s\n' "$CABECERA" "$fila" > "$base/$local_csv"
    if [[ "$destino_global" != nada ]]; then
        [[ -s "$destino_global" ]] || printf '%s\n' "$CABECERA" > "$destino_global"
        printf '%s\n' "$fila" >> "$destino_global"
    fi
    shopt -u nullglob
    echo "$fila"
    [[ "$validez" == VALIDA ]]
}

# ---- Modo --solo-resumir ----
if [[ "${1:-}" == --solo-resumir ]]; then
    GLOBAL_V2="$BASE_EXP/${SERIE}_resumen_b_v2.csv"
    printf '%s\n' "$CABECERA" > "$GLOBAL_V2"
    shopt -s nullglob
    for dir in "$BASE_EXP/$SERIE"-r*; do
        [[ -f "$dir/movimiento.txt" ]] || continue
        resumir "$dir" "$GLOBAL_V2" resumen_b_v2.csv > /dev/null || true
    done
    echo "Escrito $GLOBAL_V2"; exit 0
fi

# ---- Modo --preparar ----
preparar() {
    local ip rol dir pack items d cmd ref h mal=0
    for ip in "${TODAS[@]}"; do
        dir=$(cfg_dir_de "$ip")
        if [[ -d "$dir" ]]; then echo "Config $dir ya existe: no se rehace"
        else bash scripts/config_por_host.sh "$CONFIG_BASE" "$dir" "$ip" "$IP_NUCLEO"; fi
    done
    verificar_sockets || exit 1
    # Paquete: solo lo ya compilado en 205m05 (no se compila en las otras maquinas).
    items=(scripts)
    for d in arquitectura-distribuida/*/build/install comun/build/install; do
        if [[ -d "$d" ]]; then items+=("$d"); fi
    done
    if [[ -f VERSION_GIT.txt ]]; then items+=(VERSION_GIT.txt); else echo 'AVISO: no hay VERSION_GIT.txt en proyecto/src'; fi
    pack=$(mktemp -d)/ami_b.tgz
    tar -czf "$pack" -C "$SRC" "${items[@]}"
    echo "Paquete: $(du -h "$pack" | cut -f1)"
    for ip in "$IP_NUCLEO" "$IP_A" "$IP_B"; do
        rol=$(rol_de "$ip")
        scp -q -o ControlPath="$SSH_CTL/$ip" "$pack" "$USUARIO@$ip:ami_b.tgz"
        ssh -n -S "$SSH_CTL/$ip" "$USUARIO@$ip" "mkdir -p ~/$DIR_REMOTO/resultados && tar -xzf ~/ami_b.tgz -C ~/$DIR_REMOTO && rm -f ~/ami_b.tgz && rm -rf ~/$DIR_REMOTO/$(basename "$(cfg_dir_de "$ip")")"
        scp -q -r -o ControlPath="$SSH_CTL/$ip" "$(cfg_dir_de "$ip")" "$USUARIO@$ip:$DIR_REMOTO/"
        echo "Copiado a $rol ($ip)"
    done
    rm -rf "$(dirname "$pack")"
    # Los mismos jars en todas partes: un sha256 de la lista de sha256 de los jars instalados.
    cmd='find arquitectura-distribuida comun -path "*/build/install/*" -name "*.jar" 2>/dev/null | LC_ALL=C sort | xargs sha256sum | sha256sum | cut -d" " -f1'
    ref=$(ejec "$IP_205" "$cmd")
    echo "jars 205m05 ($IP_205): $ref"
    for ip in "$IP_NUCLEO" "$IP_A" "$IP_B"; do
        h=$(ejec "$ip" "$cmd")
        if [[ "$h" == "$ref" ]]; then echo "jars $(rol_de "$ip") ($ip): iguales"; else echo "ERROR: jars distintos en $ip ($h)" >&2; mal=1; fi
    done
    (( mal == 0 )) || exit 1
    echo 'Preparacion completa.'
}

# ---- Modo --comprobar ----
comprobar() {
    local ip rol svc p out rango min max ocupados desf mal=0 servicios
    verificar_sockets || exit 1
    for ip in "${TODAS[@]}"; do
        rol=$(rol_de "$ip")
        [[ -d "$(cfg_dir_de "$ip")" ]] || { error "Falta $(cfg_dir_de "$ip"): ejecute --preparar"; exit 1; }
        echo "== $rol ($ip)"
        ejec "$ip" 'echo "hostname: $(hostname)"; java -version 2>&1 | head -n 1; echo "carga: $(cut -d" " -f1-3 /proc/loadavg)"; echo "who:"; who; true'
        out=$(ejec "$ip" 'java -version 2>&1 | head -n 1')
        if ! grep -q '"17' <<< "$out"; then echo "ERROR: $rol no tiene Java 17" >&2; mal=1; fi
        out=$(ejec "$ip" 'cat /proc/sys/net/ipv4/ip_local_port_range; echo ===; ss -ltn')
        rango=$(head -n 1 <<< "$out"); read -r min max <<< "$rango"
        ocupados=$(sed -n '/^===$/,$p' <<< "$out")
        echo "ip_local_port_range: $min $max"
        servicios=("${NUCLEO_SERVICIOS[@]}")
        if [[ "$ip" == "$IP_205" ]]; then servicios=(repositorio); fi
        if [[ "$ip" == "$IP_A" || "$ip" == "$IP_B" ]]; then servicios=(ingesta); fi
        for svc in "${servicios[@]}"; do
            p=$(puerto_servicio "$ip" "$svc")
            if (( p >= min && p <= max )); then echo "ERROR: puerto $p ($svc) en $rol cae en el rango efimero" >&2; mal=1; fi
            if grep -qE ":$p[[:space:]]" <<< "$ocupados"; then echo "ERROR: puerto $p ($svc) ya ocupado en $rol" >&2; mal=1; else echo "puerto $p ($svc): libre"; fi
        done
        out=$(estado_servicios "$ip")
        if grep -q VIVO <<< "$out"; then echo "ERROR: hay servicios administrados vivos en $rol" >&2; mal=1; fi
        desf=$(desfase_ms "$ip"); echo "desfase de reloj respecto de 205m05: $desf ms"
    done
    out=$(ss -ltn)
    if grep -qE ':5544[[:space:]]' <<< "$out"; then echo 'PostgreSQL escuchando en 5544'
    else echo 'ERROR: PostgreSQL no escucha en 5544 (205m05)' >&2; mal=1; fi
    if (( mal != 0 )); then error 'Comprobacion fallida'; exit 1; fi
    echo 'Comprobacion correcta.'
}

# ---- Una corrida ----
RUN= FALLO=0 SIM_PID= SONDA_PID= TERMINADO=0 APAGADO=0
# Espera que permite al trap actuar enseguida (sleep en segundo plano + wait).
dormir() { sleep "$1" & wait $! || true; }
fallar() { echo "FALLO $(date -Is): $*" | tee -a "$RUN/FALLIDA.txt" >&2; FALLO=1; }
# Detiene todo en las cuatro maquinas (ingesta primero, repositorio al final). Sin abortar: se usa al interrumpir.
apagar_todo() {
    local ip
    for ip in "$IP_B" "$IP_A" "$IP_NUCLEO" "$IP_205"; do
        if ! ciclo "$ip" detener_distribuida.sh >/dev/null 2>&1; then
            # Puede ser "Otra operacion en curso" (el trap llego en medio de un arranque): un reintento.
            dormir 5
            ciclo "$ip" detener_distribuida.sh >/dev/null 2>&1 || echo "AVISO: no se pudo detener en $ip"
        fi
    done
    APAGADO=1
}
# Al salir por cualquier camino sin haber terminado bien, apagar todo (idempotente).
salir() {
    trap '' INT TERM
    if (( TERMINADO == 0 && APAGADO == 0 )); then apagar_todo; fi
}
interrumpir() {
    trap '' INT TERM
    echo "INTERRUMPIDA $(date -Is)"
    if [[ -n "$SIM_PID" ]]; then kill "$SIM_PID" 2>/dev/null || true; fi
    if [[ -n "$SONDA_PID" ]]; then kill "$SONDA_PID" 2>/dev/null || true; fi
    wait 2>/dev/null || true
    apagar_todo
    echo SERIE_DETENIDA
    exit 143
}

# Arranca servicios en una maquina y comprueba desde 205m05 que escuchan.
arrancar_en() {
    local ip=$1; shift
    local svc p i ok
    ciclo "$ip" iniciar_distribuida.sh "$@" >> "$RUN/orquestacion.log" 2>&1 || { fallar "no arranco $* en $(rol_de "$ip")"; return 1; }
    for svc in "$@"; do
        [[ "$svc" != --* ]] || continue
        p=$(puerto_servicio "$ip" "$svc"); ok=0
        for i in 1 2 3; do if escuchando "$ip" "$p"; then ok=1; break; fi; dormir 1; done
        (( ok == 1 )) || { fallar "$svc no escucha en $ip:$p"; return 1; }
        echo "$svc escuchando en $ip:$p" >> "$RUN/orquestacion.log"
    done
}
# Copia logs y CSV de metricas de los servicios (los posteriores a la marca de inicio) a <run>/remoto/<rol>/.
recoger() {
    local ip=$1 rol dest
    rol=$(rol_de "$ip"); dest="$RUN/remoto/$rol"
    ejec "$ip" "rm -rf resultados/recoger_b && mkdir -p resultados/recoger_b && cp -r resultados/logs resultados/recoger_b/ 2>/dev/null; find resultados -maxdepth 1 -type f -name '*.csv' -newer resultados/.marca_b -exec cp {} resultados/recoger_b/ \\; ; cp resultados/orq_b.log resultados/recoger_b/ 2>/dev/null; true"
    rm -rf "$RUN/remoto/recoger_b" "$dest"
    if [[ "$ip" == "$IP_205" ]]; then cp -r "$SRC/resultados/recoger_b" "$RUN/remoto/recoger_b"
    else scp -q -r -o ControlPath="$SSH_CTL/$ip" "$USUARIO@$ip:$DIR_REMOTO/resultados/recoger_b" "$RUN/remoto/"; fi
    mv "$RUN/remoto/recoger_b" "$dest"
}
hash_clientes() {
    sha256sum "$CFG_205/simulador-distribuida.cfg" "$CFG_205/sonda.cfg"
    sha256sum simulador-ami/build/install/simulador-ami/lib/*.jar
}
info_maquina() {
    local ip=$1
    echo "--- $(rol_de "$ip") ($ip)"
    ejec "$ip" 'echo "hostname: $(hostname)"; echo "uptime: $(uptime)"; echo "who:"; who; echo "version: $(cat VERSION_GIT.txt 2>/dev/null || echo desconocida)"; true' || echo 'no se pudo leer'
    echo "desfase_reloj_ms: $(desfase_ms "$ip")"
}

# ejecutar <etiqueta> <ip_origen> <ip_destino> <duracion> <mover_en> <sonda> <global|nada>
ejecutar() {
    local etiqueta=$1 ip_o=$2 ip_d=$3 duracion=$4 mover=$5 sonda=$6 glob=$7
    local id="$etiqueta-b" ip t_sim t_cero t_muerte t_esc codigo vivos_ok=si pid_ini= pid_fin= p_reg out n p destino_global=nada
    RUN="$BASE_EXP/$etiqueta"; FALLO=0
    if [[ -s "$RUN/resumen_b.csv" ]] && grep -q ',VALIDA,' "$RUN/resumen_b.csv"; then echo "OMITIDO $etiqueta (ya VALIDA)"; return 0; fi
    # Una corrida anterior no VALIDA se aparta (carpeta y outbox) para repetirla con la misma etiqueta.
    local sufijo; sufijo=fallida_$(date +%H%M%S)
    if [[ -e "$RUN" ]]; then mv "$RUN" "$RUN.$sufijo"; echo "Carpeta anterior movida a $RUN.$sufijo"; fi
    if [[ -e "outbox/$id" ]]; then mv "outbox/$id" "outbox/$id.$sufijo"; fi
    mkdir -p "$RUN/simulador" "$RUN/sonda" "$RUN/remoto"
    : > "$RUN/orquestacion.log"
    echo "INICIO $(date -Is) $etiqueta $(rol_de "$ip_o") -> $(rol_de "$ip_d")"
    p_reg=$(puerto_servicio "$IP_NUCLEO" registro)
    SIM=(bash scripts/iniciar_simulador.sh distribuida
        --Simulador.Modo=replay --Simulador.Semilla=42 --Simulador.Factor=30 "--Simulador.DuracionSeg=$duracion"
        --Simulador.Desde=2025-01-31 --Simulador.Hasta=2025-02-02 --Simulador.Transformadores=todos --Simulador.Terminal=false
        --Simulador.TerminalesCampo=2 --Simulador.TerminalCadenciaTicks=10 --Simulador.ProbCritico=0.0
        "--Simulador.EventosProgramados=$EVENTOS" "--Dataset.Carpeta=$DATASET" "--Indice.Carpeta=$INDICE"
        --Fallos.Perdida=0.0 --Fallos.PerderAck=0.0 --Fallos.CorteInicioSeg=0 --Fallos.CorteSeg=0
        "--Simulador.IdCorrida=$id" --Simulador.Outbox=outbox "--Resultados.Carpeta=$RUN/simulador")
    PROBE=(bash scripts/iniciar_sonda.sh "--Sonda.IdCorrida=$id" "--Sonda.CarpetaSalida=$RUN/sonda" "--Sonda.DuracionSeg=$sonda"
        --Sonda.Operadores=30 --Cliente.Modo=registro "--Registro.Proxy=RegistroServicios:tcp -h $IP_NUCLEO -p $p_reg")
    {
        echo "fecha=$(date -Is)"; echo "serie=$SERIE"; echo "etiqueta=$etiqueta"; echo "id_corrida=$id"
        echo "origen=$(rol_de "$ip_o") ($ip_o)"; echo "destino=$(rol_de "$ip_d") ($ip_d)"
        echo "registro=$IP_NUCLEO (nucleo) repositorio=$IP_205"
        echo "duracion_s=$duracion mover_en_s=$mover drenar_s=$DRENAR sonda_s=$sonda umbral_hueco_ms=$UMBRAL_HUECO_MS"
        echo "version_local=$(cat VERSION_GIT.txt 2>/dev/null || echo desconocida)"
        for ip in "${TODAS[@]}"; do info_maquina "$ip"; done
        printf 'comando_simulador='; printf '%q ' "${SIM[@]}"; printf '\n'
        if (( sonda > 0 )); then printf 'comando_sonda='; printf '%q ' "${PROBE[@]}"; printf '\n'; fi
    } > "$RUN/parametros.txt" 2>&1
    # Paso 0: marca de inicio en cada maquina (para recoger solo los CSV de esta corrida) y nada vivo.
    for ip in "${TODAS[@]}"; do
        ejec "$ip" 'mkdir -p resultados && touch resultados/.marca_b'
        out=$(estado_servicios "$ip" || true)
        if grep -q VIVO <<< "$out"; then fallar "hay servicios vivos en $(rol_de "$ip") antes de empezar"; fi
    done
    # 1. limpiar la base
    if (( FALLO == 0 )); then
        AMI_LIMPIAR_CONFIRMA="${AMI_BD_URL##*/}" bash scripts/limpiar_bd.sh >> "$RUN/orquestacion.log" 2>&1 || fallar 'limpiar_bd.sh'
    fi
    # 2. arranque en orden: registro, repositorio, resto del nucleo, ingesta de origen
    if (( FALLO == 0 )); then arrancar_en "$IP_NUCLEO" registro || true; fi
    if (( FALLO == 0 )); then arrancar_en "$IP_205" --jdbc repositorio || true; fi
    if (( FALLO == 0 )); then arrancar_en "$IP_NUCLEO" cola estado-red acceso procesador-eventos || true; fi
    if (( FALLO == 0 )); then arrancar_en "$ip_o" --jdbc ingesta || true; fi
    # 3. hashes de los clientes (antes)
    hash_clientes > "$RUN/clientes.txt" 2>&1 || fallar 'no se pudo calcular el hash de los clientes'
    # 4. sonda y simulador en 205m05
    if (( FALLO == 0 && sonda > 0 )); then
        : > "$RUN/sonda.log"
        AMI_CONFIG_DIR="$CFG_205" "${PROBE[@]}" > "$RUN/sonda.log" 2>&1 & SONDA_PID=$!
        n=0
        until [[ "$(cat "$RUN/sonda.log" 2>/dev/null || true)" == *" operadores suscritos; midiendo "* ]]; do
            if ! vivo "$SONDA_PID" || (( n >= 60 )); then fallar 'la sonda no confirmo suscripciones'; break; fi
            dormir 1; n=$((n+1))
        done
    fi
    if (( FALLO == 0 )); then
        : > "$RUN/simulador.log"
        AMI_CONFIG_DIR="$CFG_205" "${SIM[@]}" > "$RUN/simulador.log" 2>&1 & SIM_PID=$!
        echo "pid_simulador_lanzado=$SIM_PID" > "$RUN/control.txt"
        # El cero del simulador es su primera linea de log (ya cargo el indice y emite), como en inyectar_caida.sh.
        n=0
        until [[ -s "$RUN/simulador.log" ]]; do
            if ! vivo "$SIM_PID" || (( n >= 600 )); then fallar 'el simulador no arranco'; break; fi
            dormir 0.2; n=$((n+1))
        done
    fi
    # 5. movimiento a los MOVER_EN segundos
    if (( FALLO == 0 )); then
        t_sim=$(ahora_ms)
        pid_ini=$(pgrep -of -- "Simulador.IdCorrida=$id" || true)
        while (( $(ahora_ms) - t_sim < mover * 1000 )); do dormir 0.2; done
        t_cero=$(ahora_ms)
        ciclo "$ip_o" detener_distribuida.sh >> "$RUN/orquestacion.log" 2>&1 || fallar 'no se detuvo la ingesta de origen'
        t_muerte=$(ahora_ms)
        ciclo "$ip_d" iniciar_distribuida.sh --jdbc ingesta >> "$RUN/orquestacion.log" 2>&1 || fallar 'no arranco la ingesta de destino'
        t_esc=$(ahora_ms)
        {
            echo "id_corrida=$id"; echo "origen=$(rol_de "$ip_o")"; echo "destino=$(rol_de "$ip_d")"
            echo "t_sim_ms=$t_sim"; echo "t_cero_ms=$t_cero"; echo "t_muerte_ms=$t_muerte"
            if (( FALLO == 0 )); then echo "t_escuchando_ms=$t_esc"; fi
        } > "$RUN/movimiento.txt"
        p=$(puerto_servicio "$ip_d" ingesta)
        if (( FALLO == 0 )) && ! escuchando "$ip_d" "$p"; then fallar "la ingesta de destino no escucha en $ip_d:$p"; fi
        pid_fin=$(pgrep -of -- "Simulador.IdCorrida=$id" || true)
    fi
    # 6. esperar simulador y sonda, drenar
    if [[ -n "$SIM_PID" ]]; then
        codigo=0; wait "$SIM_PID" || codigo=$?
        (( codigo == 0 )) || fallar "el simulador termino con codigo $codigo"
        SIM_PID=
    fi
    if [[ -n "$SONDA_PID" ]]; then
        codigo=0; wait "$SONDA_PID" || codigo=$?
        (( codigo == 0 )) || fallar "la sonda termino con codigo $codigo"
        SONDA_PID=
    fi
    if (( FALLO == 0 )); then dormir "$DRENAR"; fi
    {
        if [[ -n "$pid_ini" && "$pid_ini" == "$pid_fin" ]]; then echo 'pid_simulador_constante=si'; else echo 'pid_simulador_constante=no'; fi
        echo "pid_simulador_inicio=$pid_ini"; echo "pid_simulador_despues_del_movimiento=$pid_fin"
    } >> "$RUN/control.txt"
    hash_clientes > "$RUN/clientes_despues.txt" 2>&1 || true
    if diff -q "$RUN/clientes.txt" "$RUN/clientes_despues.txt" >/dev/null 2>&1; then echo 'clientes_sin_cambios=si' >> "$RUN/control.txt"
    else echo 'clientes_sin_cambios=no' >> "$RUN/control.txt"; fi
    # Todos los servicios vivos hasta la parada: nucleo 5, repositorio 1, ingesta de destino 1, origen 0 (detenida a proposito).
    for ip in "$IP_NUCLEO" "$IP_205" "$ip_d"; do
        out=$(estado_servicios "$ip" || true)
        echo "estado_$(rol_de "$ip"): $(tr '\n' ' ' <<< "$out")" >> "$RUN/control.txt"
        if grep -q MUERTO <<< "$out"; then vivos_ok=no; fi
    done
    n=$(estado_servicios "$IP_NUCLEO" | grep -c VIVO || true)
    (( n == ${#NUCLEO_SERVICIOS[@]} )) || vivos_ok=no
    n=$(estado_servicios "$ip_d" | grep -c VIVO || true)
    (( n == 1 )) || vivos_ok=no
    n=$(estado_servicios "$ip_o" | grep -c VIVO || true)
    (( n == 0 )) || vivos_ok=no
    echo "servicios_vivos_hasta_parada=$vivos_ok" >> "$RUN/control.txt"
    # 7. parada: ingesta de destino, nucleo, repositorio; luego recoger logs y metricas
    # Si el movimiento fallo, el origen puede seguir vivo: detenerlo (idempotente).
    ciclo "$ip_o" detener_distribuida.sh >> "$RUN/orquestacion.log" 2>&1 || true
    ciclo "$ip_d" detener_distribuida.sh >> "$RUN/orquestacion.log" 2>&1 || fallar "no se detuvo $(rol_de "$ip_d")"
    ciclo "$IP_NUCLEO" detener_distribuida.sh >> "$RUN/orquestacion.log" 2>&1 || fallar 'no se detuvo el nucleo'
    ciclo "$IP_205" detener_distribuida.sh >> "$RUN/orquestacion.log" 2>&1 || fallar 'no se detuvo el repositorio'
    for ip in "${TODAS[@]}"; do recoger "$ip" || echo "AVISO: no se pudo recoger de $ip" >> "$RUN/orquestacion.log"; done
    # 8. mediciones (la base sigue intacta hasta el limpiar de la corrida siguiente)
    if [[ -n "$(clave "$RUN/movimiento.txt" t_cero_ms)" ]]; then
        t_cero=$(clave "$RUN/movimiento.txt" t_cero_ms); t_muerte=$(clave "$RUN/movimiento.txt" t_muerte_ms)
        bash scripts/conteo_bd.sh "$RUN/conteo_bd.csv" > "$RUN/conteo_bd.log" 2>&1 || echo "ADVERTENCIA: fallo conteo_bd.sh (vea $RUN/conteo_bd.log)"
        bash scripts/cronometraje_4a.sh "$id" "$t_cero" "$RUN/restablecimiento.csv" "$UMBRAL_HUECO_MS" > "$RUN/restablecimiento.log" 2>&1 \
            || echo "ADVERTENCIA: fallo cronometraje_4a.sh (vea $RUN/restablecimiento.log)"
        bash scripts/cronometraje_4a_emision.sh "$id" "$t_cero" "$t_muerte" "$RUN/restablecimiento_emision.csv" > "$RUN/restablecimiento_emision.log" 2>&1 \
            || echo "ADVERTENCIA: fallo cronometraje_4a_emision.sh (vea $RUN/restablecimiento_emision.log)"
        if (( sonda > 0 )) && [[ -s "$RUN/sonda/latencias_$id.csv" ]]; then
            bash scripts/cruce_receptores.sh --dataset "$DATASET" --inyecciones "$RUN/simulador/inyecciones_$id.csv" \
                --latencias "$RUN/sonda/latencias_$id.csv" --resumen "$RUN/sonda/resumen_$id.txt" \
                --salida "$RUN/cruce_receptores.csv" > "$RUN/cruce_receptores.log" 2>&1 \
                || echo "ADVERTENCIA: fallo cruce_receptores.sh (vea $RUN/cruce_receptores.log)"
        fi
    else
        fallar 'no hubo movimiento: no se midio'
        printf 'id_corrida=%s\n' "$id" > "$RUN/movimiento.txt"
    fi
    if [[ "$glob" == global ]]; then destino_global="$BASE_EXP/${SERIE}_resumen_b.csv"; fi
    resumir "$RUN" "$destino_global" resumen_b.csv || { echo "FALLO $(date -Is) $etiqueta: corrida no VALIDA (vea $RUN/validez.txt)"; return 1; }
    echo "FIN $(date -Is) $etiqueta"
}

# ---- Modo de ejecucion ----
MODO=serie
case "${1:-}" in
    --preparar) preparar; exit 0;;
    --comprobar) comprobar; exit 0;;
    --humo) MODO=humo;;
    "") ;;
    *) echo 'Uso: bash scripts/serie_b.sh [--preparar|--comprobar|--humo|--solo-resumir]'; exit 1;;
esac
[[ -n "${AMI_BD_CLAVE:-}" ]] || { error 'Exporte AMI_BD_CLAVE (nunca en archivos)'; exit 1; }
export AMI_BD_URL=${AMI_BD_URL:-jdbc:postgresql://localhost:5544/smartgrid}
export AMI_BD_USUARIO=${AMI_BD_USUARIO:-ami}
export AMI_BD_CLAVE
verificar_sockets || exit 1
for ip in "${TODAS[@]}"; do [[ -d "$(cfg_dir_de "$ip")" ]] || { error "Falta $(cfg_dir_de "$ip"): ejecute --preparar"; exit 1; }; done
[[ -e "$EVENTOS" ]] || { error "Falta el archivo de eventos programados $EVENTOS"; exit 1; }
GLOBAL="$BASE_EXP/${SERIE}_resumen_b.csv"
if [[ -s "$GLOBAL" && "$(head -n 1 "$GLOBAL" | tr -d '\r')" != "$CABECERA" ]]; then error "$GLOBAL tiene otro encabezado; use otra SERIE"; exit 1; fi
mkdir -p "$BASE_EXP"
trap interrumpir INT TERM
trap salir EXIT

if [[ "$MODO" == humo ]]; then
    echo "PID $$ ; humo $SERIE-humo (no cuenta)"
    # Sonda de 200 s (SONDA_HUMO) para probar los callbacks .64 -> .65 antes de la serie.
    ejecutar "$SERIE-humo" "$IP_A" "$IP_B" 240 90 "${SONDA_HUMO:-200}" nada || { apagar_todo; echo HUMO_FALLIDO; exit 1; }
    TERMINADO=1; echo HUMO_OK; exit 0
fi
echo "PID $$ ; serie $SERIE ; registro $IP_NUCLEO ; A=$IP_A B=$IP_B"
for (( r=1; r<=REPETICIONES; r++ )); do
    if (( r % 2 == 1 )); then ORIG=$IP_A; DEST=$IP_B; else ORIG=$IP_B; DEST=$IP_A; fi
    ejecutar "$SERIE-r$r" "$ORIG" "$DEST" "$DURACION" "$MOVER_EN" "$SONDA" global || { apagar_todo; echo SERIE_DETENIDA; exit 1; }
done
TERMINADO=1
echo SERIE_FINALIZADA
