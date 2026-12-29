-- 01_esquema.sql : esquema PostgreSQL del proyecto Smart Grid AMI.
-- Idempotente: se puede ejecutar varias veces (CREATE ... IF NOT EXISTS).
-- Solo SQL estandar de PostgreSQL, sin extensiones.

CREATE SCHEMA IF NOT EXISTS topologia;
CREATE SCHEMA IF NOT EXISTS seguridad;
CREATE SCHEMA IF NOT EXISTS telemetria;

-- ===================== topologia =====================

-- Circuito de media tension (circuitos.csv). La zona es la unidad de asignacion de operadores.
CREATE TABLE IF NOT EXISTS topologia.circuito (
    circuit_id          text PRIMARY KEY,
    nombre              text NOT NULL,
    subestacion_id      text NOT NULL,
    zona                text NOT NULL,
    tension_nominal_kv  double precision NOT NULL
);

-- Transformador de distribucion (transformadores.csv); cada uno tiene un macromedidor unico.
CREATE TABLE IF NOT EXISTS topologia.transformador (
    transformer_id   text PRIMARY KEY,
    circuit_id       text NOT NULL REFERENCES topologia.circuito (circuit_id),
    macromedidor_id  text NOT NULL UNIQUE,
    capacidad_kva    double precision NOT NULL,
    latitud          double precision NOT NULL,
    longitud         double precision NOT NULL,
    barrio           text NOT NULL
);

