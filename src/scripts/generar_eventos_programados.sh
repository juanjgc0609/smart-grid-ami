#!/usr/bin/env bash
# Genera el archivo de eventos programados del Escenario 3 (compatible con mawk).
#   bash scripts/generar_eventos_programados.sh --dataset datos-muestra/m1 --por-zona 5
#
# Lee SOLO los CSV pequenos de topologia de la carpeta del dataset (circuitos, transformadores y medidores);
# nunca toca telemetria_ami_piloto.csv. Escribe un CSV "segundo,meter_id,codigo_evento", el formato de
# Simulador.EventosProgramados.
#
# Reparto: los eventos se reparten por turnos entre las zonas (orden alfabetico de zona) y, dentro de cada
# zona, entre sus transformadores en el orden del archivo. Cada evento sale en el primer medidor inteligente
# (SM-*) de su transformador: los macromedidores no reciben inyecciones programadas.
#
# Unidad de la columna "segundo": segundos de RELOJ NOMINAL desde el inicio de la corrida (el segundoReloj que
# el simulador pasa a InyectorEventos.aplicar). Cada tick (una lectura por medidor) dura 30/Factor s de reloj y
# avanza 30 s de tiempo de dataset; por eso, con Factor fijo, tiempo de dataset = reloj x Factor. Un evento sale
# en la primera lectura NORMAL de su medidor a partir de ese segundo. La corrida debe durar hasta el ultimo
# evento: el script imprime la Simulador.DuracionSeg minima.
#
# Codigos por pasada: la primera vez que se usa un transformador el evento es FRAUD (Critico, gravedad 2) y en
# la reutilizacion LAST_GASP (SinServicio, gravedad 3). Un VOLTAGE_SAG real del dataset renueva la ventana de
# normalizacion (ReglasEstado) pero no sube la gravedad: LAST_GASP (3) supera a FRAUD (2) y notifica igual.
# Ambos son criticos (ruta confiable en la distribuida) e inyectables (InyectorEventos.inyectable).
#
# Regla de normalizacion (seguridad adicional): un transformador en Critico no vuelve a notificar un codigo de
# igual o menor gravedad hasta que vence Ami.VentanaNormalizacionMs (tiempo de DATASET). Si una zona tiene menos
# transformadores que eventos, se reutilizan; el paso entre eventos se agranda hasta que la reutilizacion de un
# mismo transformador quede separada, en tiempo de dataset, por mas que la ventana mas un margen
# (--margen-seg, 60 s = 2 ticks). Es valido con Factor fijo (sin Simulador.PerfilCarga).
# Las lineas que empiezan por # del archivo generado las ignora InyectorEventos.leerProgramados.
set -euo pipefail

LLAMADOR="$PWD"                                  # las rutas relativas se resuelven desde donde se llama el script
SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$SRC"

