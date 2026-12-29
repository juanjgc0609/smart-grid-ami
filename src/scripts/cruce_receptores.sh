#!/usr/bin/env bash
# Escenario 3: cruza, por evento, los receptores ESPERADOS con los que REALMENTE recibieron la notificacion.
#   bash scripts/cruce_receptores.sh --dataset datos-muestra/m1 \
#       --inyecciones resultados/inyecciones_<id>.csv --latencias resultados/latencias_<id>.csv \
#       --resumen resultados/resumen_<id>.txt [--salida cruce.csv] [--umbral-ms 5000]
# Compatible con mawk (205m05). Solo lee archivos; no toca la base ni el dataset grande.
#
# Fuentes independientes entre si:
#   - evento -> transformador y marca de emision: inyecciones_<id>.csv del simulador (ts_emision_ms).
#   - transformador -> zona: circuitos.csv y transformadores.csv del dataset.
#   - operador -> zonas: lo que cada sesion de la sonda dijo tener asignado (lineas "zonas=[...]" de resumen_<id>.txt).
#   - lo recibido: latencias_<id>.csv de la sonda (una fila por operador y cambio de estado).
# Una fila de latencias pertenece a un evento si coinciden transformerId y tsEmisionOrigen con ts_emision_ms.
# Limitacion: el enlace usa (transformador, ts_emision_ms); si dos eventos del mismo transformador comparten
# ts_emision_ms exacto, el segundo pisa al primero (se avisa en el resumen como "colisiones").
# Las filas sin evento (p. ej. el cambio a Normal al vencer la ventana, o un evento que no cambio el estado)
# se cuentan aparte como "filas sin evento".
set -euo pipefail

DATASET=""; INY=""; LAT=""; RES=""; SALIDA=""; UMBRAL=""
uso() {
    echo 'Uso: bash scripts/cruce_receptores.sh --dataset CARPETA --inyecciones ARCHIVO --latencias ARCHIVO --resumen ARCHIVO [--salida CSV] [--umbral-ms MS]'
    echo '  CSV por evento: orden,ts_emision_ms,meter_id,transformer_id,zona,codigo,esperados,recibidos,faltantes,inesperados,lat_min_ms,lat_p50_ms,lat_p95_ms,lat_max_ms,estado'
    echo '  --umbral-ms: si se da, el resumen compara el p95 global con ese valor (no hay valor por defecto).'
}
while (( $# > 0 )); do
    case "$1" in
        --dataset) DATASET=${2:?falta valor}; shift 2;;
        --inyecciones) INY=${2:?falta valor}; shift 2;;
        --latencias) LAT=${2:?falta valor}; shift 2;;
        --resumen) RES=${2:?falta valor}; shift 2;;
        --salida) SALIDA=${2:?falta valor}; shift 2;;
        --umbral-ms) UMBRAL=${2:?falta valor}; shift 2;;
        --help|-h) uso; exit 0;;
        *) echo "Argumento desconocido: $1" >&2; uso >&2; exit 1;;
    esac
done
[[ -n "$DATASET" && -n "$INY" && -n "$LAT" && -n "$RES" ]] || { uso >&2; exit 1; }
for f in "$DATASET/circuitos.csv" "$DATASET/transformadores.csv" "$INY" "$LAT" "$RES"; do
    [[ -s "$f" ]] || { echo "No existe o esta vacio: $f" >&2; exit 1; }
done
[[ -z "$UMBRAL" || "$UMBRAL" =~ ^[0-9]+$ ]] || { echo '--umbral-ms debe ser un entero' >&2; exit 1; }
[[ -n "$SALIDA" ]] || SALIDA="$(dirname "$LAT")/cruce_$(basename "$LAT" .csv | sed 's/^latencias_//').csv"
TMP="$SALIDA.tmp"
trap 'rm -f "$TMP"' EXIT

