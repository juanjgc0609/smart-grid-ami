-- Filas de la vista telemetria.v_duplicados_criticos (eventos con el mismo id_mensaje guardados mas de una vez).
SELECT * FROM telemetria.v_duplicados_criticos ORDER BY id_corrida, id_mensaje