# Ruta absoluta: se deja igual si ya lo es (Unix o letra de unidad) y si no se cuelga del directorio del llamador.
absoluta() {
    case "$1" in
        /*|[A-Za-z]:*) echo "$1";;
        *) echo "$LLAMADOR/$1";;
    esac
}

DATASET=""
SALIDA="$SRC/config/eventos_programados.csv"
POR_ZONA=25
FACTOR=1
PASO=2
INICIO=30
CODIGOS="FRAUD,LAST_GASP"
VENTANA_MS=""
MARGEN=60

uso() {
    cat <<'FIN'
Uso: bash scripts/generar_eventos_programados.sh --dataset CARPETA [opciones]
  --dataset CARPETA   carpeta con circuitos.csv, transformadores.csv y medidores.csv (obligatorio)
  --salida ARCHIVO    por defecto proyecto/src/config/eventos_programados.csv (una ruta relativa cuenta desde donde se llama)
  --por-zona N        eventos por zona (25; con 4 zonas son 100)
  --factor F          Simulador.Factor con el que se ejecutara la corrida (1)
  --ventana-ms MS     Ami.VentanaNormalizacionMs (por defecto, el de config/procesador-eventos.cfg)
  --margen-seg S      margen extra, en segundos de dataset, sobre la ventana de normalizacion (60 = 2 ticks)
  --paso-seg S        separacion minima entre eventos, en segundos de reloj nominal (2)
  --inicio-seg S      segundo del primer evento (30)
  --codigos LISTA     codigos de gravedad creciente separados por coma; el n-esimo se usa en la n-esima pasada
                      por los transformadores de la zona (FRAUD,LAST_GASP)
FIN
}

while (( $# > 0 )); do
    case "$1" in
        --dataset) DATASET=${2:?falta valor}; shift 2;;
        --salida) SALIDA=${2:?falta valor}; shift 2;;
        --por-zona) POR_ZONA=${2:?falta valor}; shift 2;;
        --factor) FACTOR=${2:?falta valor}; shift 2;;
        --ventana-ms) VENTANA_MS=${2:?falta valor}; shift 2;;
        --margen-seg) MARGEN=${2:?falta valor}; shift 2;;
        --paso-seg) PASO=${2:?falta valor}; shift 2;;
        --inicio-seg) INICIO=${2:?falta valor}; shift 2;;
        --codigos) CODIGOS=${2:?falta valor}; shift 2;;
        --help|-h) uso; exit 0;;
        *) echo "Argumento desconocido: $1" >&2; uso >&2; exit 1;;
    esac
done

[[ -n "$DATASET" ]] || { uso >&2; echo 'Falta --dataset' >&2; exit 1; }
DATASET=$(absoluta "$DATASET")
SALIDA=$(absoluta "$SALIDA")
for f in circuitos transformadores medidores; do
    [[ -f "$DATASET/$f.csv" ]] || { echo "Falta $DATASET/$f.csv" >&2; exit 1; }
done
numero='^[0-9]+(\.[0-9]+)?$'
for v in "$POR_ZONA" "$FACTOR" "$PASO" "$INICIO" "$MARGEN"; do
    [[ "$v" =~ $numero ]] || { echo "Valor no numerico: $v" >&2; exit 1; }
done
# --factor entra como divisor (reloj = dataset / factor): debe ser positivo; el paso puede ser 0.
awk -v f="$FACTOR" 'BEGIN { exit !(f > 0) }' || { echo "--factor debe ser mayor que 0 (recibido: $FACTOR)" >&2; exit 1; }
awk -v p="$PASO" 'BEGIN { exit !(p >= 0) }' || { echo "--paso-seg debe ser mayor o igual que 0 (recibido: $PASO)" >&2; exit 1; }
[[ "$POR_ZONA" =~ ^[0-9]+$ ]] && (( POR_ZONA > 0 )) || { echo '--por-zona debe ser un entero positivo' >&2; exit 1; }
[[ "$CODIGOS" =~ ^[A-Z_]+(,[A-Z_]+)*$ ]] || { echo '--codigos: lista de codigos en mayusculas separados por coma' >&2; exit 1; }

# La ventana sale de la configuracion del procesador de eventos si no se indica.
if [[ -z "$VENTANA_MS" ]]; then
    VENTANA_MS=$(sed -n 's/^Ami\.VentanaNormalizacionMs=\([0-9]*\).*/\1/p' config/procesador-eventos.cfg | tr -d '\r' | head -n 1)
fi
[[ "$VENTANA_MS" =~ ^[0-9]+$ ]] || { echo 'No se pudo determinar Ami.VentanaNormalizacionMs: use --ventana-ms' >&2; exit 1; }

mkdir -p "$(dirname "$SALIDA")"
TMP="$SALIDA.tmp"
trap 'rm -f "$TMP"' EXIT                         # si algo falla no queda un .tmp a medias

awk -F, -v porZona="$POR_ZONA" -v factor="$FACTOR" -v paso="$PASO" -v inicio="$INICIO" \
    -v margen="$MARGEN" -v ventanaMs="$VENTANA_MS" -v codigos="$CODIGOS" -v dataset="$DATASET" '
function recortar(s) { sub(/\r$/, "", s); gsub(/^ +| +$/, "", s); return s }
function falla(msg) { print "ERROR: " msg > "/dev/stderr"; fallo = 1; exit 1 }
FNR == 1 { fi++; next }                       # cabecera de cada archivo; fi = 1 circuitos, 2 transformadores, 3 medidores
fi == 1 {
    z = recortar($4)
    zonaDe[recortar($1)] = z
    if (!(z in conocida)) { conocida[z] = 1; zonas[++nz] = z }    # todas las zonas, tengan o no transformadores
    next
}
fi == 2 {
    tr = recortar($1); z = zonaDe[recortar($2)]
    if (z == "") { sinCircuito++; next }
    nt[z]++; trDe[z, nt[z]] = tr
    next
}
fi == 3 {
    # Un medidor inteligente: SM-* (se prefiere) o, si no hay, cualquiera que no sea macromedidor (ni por id ni por tipo_usuario).
    m = recortar($1); tr = recortar($2); tipo = toupper(recortar($3)); u = toupper(m)
    if (u ~ /^MACRO/ || tipo ~ /MACRO/) next
    if (u ~ /^SM-/) { if (!(tr in medidor)) medidor[tr] = m }
    else if (!(tr in otro)) otro[tr] = m
    next
}
END {
    if (fallo) exit 1
    if (nz == 0) falla("no hay zonas en " dataset)
    if (sinCircuito > 0) print "AVISO: " sinCircuito " transformadores con circuito sin zona en circuitos.csv: se omiten" > "/dev/stderr"
    for (i = 1; i <= nz; i++) if (nt[zonas[i]] == 0) falla("la zona \"" zonas[i] "\" de circuitos.csv no tiene transformadores")
    # Orden alfabetico de zonas (insercion), igual que el reparto de operadores de la semilla.
    for (i = 2; i <= nz; i++) { v = zonas[i]; j = i - 1; while (j >= 1 && zonas[j] > v) { zonas[j+1] = zonas[j]; j-- } zonas[j+1] = v }
    minnt = nt[zonas[1]]
    for (i = 1; i <= nz; i++) if (nt[zonas[i]] < minnt) minnt = nt[zonas[i]]
    nc = split(codigos, cod, ",")
    total = porZona * nz
    # Reloj nominal -> dataset: cada tick dura 30/factor s de reloj y avanza 30 s de dataset (PerfilCarga.PERIODO_BASE_SEG),
    # asi que dataset = reloj x factor.
    tick = 30 / factor
    # Separacion minima entre eventos para que un transformador reutilizado se normalice antes del siguiente.
    d = paso + 0
    if (porZona > minnt) {
        necesario = (ventanaMs / 1000 + margen) / (minnt * nz * factor)
        if (necesario > d) { d = int(necesario * 10 + 0.999999) / 10 }
    }
    for (e = 0; e < total; e++) {
        z = zonas[(e % nz) + 1]
        j = int(e / nz)                                  # indice del evento dentro de su zona
        pasada = int(j / nt[z])                          # 0 = primera vez que se usa el transformador, 1 = reutilizacion...
        tr = trDe[z, (j % nt[z]) + 1]
        if (tr in medidor) m = medidor[tr]
        else if (tr in otro) m = otro[tr]
        else falla("el transformador " tr " no tiene un medidor inteligente en medidores.csv")
        linea[e] = sprintf("%.3f,%s,%s", inicio + e * d, m, cod[(pasada < nc ? pasada : nc - 1) + 1])
        porZonaCont[z]++
        nlineas++
    }
    if (nlineas != porZona * nz) falla("se generaron " nlineas " eventos y se esperaban " porZona * nz " (por-zona x zonas)")
    ultimo = inicio + (total - 1) * d
    # Con la reutilizacion, la separacion real (dataset) debe superar la ventana mas el margen.
    if (porZona > minnt) {
        sep = minnt * nz * d * factor
        if (sep < ventanaMs / 1000 + margen) falla("la separacion entre reutilizaciones (" sep " s de dataset) no supera la ventana mas el margen")
    }
    # Duracion minima: el ultimo evento sale en la primera lectura posterior a su segundo (hasta 1 tick despues); se dan 2 ticks.
    dur = int(ultimo + 2 * tick + 0.999999)
    print "segundo,meter_id,codigo_evento"
    print "# Escenario 3: " total " eventos, " porZona " por zona, " nz " zonas; paso " d " s de reloj nominal; factor " factor
    print "# Ventana de normalizacion " ventanaMs " ms; transformadores por zona (minimo) " minnt "; codigos por pasada: " codigos
    print "# Duracion minima de la corrida: Simulador.DuracionSeg >= " dur
    for (e = 0; e < total; e++) print linea[e]
    printf "Eventos: %d (%d zonas); paso %.1f s; ultimo evento en el segundo %.1f\n", total, nz, d, ultimo > "/dev/stderr"
    if (porZona > minnt) printf "Reutilizacion de transformadores separada %.1f s de dataset (ventana %.1f s + margen %.1f s)\n", sep, ventanaMs / 1000, margen > "/dev/stderr"
    printf "Duracion minima de la corrida: --Simulador.DuracionSeg=%d (con --Simulador.Factor=%s)\n", dur, factor > "/dev/stderr"
    for (i = 1; i <= nz; i++) printf "  zona %s: %d eventos, %d transformadores\n", zonas[i], porZonaCont[zonas[i]], nt[zonas[i]] > "/dev/stderr"
}
' "$DATASET/circuitos.csv" "$DATASET/transformadores.csv" "$DATASET/medidores.csv" > "$TMP"

mv "$TMP" "$SALIDA"
echo "Escrito $SALIDA"
