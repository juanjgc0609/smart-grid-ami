set -u
cd ~/ami/src
export AMI_CONFIG_DIR=~/ami/config-a1-10150
OUT=~/ami/prueba_bind_20261121.txt
: > $OUT
bash scripts/iniciar_distribuida.sh --memoria >> $OUT 2>&1 || { echo ARRANQUE_FALLO >> $OUT; bash scripts/detener_distribuida.sh >>$OUT 2>&1; cat $OUT; exit 1; }
sleep 20
P=$(cat resultados/pids/cola.pid)
echo "cola pid=$P cmd=$(tr '\0' ' ' </proc/$P/cmdline | cut -c1-80)" >> $OUT
echo "== antes del kill" >> $OUT; ss -tanp 2>/dev/null | grep ':10020' >> $OUT
T0=$(date +%s%3N); kill -9 $P
for i in $(seq 1 45); do
  sleep 1
  echo "== t=$(( $(date +%s%3N) - T0 ))ms" >> $OUT
  ss -tanp 2>/dev/null | grep ':10020' | awk '{print $1, $4, $5, $6}' >> $OUT
done
echo "== reintentos" >> $OUT
for i in $(seq 1 60); do
  if bash scripts/iniciar_distribuida.sh --memoria cola >> $OUT 2>&1; then echo "BIND_OK intento=$i t=$(( $(date +%s%3N) - T0 ))ms" >> $OUT; break; fi
  echo "fallo intento=$i t=$(( $(date +%s%3N) - T0 ))ms: $(grep -m1 -o 'BindException.*' resultados/logs/cola.log)" >> $OUT
  sleep 2
done
bash scripts/detener_distribuida.sh >> $OUT 2>&1
echo FIN >> $OUT
