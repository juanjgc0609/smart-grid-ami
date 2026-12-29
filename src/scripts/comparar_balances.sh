#!/usr/bin/env bash
# Compara dos CSV de balances exportados por conteo_bd.sh --balances
# (_balance_transformador.csv o _balance_circuito.csv). Cada archivo debe traer UNA sola corrida.
# Empareja por la clave natural (transformer_id o circuit_id, y mes) e ignora id_corrida.
# SOLO compara las columnas que terminan en "kwh" (con la tolerancia dada) y la columna "clasificacion".
# Cualquier otra columna se ignora. Si los dos archivos no traen el mismo conjunto de columnas *kwh,
# o alguno no tiene filas de datos, no se compara (salida 2).
# Salida 0 si son IGUALES, 1 si son DISTINTOS, 2 si los argumentos o los archivos no sirven.
set -euo pipefail
uso() {
    echo 'Uso: bash scripts/comparar_balances.sh <a.csv> <b.csv> [tolerancia_kwh]   (por defecto 0.000001)'
}
if [[ "${1:-}" == --help || "${1:-}" == -h ]]; then
    uso
    exit 0
fi
if (( $# < 2 || $# > 3 )); then
    uso >&2
    exit 2
fi
A=$1
B=$2
TOL=${3:-0.000001}
for archivo in "$A" "$B"; do
    if [[ ! -f "$archivo" ]]; then
        echo "No existe el archivo: $archivo" >&2
        exit 2
    fi
done
# Un archivo vacio (0 bytes) no tiene ni cabecera: desplazaria los lados del awk.
for archivo in "$A" "$B"; do
    if [[ ! -s "$archivo" ]]; then
        echo "El archivo esta vacio (0 bytes): $archivo" >&2
        exit 2
    fi
done
# numero decimal sin signo (ej. 1, 0.5, 1e-6)
if ! [[ "$TOL" =~ ^[0-9]+(\.[0-9]+)?([eE][-+]?[0-9]+)?$ ]]; then
    echo "Tolerancia invalida (numero >= 0): $TOL" >&2
    exit 2
fi
LC_ALL=C awk -F ',' -v tol="$TOL" -v nombreA="$A" -v nombreB="$B" '
    function leer_cabecera(lado,   i, n, c) {
        n = split($0, c, ",")
        ncol[lado] = n
        for (i = 1; i <= n; i++) {
            if (c[i] == "id_corrida") continue
            if (c[i] == "mes") { colMes[lado] = i; continue }
            # La tabla por transformador trae tambien circuit_id: transformer_id tiene prioridad.
            if (c[i] == "transformer_id") { colId[lado] = i; nombreId = c[i]; esTrafo[lado] = 1; continue }
            if (c[i] == "circuit_id") { if (!esTrafo[lado]) { colId[lado] = i; nombreId = c[i] }; continue }
            if (c[i] == "clasificacion") { colClase[lado] = i; continue }
            if (c[i] ~ /kwh$/) { colEnergia[lado, c[i]] = i; if (!(c[i] in conocida)) { conocida[c[i]] = 1; energias[++ne] = c[i] } }
        }
        if (!colId[lado] || !colMes[lado]) {
            print "Cabecera sin transformer_id/circuit_id o sin mes: " (lado == 1 ? nombreA : nombreB) > "/dev/stderr"
            abortar = 1
            exit 2
        }
    }
    { sub(/\r$/, "") }
    FNR == 1 { lado++; leer_cabecera(lado); next }
    $0 == "" { next }
    {
        n = split($0, v, ",")
        if (n != ncol[lado]) {
            print "Fila con " n " columnas (se esperaban " ncol[lado] ") en " FILENAME ", linea " FNR > "/dev/stderr"
            abortar = 1
            exit 2
        }
        clave = v[colId[lado]] "|" v[colMes[lado]]
        if ((lado, clave) in existe) {
            print "Clave repetida " clave " en " FILENAME " (mas de una corrida en el archivo?)" > "/dev/stderr"
            abortar = 1
            exit 2
        }
        existe[lado, clave] = 1
        filas[lado]++
        if (!(clave in claves)) { claves[clave] = 1; lista[++nl] = clave }
        if (colClase[lado]) clase[lado, clave] = v[colClase[lado]]
        for (e = 1; e <= ne; e++) {
            if ((lado, energias[e]) in colEnergia) valor[lado, clave, energias[e]] = v[colEnergia[lado, energias[e]]]
        }
    }
    END {
        if (abortar) exit 2
        if (filas[1] + 0 == 0 || filas[2] + 0 == 0) {
            print "Un archivo no tiene filas de datos (a: " filas[1] + 0 ", b: " filas[2] + 0 "): no se puede comparar" > "/dev/stderr"
            exit 2
        }
        # Las columnas *kwh deben ser las mismas en los dos archivos
        for (e = 1; e <= ne; e++) {
            if (((1, energias[e]) in colEnergia) != ((2, energias[e]) in colEnergia)) {
                print "Las columnas *kwh difieren entre los archivos (" energias[e] " no esta en los dos)" > "/dev/stderr"
                exit 2
            }
        }
        if ((colClase[1] + 0 > 0) != (colClase[2] + 0 > 0)) {
            print "Solo uno de los archivos trae la columna clasificacion" > "/dev/stderr"
            exit 2
        }
        listaColumnas = ""
        for (e = 1; e <= ne; e++) listaColumnas = listaColumnas (e > 1 ? ", " : "") energias[e]
        if (colClase[1] + 0 > 0) listaColumnas = listaColumnas ", clasificacion"
        soloA = 0; soloB = 0; distintaClase = 0
        for (k = 1; k <= nl; k++) {
            clave = lista[k]
            enA = ((1, clave) in existe); enB = ((2, clave) in existe)
            if (enA && !enB) { soloA++; continue }
            if (enB && !enA) { soloB++; continue }
            if (clase[1, clave] != clase[2, clave]) distintaClase++
            for (e = 1; e <= ne; e++) {
                col = energias[e]
                if (!((1, clave, col) in valor) || !((2, clave, col) in valor)) continue
                d = valor[1, clave, col] - valor[2, clave, col]
                if (d < 0) d = -d
                if (d > maxd[col]) maxd[col] = d
            }
        }
        printf "Columnas comparadas: %s\n", listaColumnas
        printf "Filas en a: %d (%s)\n", filas[1] + 0, nombreA
        printf "Filas en b: %d (%s)\n", filas[2] + 0, nombreB
        printf "Filas solo en a: %d\n", soloA
        printf "Filas solo en b: %d\n", soloB
        printf "Filas con clasificacion distinta: %d\n", distintaClase
        fuera = 0
        for (e = 1; e <= ne; e++) {
            col = energias[e]
            printf "Diferencia absoluta maxima de %s: %.9g\n", col, maxd[col] + 0
            if (maxd[col] + 0 > tol + 0) fuera = 1
        }
        iguales = (soloA == 0 && soloB == 0 && distintaClase == 0 && !fuera)
        printf "Tolerancia (kWh): %s\n", tol
        print (iguales ? "IGUALES" : "DISTINTOS")
        exit (iguales ? 0 : 1)
    }
' "$A" "$B"
