#!/usr/bin/env bash
# Reintenta únicamente la distribuida de factor 1 cuya primera ejecución no arrancó.
set -euo pipefail
cd "$(dirname "$0")/.."
export AMI_BD_URL=jdbc:postgresql://localhost:5544/smartgrid AMI_BD_USUARIO=ami
export AMI_BD_CLAVE="$(cat "$HOME/pg_ami/credencial.txt")"
export AMI_CONFIG_DIR="$HOME/ami/config-a1-10150"
etiqueta=a1-f1-20261119-p3-reintento
base="resultados/experimentos/$etiqueta/distribuida/r1"
dataset="$HOME/ami_datos/dataset_anual_completo"
bash scripts/experimento_ingesta.sh --destino distribuida --modo jdbc --etiqueta "$etiqueta" \
  --repeticiones 1 --trabajadores 1 --operadores 30 --sonda 780 --drenar 120 --al-fallar abortar \
  --antes-de-cada-rep 'AMI_LIMPIAR_CONFIRMA=smartgrid bash scripts/limpiar_bd.sh' \
  --despues-de-cada-rep "bash scripts/conteo_bd.sh $base/conteo_bd.csv" -- \
  --Simulador.Modo=replay --Simulador.Semilla=42 --Simulador.Factor=1 --Simulador.DuracionSeg=600 \
  --Simulador.Desde=2025-01-31 --Simulador.Hasta=2025-02-02 --Simulador.Transformadores=todos \
  --Simulador.Terminal=false --Simulador.TerminalesCampo=2 --Simulador.TerminalCadenciaTicks=10 \
  --Simulador.ProbCritico=0.0 --Simulador.EventosProgramados="$HOME/ami/eventos_a1_f1_20261117.csv" \
  --Dataset.Carpeta="$dataset" --Indice.Carpeta="$HOME/ami/indice" \
  --Fallos.Perdida=0.0 --Fallos.PerderAck=0.0 --Fallos.CorteInicioSeg=0 --Fallos.CorteSeg=0
[[ ! -e "$base/FALLIDA.txt" && -s "$base/conteo_bd.csv" ]]
id="$etiqueta-distribuida-r1"
bash scripts/cruce_receptores.sh --dataset "$dataset" --inyecciones "$base/simulador/inyecciones_$id.csv" \
  --latencias "$base/sonda/latencias_$id.csv" --resumen "$base/sonda/resumen_$id.txt" \
  --salida "$base/cruce_receptores.csv" > "$base/cruce_receptores.log"
echo 'REINTENTO_FINALIZADO'
