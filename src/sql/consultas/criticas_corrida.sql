-- Eventos guardados por corrida y codigo: filas, id_mensaje distintos y filas sin id_mensaje (NULL).
-- Las criticas por Reliable Messaging llevan id_mensaje; filas > distintos indica duplicados.
-- Una sola sentencia SELECT; la ejecuta ConsultaSqlMain y la deja en CSV.
SELECT id_corrida,
       codigo_evento AS codigo,
       count(*) AS filas,
       count(DISTINCT id_mensaje) AS id_mensaje_distintos,
       count(*) FILTER (WHERE id_mensaje IS NULL) AS filas_sin_id_mensaje
FROM telemetria.evento
GROUP BY id_corrida, codigo_evento
ORDER BY id_corrida, codigo_evento
