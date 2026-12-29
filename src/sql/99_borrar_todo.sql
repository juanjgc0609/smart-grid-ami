-- 99_borrar_todo.sql : BORRA TODO el esquema del proyecto (tablas, datos, vistas y usuarios de demostracion).
-- ADVERTENCIA: solo para DESARROLLO, para recrear la base desde cero cuando cambia 01_esquema.sql.
-- NUNCA ejecutarlo contra una base con datos que se quieran conservar (resultados de experimentos incluidos).
-- Despues de correrlo: 01_esquema.sql, (CargadorDatos), 02_semilla.sql y 03_vistas_metricas.sql.
DROP SCHEMA IF EXISTS telemetria CASCADE;
DROP SCHEMA IF EXISTS seguridad CASCADE;
DROP SCHEMA IF EXISTS topologia CASCADE;
