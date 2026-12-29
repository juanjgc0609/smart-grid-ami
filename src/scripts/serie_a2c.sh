#!/usr/bin/env bash
# Escenario A2c (analitica anual con ingesta activa), para 205m05. En segundo plano:
#   nohup bash scripts/serie_a2c.sh > resultados/experimentos/serie_a2c_$(date +%Y%m%d).log 2>&1 &
# Cada corrida mantiene la ingesta en marcha (factor 30, 900 s, 30 operadores, 100 eventos criticos programados, distribuida,
# jdbc, 4 trabajadores de analitica) y dos casos:
#   a2c     = a los 60 s del simulador se lanza UNA analitica anual (lanzar_analitica_en.sh); se mide la latencia de la
#             sonda durante la ventana [t_lanzar, t_fin] de la analitica
#   control = misma ingesta SIN analitica; solo se marca t_lanzar (--solo-marcar) y la ventana es [t_lanzar, t_lanzar + D],
#             con D = media de paredMs de las a2c validas (se fija en la agregacion)
# Orden por defecto (alternado por pares): p1 control,a2c; p2 a2c,control; p3 control,a2c. Se cambia con CASOS="control-1 a2c-1 ...".
# Salidas: <etiqueta>/resumen_a2c.csv por corrida, resultados/experimentos/<SERIE>_resumen_a2c.csv (todas),
# <SERIE>_agregado_a2c.csv (percentiles juntando las filas de las corridas validas de cada caso) y <SERIE>_vmstat.log.
# Se detiene ante la primera corrida no VALIDA (SERIE_CONTINUAR_SI_INVALIDA=1 solo salta las invalidas).
# Reanudar con la misma SERIE omite las corridas cuyo validez.txt es VALIDA.
# --solo-resumir recalcula resumenes y agregado de carpetas ya existentes (escribe *_v2; no lanza nada).
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/distribuida_comun.sh"   # cd a proyecto/src, RUNTIME, vivo()

# ---- Variables (se pueden sobrescribir con el entorno) ----
CONFIG_DIR=${CONFIG_DIR:-$HOME/ami/config-a1f-8000}   # puertos 8000-8150 (bajo el rango efimero de 205m05)
DATASET=${DATASET:-$HOME/ami_datos/dataset_anual_completo}
INDICE=${INDICE:-$HOME/ami/indice}
CSV_TELEMETRIA=${CSV_TELEMETRIA:-$DATASET/telemetria_ami_piloto.csv}   # el que se saca de la cache con dd iflag=nocache
REFERENCIA=${REFERENCIA:-resultados/experimentos/s15-5a/analitica-distribuida-t4/r1}   # balances de la medicion 5a (4 trabajadores)
EVENTOS_INICIO=${EVENTOS_INICIO:-70}   # segundo del primer evento (la analitica empieza a los 60 s)
EVENTOS_PASO=${EVENTOS_PASO:-3}        # 100 eventos en 70..367 s: dentro de [t_lanzar, t_fin] (~60..485 s) con margen
EVENTOS_A2C=${EVENTOS_A2C:-$HOME/ami/eventos_a2c_f30_i${EVENTOS_INICIO}_p${EVENTOS_PASO}.csv}   # el nombre codifica los parametros (se reutiliza si existe)
SERIE=${SERIE:-a2c-$(date +%Y%m%d)}
DURACION=${DURACION:-900}              # Simulador.DuracionSeg
DRENAR=${DRENAR:-120}
MARGEN=${MARGEN:-60}
SONDA=${SONDA:-$(( DURACION + DRENAR + MARGEN ))}   # 1080 s: cubre simulador y drenaje
LANZAR_EN=${LANZAR_EN:-60}             # segundo (del simulador) en que se lanza la analitica
LIMITE_ANALITICA=${LIMITE_ANALITICA:-1500}
TRABAJADORES=4
FILAS_T=${FILAS_T:-960}
FILAS_C=${FILAS_C:-48}
EVENTOS_ESPERADOS=${EVENTOS_ESPERADOS:-100}
CASOS=${CASOS:-control-1 a2c-1 a2c-2 control-2 control-3 a2c-3}   # <caso>-<par>
ESPERAR_LOG=${ESPERAR_LOG:-}           # log de otra serie: esperar a que termine antes de empezar
ESPERAR_MAX_SEG=${ESPERAR_MAX_SEG:-7200}   # tope de esa espera; pasado, la serie aborta
REF_A2D_MS=${REF_A2D_MS:-426002}       # paredMs del control de A2d (analitica sin ingesta)
REF_5A_MS=${REF_5A_MS:-422902}         # paredMs medio de 5a con 4 trabajadores
D_PROV_MS=${D_PROV_MS:-$REF_5A_MS}     # D provisional SOLO para las columnas por corrida del control (la agregacion usa D real)
UMBRAL_P95_MS=5000
BASE_EXP=${BASE_EXP:-resultados/experimentos}   # solo lo cambia --solo-resumir
SUFIJO=
LOG_VMSTAT_PID=
# Encabezados (una sola definicion: la usan resumir y la comprobacion del CSV global).
CABECERA='etiqueta,caso,par,id_corrida,t_sync_ms,t_lanzar_ms,t_fin_ms,t_sim_fin_ms,ventana_s,paredMs,cpuMsTotal,trabajadores,trabajadoresOmitidos,filasTransformador,filasCircuito,filasSinCuadrar,tareasReasignadas,balances_ref_transformador,balances_ref_circuito,sonda_n_ventana,sonda_p50_ventana,sonda_p95_ventana,sonda_p99_ventana,sonda_max_ventana,sonda_p95_total,eventos_en_ventana,cruce_ok,receptores_esperados,receptores_recibidos,receptores_faltantes,receptores_inesperados,criticas_emitidas,criticas_registradas_distintas,duplicados,aceptados_simulador,lecturas_bd,lecturas_bd_menos_aceptados,lecturas_ventana,lecturas_ventana_por_s,persist_p95_ventana_ms,persist_p99_ventana_ms,validez,cumple_e3'
CABECERA_AGR='caso,n_corridas,D_ms,n_filas,p50,p95,p99,max,cumple_p95_5000,paredMs_media,paredMs_desv,dif_vs_a2d_ms,dif_vs_5a_ms,receptores_esperados,receptores_recibidos,cumple_e3'
CABECERA_V1=${CABECERA%,cumple_e3}   # cabecera de la primera version (42 columnas): permite migrar un CSV global antiguo