-- Medidor inteligente de usuario (medidores.csv).
CREATE TABLE IF NOT EXISTS topologia.medidor (
    meter_id        text PRIMARY KEY,
    transformer_id  text NOT NULL REFERENCES topologia.transformador (transformer_id),
    tipo_usuario    text NOT NULL,
    latitud         double precision NOT NULL,
    longitud        double precision NOT NULL,
    estrato         integer NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_medidor_transformador ON topologia.medidor (transformer_id);

-- ===================== seguridad =====================

-- Usuarios del sistema. clave_hash = SHA-256 en hexadecimal de la clave.
CREATE TABLE IF NOT EXISTS seguridad.usuario (
    usuario_id  serial PRIMARY KEY,
    usuario     text NOT NULL UNIQUE,
    clave_hash  text NOT NULL,
    rol         text NOT NULL CHECK (rol IN ('OPERADOR', 'ANALISTA', 'ADMINISTRADOR'))
);

-- Zonas que puede ver cada usuario (un operador solo ve las suyas).
CREATE TABLE IF NOT EXISTS seguridad.asignacion_zona (
    usuario_id  integer NOT NULL REFERENCES seguridad.usuario (usuario_id) ON DELETE CASCADE,
    zona        text NOT NULL,
    PRIMARY KEY (usuario_id, zona)
);

-- ===================== telemetria =====================

-- Lecturas que llegan por el simulador (no se carga el anio historico crudo).
-- Particionada por mes de ts_medicion; sin clave primaria para que la insercion sea barata.
CREATE TABLE IF NOT EXISTS telemetria.lectura (
    meter_id              text NOT NULL,
    transformer_id        text NOT NULL,
    ts_medicion           timestamp NOT NULL,
    voltaje_rms           real,
    potencia_activa_kw    real,
    energia_acumulada_kwh double precision,
    codigo_evento         text,
    ts_emision            bigint,   -- epoch ms en que el simulador emitio la lectura
    ts_persistido         bigint DEFAULT (floor(extract(epoch FROM clock_timestamp()) * 1000))::bigint,
    id_corrida            text NOT NULL
) PARTITION BY RANGE (ts_medicion);

CREATE TABLE IF NOT EXISTS telemetria.lectura_2025_01 PARTITION OF telemetria.lectura FOR VALUES FROM ('2025-01-01') TO ('2025-02-01');
CREATE TABLE IF NOT EXISTS telemetria.lectura_2025_02 PARTITION OF telemetria.lectura FOR VALUES FROM ('2025-02-01') TO ('2025-03-01');
CREATE TABLE IF NOT EXISTS telemetria.lectura_2025_03 PARTITION OF telemetria.lectura FOR VALUES FROM ('2025-03-01') TO ('2025-04-01');
CREATE TABLE IF NOT EXISTS telemetria.lectura_2025_04 PARTITION OF telemetria.lectura FOR VALUES FROM ('2025-04-01') TO ('2025-05-01');
CREATE TABLE IF NOT EXISTS telemetria.lectura_2025_05 PARTITION OF telemetria.lectura FOR VALUES FROM ('2025-05-01') TO ('2025-06-01');
CREATE TABLE IF NOT EXISTS telemetria.lectura_2025_06 PARTITION OF telemetria.lectura FOR VALUES FROM ('2025-06-01') TO ('2025-07-01');
CREATE TABLE IF NOT EXISTS telemetria.lectura_2025_07 PARTITION OF telemetria.lectura FOR VALUES FROM ('2025-07-01') TO ('2025-08-01');
CREATE TABLE IF NOT EXISTS telemetria.lectura_2025_08 PARTITION OF telemetria.lectura FOR VALUES FROM ('2025-08-01') TO ('2025-09-01');
CREATE TABLE IF NOT EXISTS telemetria.lectura_2025_09 PARTITION OF telemetria.lectura FOR VALUES FROM ('2025-09-01') TO ('2025-10-01');
CREATE TABLE IF NOT EXISTS telemetria.lectura_2025_10 PARTITION OF telemetria.lectura FOR VALUES FROM ('2025-10-01') TO ('2025-11-01');
CREATE TABLE IF NOT EXISTS telemetria.lectura_2025_11 PARTITION OF telemetria.lectura FOR VALUES FROM ('2025-11-01') TO ('2025-12-01');
CREATE TABLE IF NOT EXISTS telemetria.lectura_2025_12 PARTITION OF telemetria.lectura FOR VALUES FROM ('2025-12-01') TO ('2026-01-01');
-- Lo que caiga fuera de 2025 (p. ej. marcas de tiempo del simulador en modo sintetico) va aqui.
CREATE TABLE IF NOT EXISTS telemetria.lectura_otros PARTITION OF telemetria.lectura DEFAULT;

CREATE INDEX IF NOT EXISTS ix_lectura_medidor_tiempo ON telemetria.lectura (meter_id, ts_medicion);
CREATE INDEX IF NOT EXISTS ix_lectura_corrida ON telemetria.lectura (id_corrida);

-- Eventos de red (lecturas con codigo distinto de NORMAL, ya categorizadas y priorizadas).
-- id_mensaje NO es UNIQUE a proposito: asi se pueden contar los duplicados (ver v_duplicados_criticos).
CREATE TABLE IF NOT EXISTS telemetria.evento (
    id_evento      bigserial PRIMARY KEY,
    id_corrida     text NOT NULL,
    meter_id       text NOT NULL,
    transformer_id text NOT NULL,
    ts_medicion    timestamp NOT NULL,
    codigo_evento  text NOT NULL,
    categoria      text NOT NULL,
    prioridad      integer NOT NULL,
    id_mensaje     text,            -- solo los eventos criticos enviados con Reliable Messaging
    ts_emision     bigint,
    ts_persistido  bigint DEFAULT (floor(extract(epoch FROM clock_timestamp()) * 1000))::bigint
);
CREATE INDEX IF NOT EXISTS ix_evento_corrida ON telemetria.evento (id_corrida);
CREATE INDEX IF NOT EXISTS ix_evento_transformador ON telemetria.evento (transformer_id, ts_medicion);
CREATE INDEX IF NOT EXISTS ix_evento_mensaje ON telemetria.evento (id_mensaje);

-- Bandeja de entrada del Reliable Messaging (RMD): un mensaje se registra una sola vez por id_mensaje.
CREATE TABLE IF NOT EXISTS telemetria.inbox_mensaje (
    id_mensaje   text PRIMARY KEY,
    id_corrida   text NOT NULL,
    origen_id    text NOT NULL,
    seq          bigint NOT NULL,
    payload      text NOT NULL,     -- lectura serializada: 8 campos separados por '|'
    estado       text NOT NULL DEFAULT 'PENDIENTE' CHECK (estado IN ('PENDIENTE', 'PROCESADO')),
    recibido_en  timestamp NOT NULL DEFAULT now()
);
-- Apoya pendientesBandeja (ORDER BY recibido_en, origen_id, seq WHERE estado = 'PENDIENTE'): indice parcial pequeno.
CREATE INDEX IF NOT EXISTS ix_inbox_pendiente ON telemetria.inbox_mensaje (recibido_en, origen_id, seq)
    WHERE estado = 'PENDIENTE';

-- Ultimo estado conocido de cada transformador (se actualiza con upsert).
CREATE TABLE IF NOT EXISTS telemetria.estado_transformador (
    transformer_id    text PRIMARY KEY,
    circuit_id        text,
    zona              text,
    estado            text NOT NULL,
    ultimo_evento     text,
    ts_medicion       bigint,
    ts_emision_origen bigint,
    actualizado_en    timestamp NOT NULL DEFAULT now()
);

-- Reportes de las cuadrillas de campo (eventos_cuadrillas.csv).
CREATE TABLE IF NOT EXISTS telemetria.reporte_campo (
    id_reporte       text PRIMARY KEY,
    fecha_hora       timestamp,
    tecnico_id       text,
    transformer_id   text,
    meter_id         text,
    tipo_evento      text,
    prioridad        text,
    estado_atencion  text,
    ts_emision       bigint
);

-- Una fila por ejecucion de la analitica de balance (monolito o distribuida).
CREATE TABLE IF NOT EXISTS telemetria.corrida_analitica (
    id_corrida      text PRIMARY KEY,
    implementacion  text NOT NULL,
    trabajadores    integer,
    inicio          timestamp,
    fin             timestamp,
    duracion_ms     bigint,
    cpu_ms_total    bigint,
    mem_pico_mb     double precision,
    carga_maquina   text,             -- carga promedio del sistema al terminar (texto libre)
    parametros      text,
    tareas_reasignadas integer,
    filas_sin_cuadrar  integer
);

CREATE TABLE IF NOT EXISTS telemetria.balance_transformador (
    id_corrida              text NOT NULL REFERENCES telemetria.corrida_analitica (id_corrida) ON DELETE CASCADE,
    transformer_id          text NOT NULL,
    mes                     integer NOT NULL,
    circuit_id              text,
    energia_inyectada_kwh   double precision,
    energia_medidores_kwh   double precision,
    perdidas_kwh            double precision,
    porcentaje_perdidas     double precision,
    clasificacion           text,
    medidores_con_datos     integer,
    medidores_esperados     integer,
    eventos_campo           integer,
    PRIMARY KEY (id_corrida, transformer_id, mes)
);

CREATE TABLE IF NOT EXISTS telemetria.balance_circuito (
    id_corrida               text NOT NULL REFERENCES telemetria.corrida_analitica (id_corrida) ON DELETE CASCADE,
    circuit_id               text NOT NULL,
    mes                      integer NOT NULL,
    energia_inyectada_kwh    double precision,
    energia_medidores_kwh    double precision,
    perdidas_kwh             double precision,
    porcentaje_perdidas      double precision,
    transformadores_criticos integer,
    PRIMARY KEY (id_corrida, circuit_id, mes)
);

-- Balance mensual de referencia entregado con el dataset (balance_mensual_referencia.csv).
CREATE TABLE IF NOT EXISTS telemetria.balance_referencia (
    transformer_id          text NOT NULL,
    mes                     integer NOT NULL,
    circuit_id              text,
    energia_inyectada_kwh   double precision,
    energia_medidores_kwh   double precision,
    perdidas_kwh            double precision,
    porcentaje_perdidas     double precision,
    clasificacion           text,
    PRIMARY KEY (transformer_id, mes)
);
