-- Ejecutar con todos los servicios detenidos.
-- Incluye las particiones de lectura y los balances hijos de corrida_analitica.
-- Sin CASCADE: una dependencia nueva debe revisarse antes de ampliar la limpieza.
BEGIN;
-- TRUNCATE pide bloqueo exclusivo: si otra sesion tiene una transaccion abierta sobre estas
-- tablas, esperaria sin limite. Con lock_timeout falla a los 10 s y la transaccion se revierte.
SET LOCAL lock_timeout = '10s';
TRUNCATE TABLE
    telemetria.lectura,
    telemetria.evento,
    telemetria.inbox_mensaje,
    telemetria.estado_transformador,
    telemetria.reporte_campo,
    telemetria.balance_transformador,
    telemetria.balance_circuito,
    telemetria.corrida_analitica;
COMMIT;
