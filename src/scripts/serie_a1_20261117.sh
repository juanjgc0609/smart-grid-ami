#!/usr/bin/env bash
# Continuación de A1 aprobada para 205m05. No ejecuta las series con fallos.
set -euo pipefail
cd "$(dirname "$0")/.."
export AMI_BD_URL=jdbc:postgresql://localhost:5544/smartgrid AMI_BD_USUARIO=ami
export AMI_BD_CLAVE="$(cat "$HOME/pg_ami/credencial.txt")"
export AMI_CONFIG_DIR="$HOME/ami/config-real"
dataset="$HOME/ami_datos/dataset_anual_completo"
# No saltar la repetición interrumpida sin comprobar que terminó y guardó evidencia.
previo="resultados/experimentos/a1-f1-20261117-p2/distribuida/r1"
[[ -d "$previo" && ! -e "$previo/FALLIDA.txt" && -s "$previo/conteo_bd.csv" ]] || {
    echo "Revisar repetición interrumpida antes de continuar: $previo" >&2
    exit 1
}
for factor in 1 30 121; do
    eventos="$HOME/ami/eventos_a1_f${factor}_20261117.csv"
    if [[ "$factor" != 1 ]]; then
        [[ ! -e "$eventos" ]] || { echo "Ya existe $eventos; revisar antes de continuar" >&2; exit 1; }
        bash scripts/generar_eventos_programados.sh --dataset "$dataset" --por-zona 25 --factor "$factor" --salida "$eventos"
    fi
    for par in 1 2 3; do
        if (( par % 2 )); then destinos=(monolito distribuida); else destinos=(distribuida monolito); fi
        for destino in "${destinos[@]}"; do
            # La pareja 1 y la distribuida de la pareja 2 se hicieron por separado.
            if (( factor == 1 && par == 1 )) || { (( factor == 1 && par == 2 )) && [[ "$destino" == distribuida ]]; }; then continue; fi
            etiqueta="a1-f${factor}-20261117-p${par}"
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
            [[ ! -e "$base/FALLIDA.txt" && -s "$base/conteo_bd.csv" ]] || { echo "Falta evidencia o corrida fallida: $base" >&2; exit 1; }
            id="$etiqueta-$destino-r1"
            bash scripts/cruce_receptores.sh --dataset "$dataset" --inyecciones "$base/simulador/inyecciones_$id.csv" \
                --latencias "$base/sonda/latencias_$id.csv" --resumen "$base/sonda/resumen_$id.txt" \
                --salida "$base/cruce_receptores.csv" > "$base/cruce_receptores.log"
            echo "FIN $(date -Is) $etiqueta $destino"
        done
    done
done