# Orden de los archivos: 1 circuitos, 2 transformadores, 3 resumen de la sonda, 4 inyecciones, 5 latencias.
awk -v salida="$TMP" -v umbral="$UMBRAL" -v RES="$RES" '
function recortar(s) { sub(/\r$/, "", s); gsub(/^ +| +$/, "", s); return s }
function ordenar(a, n,    i, j, v) { for (i = 2; i <= n; i++) { v = a[i]; j = i - 1; while (j >= 1 && a[j] > v) { a[j+1] = a[j]; j-- } a[j+1] = v } }
# Percentil por rango superior, igual que RegistroLatencias.percentil de la sonda.
function pct(a, n, p,    k) { k = int(p * n / 100); if (k < p * n / 100) k++; if (k < 1) k = 1; if (k > n) k = n; return a[k] }
FNR == 1 { fi++ }
fi == 1 && FNR > 1 { split($0, c, ","); zonaDeCirc[recortar(c[1])] = recortar(c[4]); next }
fi == 2 && FNR > 1 { split($0, c, ","); zonaTr[recortar(c[1])] = zonaDeCirc[recortar(c[2])]; next }
fi == 3 {
    # Linea de la sonda:  "  operador01 zonas=[Comuna 1 (...)] fotos=..."
    p = index($0, "zonas=[")
    if (p == 0) next
    linea = $0; sub(/^ +/, "", linea)
    op = linea; sub(/ .*/, "", op)
    z = substr($0, p + 7); z = substr(z, 1, index(z, "]") - 1)
    nzs = split(z, lz, ", ")
    for (k = 1; k <= nzs; k++) {
        zn = recortar(lz[k]); gsub(/,/, ";", zn)          # la sonda escribe las zonas sin comas en el CSV
        if (!((zn, op) in esperado)) { esperado[zn, op] = 1; nEsp[zn]++ }
    }
    nOper++
    next
}
fi == 4 && FNR > 1 {
    split($0, c, ",")
    ne++
    ts[ne] = recortar(c[3]); mt[ne] = recortar(c[5]); tr[ne] = recortar(c[6]); cod[ne] = recortar(c[8])
    zn = zonaTr[tr[ne]]; gsub(/,/, ";", zn); zon[ne] = zn
    if ((tr[ne], ts[ne]) in idx) colisiones++
    idx[tr[ne], ts[ne]] = ne
    next
}
fi == 5 && FNR > 1 {
    split($0, c, ",")
    op = recortar(c[1]); t = recortar(c[3]); marca = recortar(c[5]); lat = recortar(c[7]) + 0
    if (recortar(c[6]) + 0 > maxRecv) {                                # ultima recepcion de la sonda (cota inferior de su fin)
        maxRecv = recortar(c[6]) + 0
        maxRecvTxt = recortar(c[6])                                   # como texto, para imprimirla sin notacion cientifica
    }
    k = (t SUBSEP marca)
    if (!(k in idx)) { sinEvento++; next }
    e = idx[k]
    if ((e, op) in visto) { repetidas++; next }           # el mismo operador no cuenta dos veces por evento
    visto[e, op] = 1
    if ((zon[e], op) in esperado) { rec[e]++; nl[e]++; l[e, nl[e]] = lat; global[++ng] = lat }
    else inesperados[e]++
    next
}
END {
    if (nOper == 0) { print "El resumen de la sonda no trae lineas zonas=[...]: " RES > "/dev/stderr"; exit 1 }
    if (ne == 0) { print "No hay eventos en las inyecciones" > "/dev/stderr"; exit 1 }
    print "orden,ts_emision_ms,meter_id,transformer_id,zona,codigo,esperados,recibidos,faltantes,inesperados,lat_min_ms,lat_p50_ms,lat_p95_ms,lat_max_ms,estado" > salida
    for (e = 1; e <= ne; e++) {
        esp = nEsp[zon[e]] + 0; r = rec[e] + 0; ines = inesperados[e] + 0
        falt = esp - r
        n = nl[e] + 0
        mn = ""; p50 = ""; p95 = ""; mx = ""
        if (n > 0) {
            for (k = 1; k <= n; k++) tmp[k] = l[e, k]
            ordenar(tmp, n); mn = tmp[1]; p50 = pct(tmp, n, 50); p95 = pct(tmp, n, 95); mx = tmp[n]
        }
        if (zon[e] == "") estado = "SIN_ZONA"                 # el transformador no figura en la topologia
        else if (esp == 0) estado = "ZONA_SIN_OPERADORES"
        else if (r == 0 && ines == 0) estado = "SIN_NOTIFICACION"
        else if (falt == 0 && ines == 0) estado = "OK"
        else estado = "DIFIERE"
        printf "%d,%s,%s,%s,%s,%s,%d,%d,%d,%d,%s,%s,%s,%s,%s\n", e, ts[e], mt[e], tr[e], zon[e], cod[e], esp, r, falt, ines, mn, p50, p95, mx, estado >> salida
        cuenta[estado]++
        if (estado == "SIN_NOTIFICACION" && maxRecv > 0 && ts[e] + 0 > maxRecv) tardios++   # sin recepciones no se avisa
        totEsp += esp; totRec += r; totIne += ines
    }
    close(salida)
    print "Cruce de receptores (Escenario 3)"
    printf "Eventos: %d; OK: %d; SIN_NOTIFICACION: %d; DIFIERE: %d; ZONA_SIN_OPERADORES: %d; SIN_ZONA: %d\n", ne, cuenta["OK"], cuenta["SIN_NOTIFICACION"], cuenta["DIFIERE"], cuenta["ZONA_SIN_OPERADORES"], cuenta["SIN_ZONA"]
    printf "Operadores en el resumen de la sonda: %d\n", nOper
    printf "Receptores esperados: %d; recibidos: %d; faltantes: %d; inesperados (operador de otra zona): %d\n", totEsp, totRec, totEsp - totRec, totIne
    if (totEsp > 0) printf "Cobertura de receptores esperados: %.2f %%\n", 100 * totRec / totEsp
    if (colisiones > 0) printf "AVISO: %d eventos comparten transformador y ts_emision_ms con otro; el cruce los confunde\n", colisiones
    printf "Filas de latencias sin evento (cambio a Normal u otro): %d; repetidas (mismo operador y evento): %d\n", sinEvento + 0, repetidas + 0
    # Causa conocida de SIN_NOTIFICACION en los ultimos eventos: la sonda termino (Sonda.DuracionSeg) antes de la emision.
    if (tardios > 0) printf "AVISO: %d SIN_NOTIFICACION se emitieron despues de la ultima recepcion de la sonda (ts %s); si la sonda ya habia terminado no es un fallo del sistema: alargue Sonda.DuracionSeg\n", tardios, maxRecvTxt
    if (ng > 0) {
        ordenar(global, ng)
        printf "Latencia ms de los receptores correctos (n=%d): p50=%d p95=%d p99=%d max=%d\n", ng, pct(global, ng, 50), pct(global, ng, 95), pct(global, ng, 99), global[ng]
        if (umbral != "") printf "p95 frente al umbral %d ms: %s\n", umbral, (pct(global, ng, 95) <= umbral + 0 ? "CUMPLE" : "NO CUMPLE")
    } else print "Sin latencias de receptores correctos"
}
' "$DATASET/circuitos.csv" "$DATASET/transformadores.csv" "$RES" "$INY" "$LAT"

mv "$TMP" "$SALIDA"
echo "Escrito $SALIDA"
