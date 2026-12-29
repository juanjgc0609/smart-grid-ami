#!/usr/bin/env bash
# Series de factor 30 y 121 aprobadas para 205m05, tras completar el reintento de factor 1.
set -euo pipefail
cd "$(dirname "$0")/.."
grep -qx REINTENTO_FINALIZADO resultados/experimentos/reintento_a1_f1_p3_20261119.log || {
    echo 'El reintento de factor 1 aún no terminó; no se inicia la serie.' >&2; exit 1;
}
export AMI_BD_URL=jdbc:postgresql://localhost:5544/smartgrid AMI_BD_USUARIO=ami
export AMI_BD_CLAVE="$(cat "$HOME/pg_ami/credencial.txt")"
export AMI_CONFIG_DIR="$HOME/ami/config-a1-10150"
dataset="$HOME/ami_datos/dataset_anual_completo"
for factor in 30 121; do
    eventos="$HOME/ami/eventos_a1_f${factor}_20261119.csv"
    [[ ! -e "$eventos" ]] || { echo "Ya existe $eventos" >&2; exit 1; }
    bash scripts/generar_eventos_programados.sh --dataset "$dataset" --por-zona 25 --factor "$factor" --salida "$eventos"
    for par in 1 2 3; do
        if (( par % 2 )); then destinos=(monolito distribuida); else destinos=(distribuida monolito); fi
        for destino in "${destinos[@]}"; do
            etiqueta="a1-f${factor}-20261119-p${par}"
            base="resultados/experimentos/$etiqueta/$destino/r1"
            echo "INICIO $(date -Is) $etiqueta $destino"
            bash scripts/experimento_ingesta.sh --destino "$destino" --modo jdbc --etiqueta "$etiqueta" \
                --repeticiones 1 --trabajadores 1 --operadores 30 --sonda 780 --drenar 120 --al-fallar abortar \
                --antes-de-cada-rep 'AMI_LIMPIAR_CONFIRMA=smartgrid bash scripts/limpiar_bd.sh' \
                --despues-de-cada-rep "bash scripts/conteo_bd.sh $base/conteo_bd.csv" -- \
                --Simulador.Modo=replay --Simulador.Semilla=42 --Simulador.Factor="$factor" \
                --Simulador.DuracionSeg=600 --Simulador.Desde=2025-01-31 --Simulador.Hasta=2025-02-02 \
                --Simulador.Transformadores=todos --Simulador.Terminal=false --Simulador.TerminalesCampo=2 \
                --Simulador.TerminalCadenciaTicks=10 --Simulador.ProbCritico=0.0 --Simulador.EventosProgramados="$eventos" \
                --Dataset.Carpeta="$dataset" --Indice.Carpeta="$HOME/ami/indice" \
                --Fallos.Perdida=0.0 --Fallos.PerderAck=0.0 --Fallos.CorteInicioSeg=0 --Fallos.CorteSeg=0
            [[ ! -e "$base/FALLIDA.txt" && -s "$base/conteo_bd.csv" ]] || { echo "Evidencia ausente o corrida fallida: $base" >&2; exit 1; }
            id="$etiqueta-$destino-r1"
            bash scripts/cruce_receptores.sh --dataset "$dataset" --inyecciones "$base/simulador/inyecciones_$id.csv" \
                --latencias "$base/sonda/latencias_$id.csv" --resumen "$base/sonda/resumen_$id.txt" \
                --salida "$base/cruce_receptores.csv" > "$base/cruce_receptores.log"
            echo "FIN $(date -Is) $etiqueta $destino"
        done
    done
done
echo SERIE_FINALIZADA
