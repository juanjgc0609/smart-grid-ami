-- Balance mensual por transformador de todas las corridas de analitica.
SELECT * FROM telemetria.balance_transformador ORDER BY id_corrida, transformer_id, mes
