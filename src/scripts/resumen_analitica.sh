#!/usr/bin/env bash
# Copia el lanzador_analitica.csv de cada repeticion a una tabla; solo promedia paredMs y duracionServicioMs de las ok.
set -euo pipefail
SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
[[ $# == 1 && "$1" =~ ^[a-zA-Z0-9][a-zA-Z0-9._-]*$ ]] || {
    echo 'Uso: bash scripts/resumen_analitica.sh <etiqueta>' >&2; exit 1;
}
BASE="$SRC/resultados/experimentos/$1"
[[ -d "$BASE" ]] || { echo "No existe $BASE" >&2; exit 1; }
TMP=$(mktemp -d)
trap 'rm -f "$TMP/lista" "$TMP/resumen" "$TMP/conteos"; rmdir "$TMP"' EXIT
shopt -s nullglob
for serie in "$BASE"/analitica-*; do
    [[ -d "$serie" ]] || continue
    # sort -V: orden numerico (r1, r2, ..., r10)
    mapfile -t carpetas < <(printf '%s\n' "$serie"/r* | sort -V)
    for carpeta in ${carpetas[@]+"${carpetas[@]}"}; do
        [[ -d "$carpeta" && "${carpeta##*/}" =~ ^r[0-9]+$ ]] || continue
        archivo="$carpeta/analitica/lanzador_analitica.csv"
        estado=ok
        if [[ -f "$carpeta/FALLIDA.txt" || ! -s "$archivo" ]]; then
            estado=FALLIDA
        fi
        # una repeticion FALLIDA no se lee (su CSV puede estar vacio o truncado); solo un CSV malo en una ok es error
        if [[ "$estado" == FALLIDA ]]; then
            archivo=
        fi
        printf '%s\t%s\t%s\t%s\n' "${serie##*/}" "${carpeta##*/}" "$archivo" "$estado" >> "$TMP/lista"
    done
done
[[ -s "$TMP/lista" ]] || { echo 'No hay repeticiones de analitica para resumir' >&2; exit 1; }
awk -F '\t' '
    {
        series[NR]=$1; reps[NR]=$2; archivos[NR]=$3; estados[NR]=$4
        if (!($1 in vista)) { vista[$1]=1; orden[++ns]=$1 }
        if ($3 == "") next
        if ((getline cabecera < $3) <= 0) { print "CSV vacio: " $3 > "/dev/stderr"; fallo=1; next }
        sub(/\r$/, "", cabecera); n=split(cabecera,h,",")
        for (i=1;i<=n;i++) {
            if (!(h[i] in vistas)) { vistas[h[i]]=1; columnas[++nc]=h[i] }
        }
        if ((getline fila < $3) <= 0) { print "Falta fila: " $3 > "/dev/stderr"; fallo=1 }
        sub(/\r$/, "", fila); nv=split(fila,v,",")
        if (nv != n) { print "Fila incompatible: " $3 > "/dev/stderr"; fallo=1 }
        for (i=1;i<=n;i++) valores[NR,h[i]]=v[i]
        if ((getline otra < $3) > 0) { print "Mas de una fila: " $3 > "/dev/stderr"; fallo=1 }
        close($3)
    }
    END {
        if (fallo) exit 1
        printf "serie,repeticion,estado"
        for (j=1;j<=nc;j++) printf ",%s", columnas[j]
        printf "\n"
        for (r=1;r<=NR;r++) {
            printf "%s,%s,%s", series[r],reps[r],estados[r]
            for (j=1;j<=nc;j++) printf ",%s", valores[r,columnas[j]]
            printf "\n"
            if (estados[r] == "ok") {
                entran[series[r]]++
                pared[series[r]] += valores[r,"paredMs"]
                servicio[series[r]] += valores[r,"duracionServicioMs"]
            }
        }
        # Promedios solo sobre las repeticiones ok; van a stderr y se muestran tras escribir el CSV.
        for (k=1;k<=ns;k++) {
            s = orden[k]
            if (entran[s] > 0)
                printf "%s: ok=%d promedio paredMs=%.1f promedio duracionServicioMs=%.1f\n", s, entran[s], pared[s]/entran[s], servicio[s]/entran[s] > "/dev/stderr"
            else
                printf "%s: ok=0 (sin promedio)\n", s > "/dev/stderr"
        }
    }
' "$TMP/lista" > "$TMP/resumen" 2> "$TMP/conteos" || { cat "$TMP/conteos" >&2; exit 1; }
mv "$TMP/resumen" "$BASE/resumen_analitica.csv"
echo "Resumen escrito: $BASE/resumen_analitica.csv"
cat "$TMP/conteos"