# ---- Utilidades ----
# Ultimo valor de la columna $2 del CSV $1 ("" si falta el archivo).
columna() {
    [[ -s "$1" ]] || return 0
    awk -F, -v c="$2" '{sub(/\r$/,"")} NR==1{for(i=1;i<=NF;i++) if($i==c) k=i; next} NF>0 && k{v=$k} END{print v}' "$1"
}
# Valor de una clave de analitica.txt.
clave() { grep -m1 "^$2=" "$1/analitica.txt" 2>/dev/null | cut -d= -f2- | tr ',' ';' || true; }
es_numero() { [[ "${1:-}" =~ ^[0-9]+$ ]]; }
base_de() { echo "$BASE_EXP/$SERIE-$1-p$2/distribuida/r1"; }
# La corrida es valida si la ultima linea de su validez es VALIDA.
es_valida() { [[ -f "$1/validez$SUFIJO.txt" && "$(tail -n 1 "$1/validez$SUFIJO.txt")" == VALIDA ]]; }
# Latencias (ms) de las filas de la sonda ($1) con tsEmisionOrigen en [$2, $3]; sin limites, todas.
latencias_ventana() {
    awk -F, -v d="${2:-}" -v h="${3:-}" '{sub(/\r$/,"")}
        NR==1{for(i=1;i<=NF;i++){ if($i=="tsEmisionOrigen") t=i; if($i=="latenciaMs") l=i } next}
        t && l && NF>0 { if ((d=="" || $t+0>=d+0) && (h=="" || $t+0<=h+0)) print $l }' "$1"
}
# Lee latencias por la entrada estandar y escribe "n,p50,p95,p99,max". Percentil por rango mas cercano (RegistroLatencias.percentil):
# k = ceil(p*n/100) = int((p*n+99)/100), 1-indexado, sobre los valores ordenados con sort -n.
percentiles() {
    sort -n | awk '{v[NR]=$1} END{ n=NR; if (n==0) { print "0,,,,"; exit }
        k50=int((50*n+99)/100); k95=int((95*n+99)/100); k99=int((99*n+99)/100)
        printf "%d,%s,%s,%s,%s\n", n, v[k50], v[k95], v[k99], v[n] }'
}
# Ejecuta la consulta de ventana (plantilla con marcadores validados) y deja el CSV en $4.
consulta_ventana() {
    local id=$1 desde=$2 hasta=$3 salida=$4 tmp lib=arquitectura-distribuida/repositorio/build/install/repositorio/lib
    [[ "$id" =~ ^[a-zA-Z0-9][a-zA-Z0-9._-]*$ && "$desde" =~ ^[0-9]{13}$ && "$hasta" =~ ^[0-9]{13}$ ]] || { error 'Marcadores invalidos para lecturas_ventana'; return 1; }
    if (( hasta <= desde )); then error 'La ventana de lecturas_ventana esta vacia'; return 1; fi
    tmp=$(mktemp)
    sed -e "s/__ID_CORRIDA__/$id/g" -e "s/__DESDE_MS__/$desde/g" -e "s/__HASTA_MS__/$hasta/g" \
        sql/consultas/lecturas_ventana.sql.plantilla > "$tmp"
    "${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "$lib/*" ami.comun.persistencia.ConsultaSqlMain "$tmp" "$salida" || { rm -f "$tmp"; return 1; }
    rm -f "$tmp"
}

# Criterio de validez: acumula motivos en MOTIVOS si el valor $2 no es el esperado $3.
MOTIVOS=
exigir() { [[ "$2" == "$3" ]] || MOTIVOS+=" $1=${2:-?}(esperado $3);"; }

# Escribe validez[SUFIJO].txt y la fila de resumen de una corrida (a2c o control).
resumir() {
    local etiqueta=$1 caso=$2 par=$3 base=$4 id=$5
    local t_sync t_lanzar t_fin t_sim_fin estado_an desde= hasta= ventana_s=
    local paredms cpu trab omit filas_t filas_c sin reasig bt= bc=
    local crit res emitidas= confirmadas= distintas= dup= acept= lect= resta=
    local lat="$base/sonda/latencias_$id.csv" s_n= s_p50= s_p95= s_p99= s_max= s_tot= stats
    local ev= cruce_n= cruce_ok= r_esp= r_rec= r_falt= r_ines= lv= lvs= pp95= pp99=
    shopt -s nullglob
    t_sync=$(clave "$base" t_sync_ms); t_lanzar=$(clave "$base" t_lanzar_ms)
    t_fin=$(clave "$base" t_fin_ms); t_sim_fin=$(clave "$base" t_sim_fin_ms)
    estado_an=$(tail -n 1 "$base/analitica.txt" 2>/dev/null || true)
    # Ventana: a2c = [t_lanzar, t_fin]; control = [t_lanzar, t_lanzar + D_PROV] (la agregacion recalcula la de la sonda con D real).
    if es_numero "$t_lanzar"; then
        desde=$t_lanzar
        if [[ "$caso" == a2c ]]; then
            if es_numero "$t_fin"; then hasta=$t_fin; fi
        else
            hasta=$(( t_lanzar + D_PROV_MS ))
        fi
    fi
    if [[ -n "$desde" && -n "$hasta" ]]; then ventana_s=$(awk -v d="$desde" -v h="$hasta" 'BEGIN{printf "%.1f", (h-d)/1000}'); fi
    # Analitica (solo a2c): lanzador_analitica.csv y CSV del maestro.
    paredms=; cpu=; trab=; filas_t=; filas_c=; sin=; reasig=; omit=
    if [[ "$caso" == a2c ]]; then
        local csv="$base/analitica/lanzador_analitica.csv" maestro=("$base"/servicios/analitica-maestro-*.csv)
        paredms=$(columna "$csv" paredMs); cpu=$(columna "$csv" cpuMsTotal); trab=$(columna "$csv" trabajadores)
        filas_t=$(columna "$csv" filasTransformador); filas_c=$(columna "$csv" filasCircuito)
        sin=$(columna "$csv" filasSinCuadrar); reasig=$(columna "$csv" tareasReasignadas)
        if (( ${#maestro[@]} > 0 )); then omit=$(columna "${maestro[0]}" trabajadoresOmitidos); fi
        bt=$(tail -n 1 "$base/comparacion_referencia_transformador.txt" 2>/dev/null || true)
        bc=$(tail -n 1 "$base/comparacion_referencia_circuito.txt" 2>/dev/null || true)
    else
        bt=no_aplica; bc=no_aplica
    fi
    # Sonda: filas con tsEmisionOrigen dentro de la ventana, y el total de la corrida.
    if [[ -s "$lat" ]]; then
        if [[ -n "$desde" && -n "$hasta" ]]; then
            stats=$(latencias_ventana "$lat" "$desde" "$hasta" | percentiles)
            IFS=, read -r s_n s_p50 s_p95 s_p99 s_max <<< "$stats"
        fi
        stats=$(latencias_ventana "$lat" | percentiles)
        s_tot=$(cut -d, -f3 <<< "$stats")
    fi
    # Eventos inyectados cuya emision cae en la ventana.
    local iny=("$base"/simulador/inyecciones_*.csv)
    if (( ${#iny[@]} > 0 )) && [[ -n "$desde" && -n "$hasta" ]]; then
        ev=$(awk -F, -v d="$desde" -v h="$hasta" '{sub(/\r$/,"")} NR==1{for(i=1;i<=NF;i++) if($i=="ts_emision_ms") k=i; next} NF>0 && k && $k+0>=d+0 && $k+0<=h+0{n++} END{print n+0}' "${iny[0]}")
    fi
    # Cruce de receptores: sumas por evento y estado OK en todos.
    if [[ -s "$base/cruce_receptores.csv" ]]; then
        read -r cruce_ok r_esp r_rec r_falt r_ines cruce_n < <(awk -F, '{sub(/\r$/,"")} NR==1{for(i=1;i<=NF;i++) c[$i]=i; next} NF>0{n++; if ($c["estado"]!="OK") mal++; e+=$c["esperados"]; r+=$c["recibidos"]; f+=$c["faltantes"]; x+=$c["inesperados"]} END{print (n>0 && mal==0 ? "SI" : "NO"), e+0, r+0, f+0, x+0, n+0}' "$base/cruce_receptores.csv")
    fi
    # Criticas (distribuida): emitidas validas, e id_mensaje distintos registrados para esta corrida y los codigos inyectados.
    crit=("$base"/simulador/criticas_*.csv); res=("$base"/simulador/resumen_*.csv)
    if (( ${#crit[@]} > 0 )); then
        # INVALIDA = nunca enviada: no cuenta como emitida.
        read -r emitidas confirmadas < <(awk -F, '{sub(/\r$/,"")} NR==1{for(i=1;i<=NF;i++) if($i=="resultado") k=i; next} NF>0{ if (!(k && $k=="INVALIDA")) { e++; if (k && $k=="CONFIRMADO") c++ } } END{print e+0, c+0}' "${crit[0]}")
        [[ ! -s "$base/conteo_bd_criticas.csv" ]] || distintas=$(awk -F, -v c=4 -v id="$id" '{sub(/\r$/,"")} FNR==1{next} FILENAME==ARGV[1]{cod[$6]=1; next} ($1==id && $2 in cod){n+=$c} END{print n+0}' "${crit[0]}" "$base/conteo_bd_criticas.csv")
    fi
    [[ ! -f "$base/conteo_bd_duplicados.csv" ]] || dup=$(awk 'NR>1 && NF>0{n++} END{print n+0}' "$base/conteo_bd_duplicados.csv")
    if (( ${#res[@]} > 0 )); then acept=$(columna "${res[0]}" aceptados); fi
    lect=$(columna "$base/conteo_bd.csv" lecturas)
    if es_numero "$lect" && es_numero "$acept"; then resta=$(( lect - acept )); fi
    # Lecturas persistidas en la ventana (consulta guardada por la serie en lecturas_ventana.csv).
    lv=$(columna "$base/lecturas_ventana.csv" lecturas_ventana); lvs=$(columna "$base/lecturas_ventana.csv" lecturas_ventana_por_s)
    pp95=$(columna "$base/lecturas_ventana.csv" persist_p95_ventana_ms); pp99=$(columna "$base/lecturas_ventana.csv" persist_p99_ventana_ms)
    # Validez: criterios comunes y del caso.
    MOTIVOS=
    [[ ! -e "$base/FALLIDA.txt" ]] || MOTIVOS+=' existe FALLIDA.txt;'
    [[ -s "$base/conteo_bd.csv" ]] || MOTIVOS+=' falta conteo_bd.csv;'
    exigir criticas_emitidas "$emitidas" "$EVENTOS_ESPERADOS"
    exigir criticas_registradas_distintas "$distintas" "$EVENTOS_ESPERADOS"
    exigir duplicados "$dup" 0
    # Validez = el experimento se ejecuto bien (hay cruce hecho, con una fila por evento). El RESULTADO del cruce (cruce_ok)
    # y la sonda NO deciden la validez: A2c mide justamente si el Escenario 3 se cumple (columna cumple_e3).
    exigir filas_cruce "$cruce_n" "$EVENTOS_ESPERADOS"
    if [[ "$caso" == a2c ]]; then
        exigir analitica "$estado_an" ANALITICA_OK
        exigir trabajadores "$trab" "$TRABAJADORES"
        exigir filasTransformador "$filas_t" "$FILAS_T"
        exigir filasCircuito "$filas_c" "$FILAS_C"
        exigir filasSinCuadrar "$sin" 0
        exigir tareasReasignadas "$reasig" 0
        exigir trabajadoresOmitidos "$omit" 0
        exigir eventos_en_ventana "$ev" "$EVENTOS_ESPERADOS"
    else
        exigir marca "$estado_an" MARCA_OK
    fi
    local validez=VALIDA
    [[ -z "$MOTIVOS" ]] || validez="INVALIDA:$MOTIVOS"
    # cumple_e3: el sistema cumple el Escenario 3 en la ventana (todos los receptores y p95 de la sonda <= umbral); dato, no validez.
    local cumple_e3=
    if [[ -n "$cruce_ok" ]] && es_numero "${s_p95%%.*}"; then
        if [[ "$cruce_ok" == SI ]] && (( ${s_p95%%.*} <= UMBRAL_P95_MS )); then cumple_e3=SI; else cumple_e3=NO; fi
    fi
    {
        echo "caso=$caso"
        echo "cumple_e3=$cumple_e3"
        echo "filas_cruce=$cruce_n"
        echo "estado_analitica=${estado_an:-(sin analitica.txt)}"
        echo "criticas_emitidas=$emitidas"
        echo "criticas_registradas_distintas=$distintas"
        echo "duplicados=$dup"
        echo "cruce_ok=$cruce_ok"
        echo "eventos_en_ventana=$ev"
        echo "balances_ref_transformador=$bt"
        echo "balances_ref_circuito=$bc"
        echo "$validez"
    } > "$base/validez$SUFIJO.txt"
    local fila="$etiqueta,$caso,$par,$id,$t_sync,$t_lanzar,$t_fin,$t_sim_fin,$ventana_s,$paredms,$cpu,$trab,$omit,$filas_t,$filas_c,$sin,$reasig,$bt,$bc,$s_n,$s_p50,$s_p95,$s_p99,$s_max,$s_tot,$ev,$cruce_ok,$r_esp,$r_rec,$r_falt,$r_ines,$emitidas,$distintas,$dup,$acept,$lect,$resta,$lv,$lvs,$pp95,$pp99,$validez,$cumple_e3"
    printf '%s\n%s\n' "$CABECERA" "$fila" > "$BASE_EXP/$etiqueta/resumen_a2c$SUFIJO.csv"
    [[ -s "$GLOBAL" ]] || printf '%s\n' "$CABECERA" > "$GLOBAL"
    # Si la corrida ya tenia fila (re-resumen al reanudar), se reemplaza en vez de duplicarla.
    if grep -q "^$etiqueta," "$GLOBAL"; then grep -v "^$etiqueta," "$GLOBAL" > "$GLOBAL.tmp" || true; mv "$GLOBAL.tmp" "$GLOBAL"; fi
    printf '%s\n' "$fila" >> "$GLOBAL"
    echo "$fila"
}

# Agregado por caso: junta las FILAS de la sonda de las corridas validas dentro de su ventana (no se promedian percentiles).
# a2c: ventana [t_lanzar, t_fin] de cada corrida. control: [t_lanzar, t_lanzar + D], D = media de paredMs de las a2c validas.
agregar() {
    local salida="$BASE_EXP/${SERIE}_agregado_a2c$SUFIJO.csv" c caso par base id tipo D= n_corr stats fila tmp
    local esp_tot rec_tot mal_tot mal esp rec cumple_e3 paredes=() ta tf desde hasta media desv dif_a2d dif_5a cumple
    tmp=$(mktemp)
    for c in $CASOS; do
        [[ "${c%-*}" == a2c ]] || continue
        base=$(base_de a2c "${c##*-}")
        if es_valida "$base"; then paredes+=("$(columna "$base/analitica/lanzador_analitica.csv" paredMs)"); fi
    done
    if (( ${#paredes[@]} > 0 )); then
        D=$(printf '%s\n' "${paredes[@]}" | awk '{s+=$1; n++} END{printf "%d", s/n + 0.5}')
    fi
    printf '%s\n' "$CABECERA_AGR" > "$salida"
    for tipo in control a2c; do
        : > "$tmp"; esp_tot=0; rec_tot=0; mal_tot=0
        n_corr=0
        for c in $CASOS; do
            [[ "${c%-*}" == "$tipo" ]] || continue
            par=${c##*-}; base=$(base_de "$tipo" "$par"); id="$SERIE-$tipo-p$par-distribuida-r1"
            es_valida "$base" || continue
            ta=$(clave "$base" t_lanzar_ms); es_numero "$ta" || continue
            if [[ "$tipo" == a2c ]]; then hasta=$(clave "$base" t_fin_ms)
            elif [[ -n "$D" ]]; then hasta=$(( ta + D ))
            else continue; fi
            es_numero "$hasta" || continue
            [[ -s "$base/sonda/latencias_$id.csv" ]] || continue
            latencias_ventana "$base/sonda/latencias_$id.csv" "$ta" "$hasta" >> "$tmp"
            n_corr=$(( n_corr + 1 ))
            # Receptores esperados y recibidos de la corrida completa y eventos con cruce distinto de OK.
            if [[ -s "$base/cruce_receptores.csv" ]]; then
                read -r mal esp rec < <(awk -F, '{sub(/\r$/,"")} NR==1{for(i=1;i<=NF;i++) c[$i]=i; next} NF>0{if ($c["estado"]!="OK") m++; e+=$c["esperados"]; r+=$c["recibidos"]} END{print m+0, e+0, r+0}' "$base/cruce_receptores.csv")
                esp_tot=$(( esp_tot + esp )); rec_tot=$(( rec_tot + rec )); mal_tot=$(( mal_tot + mal ))
            fi
        done
        stats=$(percentiles < "$tmp")
        media=; desv=; dif_a2d=; dif_5a=
        if [[ "$tipo" == a2c && ${#paredes[@]} -gt 0 ]]; then
            read -r media desv < <(printf '%s\n' "${paredes[@]}" | awk '{v[NR]=$1; s+=$1} END{m=s/NR; for(i=1;i<=NR;i++) q+=(v[i]-m)^2; printf "%.1f %s\n", m, (NR>1 ? sprintf("%.1f", sqrt(q/(NR-1))) : "")}')
            dif_a2d=$(awk -v m="$media" -v r="$REF_A2D_MS" 'BEGIN{printf "%.1f", m-r}')
            dif_5a=$(awk -v m="$media" -v r="$REF_5A_MS" 'BEGIN{printf "%.1f", m-r}')
        fi
        cumple=
        if (( n_corr > 0 )); then
            cumple=$(awk -F, -v p="$(cut -d, -f3 <<< "$stats")" -v u="$UMBRAL_P95_MS" 'BEGIN{print (p+0 <= u+0 ? "SI" : "NO")}')
        fi
        cumple_e3=
        if (( n_corr > 0 )); then if [[ "$cumple" == SI && $mal_tot -eq 0 ]]; then cumple_e3=SI; else cumple_e3=NO; fi; fi
        fila="$tipo,$n_corr,$D,$stats,$cumple,$media,$desv,$dif_a2d,$dif_5a,$esp_tot,$rec_tot,$cumple_e3"
        echo "$fila" >> "$salida"
        echo "$fila"
    done
    rm -f "$tmp"
    echo "Escrito $salida"
}

# Valida los casos pedidos (<caso>-<par>).
validar_casos() {
    local c
    for c in $CASOS; do
        [[ "${c%-*}" == control || "${c%-*}" == a2c ]] && natural "${c##*-}" || { error "Caso invalido en CASOS: $c (use control-N o a2c-N)"; exit 1; }
    done
}
validar_casos

# --solo-resumir: recalcula resumenes y agregado de carpetas ya existentes (SERIE en el entorno). No lanza nada ni comprueba puertos,
# PIDs ni credenciales; escribe *_v2 y no toca los originales. BASE_EXP (opcional) cambia la carpeta donde buscar.
if [[ "${1:-}" == --solo-resumir ]]; then
    SUFIJO=_v2
    GLOBAL="$BASE_EXP/${SERIE}_resumen_a2c_v2.csv"
    printf '%s\n' "$CABECERA" > "$GLOBAL"
    for c in $CASOS; do
        caso=${c%-*}; par=${c##*-}; base=$(base_de "$caso" "$par")
        [[ -d "$base" ]] || continue
        resumir "$SERIE-$caso-p$par" "$caso" "$par" "$base" "$SERIE-$caso-p$par-distribuida-r1" > /dev/null
    done
    echo "Escrito $GLOBAL"
    agregar
    exit 0
fi

BASE_EXP=resultados/experimentos   # experimento_ingesta.sh escribe siempre aqui
GLOBAL="$BASE_EXP/${SERIE}_resumen_a2c.csv"
export AMI_BD_URL=${AMI_BD_URL:-jdbc:postgresql://localhost:5544/smartgrid}
export AMI_BD_USUARIO=${AMI_BD_USUARIO:-ami}
if [[ -z "${AMI_BD_CLAVE:-}" ]]; then AMI_BD_CLAVE="$(cat "$HOME/pg_ami/credencial.txt")"; fi
export AMI_BD_CLAVE
export AMI_CLAVE=${AMI_CLAVE:-analista01}   # usuario analista del lanzador (clave = usuario en la semilla de demostracion)
export AMI_CONFIG_DIR="$CONFIG_DIR"

# ---- Comprobaciones previas estaticas ----
[[ -f "$CONFIG_DIR/registro.cfg" ]] || { error "Falta la configuracion en $CONFIG_DIR"; exit 1; }
[[ -f "$CONFIG_DIR/lanzador-analitica.cfg" ]] || { error "Falta $CONFIG_DIR/lanzador-analitica.cfg"; exit 1; }
[[ -f "$CONFIG_DIR/procesador-eventos.cfg" ]] || { error "Falta $CONFIG_DIR/procesador-eventos.cfg"; exit 1; }
[[ -n "$AMI_CLAVE" ]] || { error 'AMI_CLAVE vacia'; exit 1; }
[[ -f "$CSV_TELEMETRIA" ]] || { error "No existe $CSV_TELEMETRIA"; exit 1; }
[[ -x cliente-operador/build/install/cliente-operador/bin/lanzador-analitica ]] || { error 'Falta lanzador-analitica; ejecute ./gradlew installDist'; exit 1; }
[[ -d arquitectura-distribuida/repositorio/build/install/repositorio/lib ]] || { error 'Falta installDist del repositorio (ConsultaSqlMain)'; exit 1; }
[[ -s "$REFERENCIA/balances_bd_balance_transformador.csv" && -s "$REFERENCIA/balances_bd_balance_circuito.csv" ]] || {
    error "Faltan los balances de referencia en $REFERENCIA"; exit 1; }
# Guarda: ningun puerto de servicio puede caer en el rango efimero. RANGO_EFIMERO="min max" permite probarlo sin /proc.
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
# Un CSV global con otro encabezado mezclaria columnas. Con la cabecera de la primera version (sin cumple_e3) se conserva como
# .v1 y se empieza uno nuevo: las corridas ya hechas se re-resumen desde su evidencia al reanudar (ver ejecutar).
if [[ -s "$GLOBAL" && "$(head -n 1 "$GLOBAL" | tr -d '\r')" == "$CABECERA_V1" ]]; then
    mv "$GLOBAL" "$GLOBAL.v1"
    echo "CSV global con la cabecera antigua guardado como $GLOBAL.v1"
fi
if [[ -s "$GLOBAL" && "$(head -n 1 "$GLOBAL" | tr -d '\r')" != "$CABECERA" ]]; then
    error "$GLOBAL tiene otro encabezado; use otra SERIE"; exit 1
fi
# Eventos programados: se generan una vez con la ventana de normalizacion de la config en uso.
if [[ ! -e "$EVENTOS_A2C" ]]; then
    VENTANA_MS=$(sed -n 's/^Ami\.VentanaNormalizacionMs=\([0-9]*\).*/\1/p' "$CONFIG_DIR/procesador-eventos.cfg" | tr -d '\r' | head -n 1)
    [[ "$VENTANA_MS" =~ ^[0-9]+$ ]] || { error "No se encontro Ami.VentanaNormalizacionMs en $CONFIG_DIR/procesador-eventos.cfg"; exit 1; }
    bash scripts/generar_eventos_programados.sh --dataset "$DATASET" --por-zona 25 --factor 30 \
        --inicio-seg "$EVENTOS_INICIO" --paso-seg "$EVENTOS_PASO" --ventana-ms "$VENTANA_MS" --salida "$EVENTOS_A2C"
fi

# ---- Esperar a otra serie, si se pidio (la maquina es compartida: no se solapan series) ----
if [[ -n "$ESPERAR_LOG" ]]; then
    echo "Esperando a que termine la serie de $ESPERAR_LOG ..."
    inicio_espera=$SECONDS
    while :; do
        otros=$(pgrep -u "$(id -u)" -af 'scripts/serie_' 2>/dev/null | grep -v 'serie_a2c' || true)
        if [[ -f "$ESPERAR_LOG" ]] && grep -qE 'SERIE_(TERMINADA|FINALIZADA|DETENIDA)' "$ESPERAR_LOG" && [[ -z "$otros" ]]; then break; fi
        (( SECONDS - inicio_espera < ESPERAR_MAX_SEG )) || { error "La otra serie no termino en ${ESPERAR_MAX_SEG}s; no se lanza nada"; exit 1; }
        sleep 30
    done
    echo "La otra serie termino ($(date -Is))"
fi

# ---- Comprobaciones previas dinamicas (despues de la espera) ----
# Puertos de escucha (*.Endpoints) libres antes de empezar; sin ss se avisa y se sigue.
if command -v ss >/dev/null 2>&1; then
    LISTEN_ACTUAL=$(ss -ltn 2>/dev/null || true)   # una sola captura: evita SIGPIPE de "ss | grep -q" bajo pipefail
    for cfg in "$CONFIG_DIR"/*.cfg; do
        for p in $(grep -E '^[A-Za-z]+\.Endpoints=' "$cfg" | grep -oE -e '-p[[:space:]]+[0-9]+' | grep -oE '[0-9]+' || true); do
            if grep -qE ":$p[[:space:]]" <<< "$LISTEN_ACTUAL"; then error "El puerto $p ($cfg) ya esta ocupado; no se lanza nada"; exit 1; fi
        done
    done
    # Trabajadores: puertos base..base+TRABAJADORES-1 de Trabajador.Endpoints, saltando el del repositorio (como iniciar_distribuida.sh).
    endpoint_cfg "$CONFIG_DIR/analitica-trabajador.cfg" Trabajador; PUERTO_BASE=$((10#$PUERTO))
    endpoint_cfg "$CONFIG_DIR/repositorio.cfg" Repositorio; PUERTO_REPO=$((10#$PUERTO))
    for (( i=0; i<TRABAJADORES; i++ )); do
        p=$(( PUERTO_BASE + i ))
        if (( PUERTO_BASE <= PUERTO_REPO && p >= PUERTO_REPO )); then p=$(( p + 1 )); fi
        if grep -qE ":$p[[:space:]]" <<< "$LISTEN_ACTUAL"; then error "El puerto $p (trabajador $((i+1))) ya esta ocupado; no se lanza nada"; exit 1; fi
    done
else
    echo 'AVISO: no hay ss; no se comprueba que los puertos de escucha esten libres'
fi
[[ ! -d "$RUNTIME/.experimento" ]] || { error 'Ya hay un experimento en curso'; exit 1; }
shopt -s nullglob
for archivo in "$RUNTIME"/*.pid; do
    pid=; read -r pid < "$archivo" || true
    ! vivo "$pid" || { error "Hay un proceso administrado vivo: $archivo"; exit 1; }
done

ANTES="AMI_LIMPIAR_CONFIRMA=smartgrid bash scripts/limpiar_bd.sh && dd if=\"$CSV_TELEMETRIA\" iflag=nocache count=0 status=none"
# AMI_REP_DIR lo exporta experimento_ingesta.sh al gancho (ruta absoluta de la carpeta de la repeticion).
DESPUES='bash scripts/conteo_bd.sh "$AMI_REP_DIR/conteo_bd.csv" && bash scripts/conteo_bd.sh --balances "$AMI_REP_DIR/balances_bd.csv"'

# vmstat de toda la serie (CPU, memoria y E/S cada 5 s con marca de hora).
if command -v vmstat >/dev/null 2>&1; then
    vmstat -t 5 >> "$BASE_EXP/${SERIE}_vmstat.log" 2>&1 &
    LOG_VMSTAT_PID=$!
else
    echo 'AVISO: no hay vmstat; no se guarda el registro de recursos'
fi
parar_vmstat() { [[ -z "$LOG_VMSTAT_PID" ]] || kill "$LOG_VMSTAT_PID" 2>/dev/null || true; LOG_VMSTAT_PID=; }

# SIGINT/SIGTERM sobre la serie: detener el orquestador y el lanzador de analitica hijos (el orquestador apaga sus servicios).
# A mano: kill <PID de la serie>; si quedan servicios, bash scripts/detener_distribuida.sh.
EXP_PID= LAN_PID=
interrumpir() {
    trap '' INT TERM
    echo "INTERRUMPIDA $(date -Is)"
    [[ -z "$LAN_PID" ]] || kill "$LAN_PID" 2>/dev/null || true
    [[ -z "$EXP_PID" ]] || kill "$EXP_PID" 2>/dev/null || true
    wait "$EXP_PID" 2>/dev/null || true
    parar_vmstat
    echo SERIE_DETENIDA
    exit 143
}
trap interrumpir INT TERM
trap parar_vmstat EXIT

# Comparacion de balances con la referencia (5a, 4 trabajadores); solo informativa: una diferencia es un hallazgo.
comparar() {
    local base=$1 tipo codigo
    for tipo in transformador circuito; do
        codigo=0
        bash scripts/comparar_balances.sh "$REFERENCIA/balances_bd_balance_$tipo.csv" "$base/balances_bd_balance_$tipo.csv" \
            > "$base/comparacion_referencia_$tipo.txt" 2>&1 || codigo=$?
        echo "comparar con la referencia ($tipo): salida $codigo ($(tail -n 1 "$base/comparacion_referencia_$tipo.txt"))"
    done
}

# Ejecuta un caso (control|a2c) del par dado. Devuelve 1 si hay que detener la serie.
ejecutar() {
    local caso=$1 par=$2 etiqueta base id codigo=0 marcar=()
    etiqueta="$SERIE-$caso-p$par"
    base="$BASE_EXP/$etiqueta/distribuida/r1"
    id="$etiqueta-distribuida-r1"
    # Reanudar: una carpeta que ya existe NO se vuelve a ejecutar; si tiene validez.txt se re-resume con los criterios actuales
    # (el validez.txt anterior se guarda como validez_v1.txt). Sin validez.txt hace falta revision manual.
    if [[ -e "$BASE_EXP/$etiqueta" ]]; then
        if [[ ! -f "$base/validez.txt" ]]; then echo "ERROR: $BASE_EXP/$etiqueta existe sin validez.txt: revise a mano (o use otra SERIE)"; return 1; fi
        [[ -e "$base/validez_v1.txt" ]] || cp "$base/validez.txt" "$base/validez_v1.txt"
        echo "RE-RESUMEN $etiqueta (carpeta existente; no se vuelve a ejecutar)"
        resumir "$etiqueta" "$caso" "$par" "$base" "$id" > /dev/null
        if [[ "$(tail -n 1 "$base/validez.txt")" != VALIDA ]]; then
            echo "INVALIDA $etiqueta: $(tail -n 1 "$base/validez.txt")"
            [[ "${SERIE_CONTINUAR_SI_INVALIDA:-0}" == 1 ]] || return 1
        fi
        return 0
    fi
    [[ "$caso" != control ]] || marcar=(--solo-marcar)
    echo "INICIO $(date -Is) $etiqueta"
    bash scripts/lanzar_analitica_en.sh --carpeta "$base" --lanzar-en "$LANZAR_EN" --trabajadores "$TRABAJADORES" \
        ${marcar[@]+"${marcar[@]}"} --plazo 1800 --limite "$LIMITE_ANALITICA" &
    LAN_PID=$!
    bash scripts/experimento_ingesta.sh --destino distribuida --modo jdbc --etiqueta "$etiqueta" \
        --repeticiones 1 --trabajadores "$TRABAJADORES" --operadores 30 --sonda "$SONDA" --drenar "$DRENAR" --al-fallar abortar \
        --antes-de-cada-rep "$ANTES" --despues-de-cada-rep "$DESPUES" -- \
        --Simulador.Modo=replay --Simulador.Semilla=42 --Simulador.Factor=30 \
        --Simulador.DuracionSeg="$DURACION" --Simulador.Desde=2025-01-31 --Simulador.Hasta=2025-02-02 \
        --Simulador.Transformadores=todos --Simulador.Terminal=false --Simulador.TerminalesCampo=2 \
        --Simulador.TerminalCadenciaTicks=10 --Simulador.ProbCritico=0.0 --Simulador.EventosProgramados="$EVENTOS_A2C" \
        --Dataset.Carpeta="$DATASET" --Indice.Carpeta="$INDICE" \
        --Fallos.Perdida=0.0 --Fallos.PerderAck=0.0 --Fallos.CorteInicioSeg=0 --Fallos.CorteSeg=0 &
    EXP_PID=$!
    wait "$EXP_PID" || codigo=$?
    EXP_PID=
    if (( codigo != 0 )) && kill -0 "$LAN_PID" 2>/dev/null; then kill "$LAN_PID" 2>/dev/null || true; fi
    wait "$LAN_PID" || echo "ADVERTENCIA: el lanzador de analitica termino con error (vea $base/analitica.txt)"
    LAN_PID=
    if (( codigo != 0 )) || [[ -e "$base/FALLIDA.txt" || ! -s "$base/conteo_bd.csv" ]]; then
        echo "FALLO $(date -Is) $etiqueta (salida $codigo): evidencia ausente o corrida fallida"; return 1
    fi
    # Con la base aun intacta (la limpieza ocurre al inicio de la siguiente corrida).
    local t_lanzar t_fin desde= hasta=
    t_lanzar=$(clave "$base" t_lanzar_ms); t_fin=$(clave "$base" t_fin_ms)
    if es_numero "$t_lanzar"; then
        desde=$t_lanzar
        if [[ "$caso" == a2c ]]; then hasta=$t_fin; else hasta=$(( t_lanzar + D_PROV_MS )); fi
    fi
    if [[ -n "$desde" ]] && es_numero "$hasta"; then
        consulta_ventana "$id" "$desde" "$hasta" "$base/lecturas_ventana.csv" > "$base/lecturas_ventana.log" 2>&1 \
            || echo "ADVERTENCIA: fallo la consulta de ventana (vea $base/lecturas_ventana.log)"
    else
        echo "ADVERTENCIA: sin ventana (t_lanzar_ms/t_fin_ms ausentes); no se consulta lecturas_ventana"
    fi
    bash scripts/cruce_receptores.sh --dataset "$DATASET" --inyecciones "$base/simulador/inyecciones_$id.csv" \
        --latencias "$base/sonda/latencias_$id.csv" --resumen "$base/sonda/resumen_$id.txt" \
        --salida "$base/cruce_receptores.csv" > "$base/cruce_receptores.log" 2>&1 \
        || echo "ADVERTENCIA: fallo cruce_receptores.sh (vea $base/cruce_receptores.log)"
    [[ "$caso" != a2c ]] || comparar "$base"
    resumir "$etiqueta" "$caso" "$par" "$base" "$id"
    if [[ "$(tail -n 1 "$base/validez.txt")" != VALIDA ]]; then
        echo "INVALIDA $etiqueta: $(tail -n 1 "$base/validez.txt")"
        [[ "${SERIE_CONTINUAR_SI_INVALIDA:-0}" == 1 ]] || return 1
    fi
    echo "FIN $(date -Is) $etiqueta"
}

echo "PID $$ ; serie $SERIE ; config $CONFIG_DIR ; eventos $EVENTOS_A2C ; casos $CASOS"
for c in $CASOS; do
    ejecutar "${c%-*}" "${c##*-}" || { echo SERIE_DETENIDA; exit 1; }
done
agregar
echo SERIE_FINALIZADA
