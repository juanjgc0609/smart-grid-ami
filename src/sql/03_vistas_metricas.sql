-- 03_vistas_metricas.sql : vistas para los experimentos. Idempotentes (CREATE OR REPLACE).

-- Metricas por corrida: volumen, throughput y latencia extremo a extremo
-- (ts_persistido - ts_emision, en ms; ambos son epoch ms).
-- La latencia solo es comparable cuando el simulador y la base de datos comparten reloj (Experimento A,
-- misma maquina). Con maquinas distintas incluye el desfase entre relojes.
-- [PENDIENTE: medir el desfase de relojes en el Experimento B antes de reportar latencias entre maquinas.]
-- ts_emision > 0 descarta las lecturas sin marca de emision valida (0 = no emitida por el simulador).
CREATE OR REPLACE VIEW telemetria.v_metricas_corrida AS
SELECT
    id_corrida,
    count(*)                       AS lecturas,
    min(ts_persistido)             AS primer_ts_persistido,
    max(ts_persistido)             AS ultimo_ts_persistido,
    count(*) / nullif((max(ts_persistido) - min(ts_persistido)) / 1000.0, 0) AS throughput_lecturas_s,
    percentile_cont(0.50) WITHIN GROUP (ORDER BY ts_persistido - ts_emision) AS p50_ms,
    percentile_cont(0.95) WITHIN GROUP (ORDER BY ts_persistido - ts_emision) AS p95_ms,
    percentile_cont(0.99) WITHIN GROUP (ORDER BY ts_persistido - ts_emision) AS p99_ms
FROM telemetria.lectura
WHERE ts_emision IS NOT NULL AND ts_emision > 0 AND ts_persistido IS NOT NULL
GROUP BY id_corrida;

-- Eventos con el mismo id_mensaje guardados mas de una vez (duplicados del envio confiable).
CREATE OR REPLACE VIEW telemetria.v_duplicados_criticos AS
SELECT id_corrida, id_mensaje, count(*) AS veces
FROM telemetria.evento
WHERE id_mensaje IS NOT NULL
GROUP BY id_corrida, id_mensaje
HAVING count(*) > 1;
