#!/usr/bin/env bash
# Copia el resumen existente; no calcula tasas, percentiles ni promedios.
set -euo pipefail
SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
[[ $# == 1 && "$1" =~ ^[a-zA-Z0-9][a-zA-Z0-9._-]*$ ]] || {
    echo 'Uso: bash scripts/resumen_experimento.sh <etiqueta>' >&2; exit 1;
}
BASE="$SRC/resultados/experimentos/$1"
[[ -d "$BASE" ]] || { echo "No existe $BASE" >&2; exit 1; }
TMP=$(mktemp -d)
trap 'rm -f "$TMP/lista" "$TMP/resumen" "$TMP/conteos"; rmdir "$TMP"' EXIT
shopt -s nullglob
for destino in monolito distribuida; do
    # sort -V: orden numerico (r1, r2, ..., r10)
    mapfile -t carpetas < <(printf '%s\n' "$BASE/$destino"/r* | sort -V)
    for carpeta in ${carpetas[@]+"${carpetas[@]}"}; do
        [[ -d "$carpeta" && "${carpeta##*/}" =~ ^r[0-9]+$ ]] || continue
        archivos=("$carpeta/simulador/"resumen_*.csv)
        (( ${#archivos[@]} <= 1 )) || { echo "Mas de un resumen: $carpeta" >&2; exit 1; }
        archivo=${archivos[0]:-}
        # Las fallidas tambien tienen una fila: sin resumen, celdas vacias.
        estado=ok; [[ ! -f "$carpeta/FALLIDA.txt" ]] || estado=FALLIDA
        printf '%s\t%s\t%s\t%s\n' "$destino" "${carpeta##*/}" "$archivo" "$estado" >> "$TMP/lista"
    done
done
[[ -s "$TMP/lista" ]] || { echo 'No hay repeticiones para resumir' >&2; exit 1; }
awk -F '\t' '
    {
        destinos[NR]=$1; reps[NR]=$2; archivos[NR]=$3; estados[NR]=$4; cuenta[$1,$4]++
        if ($3 == "") next
        if ((getline cabecera < $3) <= 0) { print "Resumen vacio: " $3 > "/dev/stderr"; fallo=1; next }
        sub(/\r$/, "", cabecera); n=split(cabecera,h,",")
        for (i=1;i<=n;i++) {
            # destino ya esta en las primeras dos columnas, con su nombre original.
            if (h[i] != "destino" && !(h[i] in vistas)) { vistas[h[i]]=1; columnas[++nc]=h[i] }
            nombres[NR,i]=h[i]
        }
        ancho[NR]=n
        if ((getline fila < $3) <= 0) { print "Falta fila: " $3 > "/dev/stderr"; fallo=1 }
        sub(/\r$/, "", fila); nv=split(fila,v,",")
        if (nv != n) { print "Fila incompatible: " $3 > "/dev/stderr"; fallo=1 }
        for (i=1;i<=n;i++) valores[NR,h[i]]=v[i]
        if ((getline otra < $3) > 0) { print "Mas de una fila: " $3 > "/dev/stderr"; fallo=1 }
        close($3)
        if (valores[NR,"destino"] != destinos[NR]) { print "Destino incompatible: " $3 > "/dev/stderr"; fallo=1 }
    }
    END {
        if (fallo) exit 1
        printf "destino,repeticion,estado"
        for (j=1;j<=nc;j++) printf ",%s", columnas[j]
        printf "\n"
        for (r=1;r<=NR;r++) {
            printf "%s,%s,%s", destinos[r],reps[r],estados[r]
            for (j=1;j<=nc;j++) printf ",%s", valores[r,columnas[j]]
            printf "\n"
        }
        # Conteos por destino: van a stderr y se muestran tras escribir el CSV.
        for (d=1; d<=2; d++) {
            n = (d==1) ? "monolito" : "distribuida"
            if (cuenta[n,"ok"] + cuenta[n,"FALLIDA"] > 0)
                print n ": ok=" cuenta[n,"ok"]+0 " FALLIDA=" cuenta[n,"FALLIDA"]+0 > "/dev/stderr"
        }
    }
' "$TMP/lista" > "$TMP/resumen" 2> "$TMP/conteos" || { cat "$TMP/conteos" >&2; exit 1; }
mv "$TMP/resumen" "$BASE/resumen.csv"
echo "Resumen escrito: $BASE/resumen.csv"
cat "$TMP/conteos"
