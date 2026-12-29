-- Balance mensual por circuito de todas las corridas de analitica.
SELECT * FROM telemetria.balance_circuito ORDER BY id_corrida, circuit_id, mes
