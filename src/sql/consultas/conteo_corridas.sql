-- Evidencia de persistencia por corrida: filas en lectura, evento e inbox_mensaje (bandeja de entrada del RMD).
-- Una sola sentencia SELECT; la ejecuta ConsultaSqlMain y la deja en CSV.
SELECT id_corrida,
       sum(lecturas)::bigint        AS lecturas,
       sum(eventos)::bigint         AS eventos,
       sum(inbox_mensajes)::bigint  AS inbox_mensajes
FROM (
    SELECT id_corrida, count(*) AS lecturas, 0 AS eventos, 0 AS inbox_mensajes
    FROM telemetria.lectura GROUP BY id_corrida
    UNION ALL
    SELECT id_corrida, 0, count(*), 0
    FROM telemetria.evento GROUP BY id_corrida
    UNION ALL
    SELECT id_corrida, 0, 0, count(*)
    FROM telemetria.inbox_mensaje GROUP BY id_corrida
) t
GROUP BY id_corrida
ORDER BY id_corrida
