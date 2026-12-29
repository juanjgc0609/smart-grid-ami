-- Escenario 4a (cronometraje, sin parametros): para cada corrida, el hueco mas largo entre dos lecturas
-- persistidas consecutivas (ts_persistido, epoch ms). Con la ingesta reubicada, ese hueco es la interrupcion:
-- ts_ultima_antes = ultima fila persistida por la instancia vieja; ts_primera_despues = primera fila de la nueva.
-- hueco_ms es una cota superior del restablecimiento (incluye hasta un intervalo normal entre lecturas);
-- para medir desde el instante exacto de la parada use scripts/cronometraje_4a.sh.
-- Solo SELECT. Los relojes de ingesta y base deben ser el mismo (o declarar el desfase).
WITH ordenadas AS (
    SELECT id_corrida,
           ts_persistido,
           lag(ts_persistido) OVER (PARTITION BY id_corrida ORDER BY ts_persistido) AS ts_anterior
    FROM telemetria.lectura
    WHERE ts_persistido IS NOT NULL
),
huecos AS (
    SELECT id_corrida,
           ts_anterior AS ts_ultima_antes,
           ts_persistido AS ts_primera_despues,
           ts_persistido - ts_anterior AS hueco_ms,
           row_number() OVER (PARTITION BY id_corrida ORDER BY ts_persistido - ts_anterior DESC) AS rango
    FROM ordenadas
    WHERE ts_anterior IS NOT NULL
)
SELECT id_corrida,
       ts_ultima_antes,
       ts_primera_despues,
       hueco_ms,
       round(hueco_ms / 1000.0, 3) AS hueco_s
FROM huecos
WHERE rango = 1
ORDER BY id_corrida
