-- 02_semilla.sql : usuarios de DEMOSTRACION. Ejecutar DESPUES de cargar la topologia (CargadorDatos).
-- ATENCION: la clave de cada usuario es IGUAL a su nombre de usuario (p. ej. operador01 / operador01).
-- Son claves de demostracion, solo para pruebas y la sustentacion; no usar en un entorno real.
-- clave_hash = SHA-256 en hexadecimal de la clave. Idempotente (ON CONFLICT DO NOTHING).

-- 30 operadores, 2 analistas, 1 administrador y regulador01 (tercero externo de R14: rol OPERADOR, UNA zona)
INSERT INTO seguridad.usuario (usuario, clave_hash, rol)
SELECT u, encode(sha256(convert_to(u, 'UTF8')), 'hex'), 'OPERADOR'
FROM (SELECT 'operador' || lpad(n::text, 2, '0') AS u FROM generate_series(1, 30) AS n) t
ON CONFLICT (usuario) DO NOTHING;

INSERT INTO seguridad.usuario (usuario, clave_hash, rol)
SELECT u, encode(sha256(convert_to(u, 'UTF8')), 'hex'), 'ANALISTA'
FROM (VALUES ('analista01'), ('analista02')) AS t(u)
ON CONFLICT (usuario) DO NOTHING;

INSERT INTO seguridad.usuario (usuario, clave_hash, rol)
SELECT u, encode(sha256(convert_to(u, 'UTF8')), 'hex'), 'ADMINISTRADOR'
FROM (VALUES ('admin01')) AS t(u)
ON CONFLICT (usuario) DO NOTHING;

INSERT INTO seguridad.usuario (usuario, clave_hash, rol)
SELECT u, encode(sha256(convert_to(u, 'UTF8')), 'hex'), 'OPERADOR'
FROM (VALUES ('regulador01')) AS t(u)
ON CONFLICT (usuario) DO NOTHING;

-- Operadores: se reparten por turnos entre las zonas que existen en topologia.circuito.
-- operador01 -> zona 1, operador02 -> zona 2, ... y se vuelve a la primera al agotarlas.
INSERT INTO seguridad.asignacion_zona (usuario_id, zona)
SELECT o.usuario_id, z.zona
FROM (SELECT usuario_id, row_number() OVER (ORDER BY usuario) - 1 AS pos
      FROM seguridad.usuario WHERE rol = 'OPERADOR' AND usuario LIKE 'operador%') o
JOIN (SELECT zona, row_number() OVER (ORDER BY zona) - 1 AS pos
      FROM (SELECT DISTINCT zona FROM topologia.circuito) d) z
  ON z.pos = o.pos % (SELECT nullif(count(DISTINCT zona), 0) FROM topologia.circuito)
ON CONFLICT DO NOTHING;

-- regulador01 (consulta externa) ve una sola zona: la menor, igual que en RepositorioMemoria.
INSERT INTO seguridad.asignacion_zona (usuario_id, zona)
SELECT u.usuario_id, (SELECT min(zona) FROM topologia.circuito)
FROM seguridad.usuario u
WHERE u.usuario = 'regulador01' AND EXISTS (SELECT 1 FROM topologia.circuito)
ON CONFLICT DO NOTHING;

-- Analistas y administrador ven todas las zonas.
INSERT INTO seguridad.asignacion_zona (usuario_id, zona)
SELECT u.usuario_id, z.zona
FROM seguridad.usuario u
CROSS JOIN (SELECT DISTINCT zona FROM topologia.circuito) z
WHERE u.rol IN ('ANALISTA', 'ADMINISTRADOR')
ON CONFLICT DO NOTHING;
