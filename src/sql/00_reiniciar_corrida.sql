-- 00_reiniciar_corrida.sql : deja vacias las tablas que escribe una corrida de experimento.
-- No toca topologia, seguridad ni los resultados de la analitica.
TRUNCATE TABLE telemetria.lectura, telemetria.evento, telemetria.inbox_mensaje, telemetria.estado_transformador;
