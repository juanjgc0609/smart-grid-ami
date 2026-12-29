# Smart Grid AMI

El sistema recibe la telemetría de medidores inteligentes, clasifica y prioriza eventos (cortes, fraude, sobrecarga), mantiene el estado de la red, notifica en tiempo real a los operadores de cada zona y calcula el balance energético mensual y las pérdidas no técnicas sobre un año de mediciones. Hay dos implementaciones del mismo comportamiento: un monolito de línea base y una arquitectura distribuida en Java con ZeroC ICE (Broker, Asynchronous Queuing, Reliable Messaging, Observer, MVC, Proxy y Master-Worker). Un simulador concurrente de medidores, macromedidores y terminales de campo genera la carga para ambas.

El diseño, los diagramas y los resultados están en `docs/Informe Arquitectura SmartGrid AMI.pdf`. El modelo UML está en `model/SmartGrid AMI Architecture.vpp`.

## Estructura

| Ruta | Contenido |
|---|---|
| `src/monolito-base/` | Línea base: un proceso, llamadas síncronas, analítica secuencial |
| `src/arquitectura-distribuida/` | 9 servicios: registro, repositorio, cola, ingesta, procesador-eventos, estado-red, acceso, analitica-maestro, analitica-trabajador |
| `src/simulador-ami/` | Simulador de dispositivos y consola de campo |
| `src/cliente-operador/` | Consola del operador, sonda de latencia y lanzador de la analítica |
| `src/cliente-web/` | Cliente web (Spring Boot y React) |
| `src/consumidor-externo/` | Cliente de consulta externa (R14) |
| `src/comun/` | Contrato Slice (`ami.ice`) y lógica compartida |
| `src/config/`, `src/sql/`, `src/scripts/` | Configuración, esquema de base de datos y scripts de arranque y experimentos |
| `src/resultados/experimentos/` | Evidencia de las corridas medidas |

## Requisitos

- Java 17 y Bash (en Windows, Git Bash).
- ZeroC ICE 3.7: Gradle descarga los jars, pero hace falta el compilador `slice2java` en el `PATH` (en Windows basta con exportar `ICE_HOME`).
- PostgreSQL, solo para el modo `jdbc`. El modo `memoria` funciona sin base de datos.

## Compilar

```bash
cd src
export ICE_HOME="C:\Program Files\ZeroC\Ice-3.7.10"   # solo en Windows
./gradlew build installDist
```

Todos los comandos siguientes se ejecutan desde `src/`. En una máquina sin acceso a Maven Central se puede omitir el cliente web con `./gradlew -PsinWeb build installDist`.

## Preparar los datos

Para probar sin el dataset anual, genere una muestra pequeña y su índice (los `.cfg` ya apuntan a esta carpeta):

```bash
./gradlew :comun:generarMuestra -Pargs="datos-muestra/m1"
./gradlew :comun:construirIndice -Pargs="datos-muestra/m1/telemetria_ami_piloto.csv datos-muestra/m1/indice"
```

El dataset anual (47,3 GB) vive en la máquina 205m05 y no se copia. Para usarlo hay que construir su índice con `construirIndice` y apuntar a él en los `.cfg` (`Ami.Dataset` y `Ami.Indice` en el monolito y el maestro, `Ami.Dataset` en el trabajador, `Dataset.Carpeta` e `Indice.Carpeta` en el simulador).

Modo `jdbc` (opcional): exporte `AMI_BD_URL`, `AMI_BD_USUARIO` y `AMI_BD_CLAVE`, y cree el esquema, la topología y los usuarios:

```bash
./gradlew :comun:ejecutarSql -Pargs="sql/01_esquema.sql"
./gradlew :comun:cargarDatos -Pargs="datos-muestra/m1"
./gradlew :comun:ejecutarSql -Pargs="sql/02_semilla.sql sql/03_vistas_metricas.sql"
```

Usuarios de demostración: `operador01` a `operador30`, `analista01`, `admin01` y `regulador01`, con la clave igual al usuario. Las claves reales nunca van en archivos: se pasan en `AMI_CLAVE` (usuario de la aplicación) y `AMI_BD_CLAVE` (PostgreSQL).

## Ejecutar

Monolito (puerto 11000):

```bash
bash scripts/iniciar_monolito.sh --fondo config/monolito-memoria.cfg   # o config/monolito.cfg para jdbc
```

Distribuida (registro en el puerto 10000):

```bash
bash scripts/iniciar_distribuida.sh --trabajadores 2           # agregar --jdbc para usar PostgreSQL
bash scripts/estado_distribuida.sh
```

Con el servidor arriba, en otras consolas (usar `monolito` o `distribuida` según el servidor):

```bash
# Simulador de dispositivos (cada corrida con un IdCorrida nuevo)
bash scripts/iniciar_simulador.sh distribuida --Simulador.IdCorrida=demo-01 --Simulador.DuracionSeg=60

# Consola del operador: login operador01 operador01, estado, alertas, transformadores, salir
bash scripts/iniciar_cliente.sh distribuida

# Cliente web en http://localhost:8090
./gradlew :cliente-web:bootJar
bash scripts/iniciar_web.sh distribuida

# Analítica anual (balance y pérdidas)
AMI_CLAVE=analista01 cliente-operador/build/install/cliente-operador/bin/lanzador-analitica \
  config/lanzador-analitica.cfg --Lanzador.Trabajadores=2 --Lanzador.Etiqueta=demo

# Consulta externa (R14), después de una corrida de analítica
./gradlew :consumidor-externo:installDist
AMI_CLAVE=regulador01 bash scripts/iniciar_consumidor_externo.sh distribuida regulador01 "<zona>" 1 12
```

Para el monolito, el lanzador usa `config/lanzador-analitica-monolito.cfg`. Para inyectar eventos a mano, agregue `--Simulador.Terminal=true --Simulador.TerminalesCampo=2` al simulador y use comandos como `inyectar medidor SM-0001 LAST_GASP` o `inyectar transformador T-101 OVERLOAD`.

Detener:

```bash
bash scripts/detener_distribuida.sh
bash scripts/detener_monolito.sh
```

Los procesos en primer plano (simulador, consola, sonda) se cierran escribiendo `salir`.

## Desplegar en varias máquinas

Cada máquina arranca solo sus servicios con una copia propia de los `.cfg` que lleva su IP y la dirección del registro:

```bash
AMI_CONFIG_DIR=<carpeta con los .cfg de esta máquina> bash scripts/iniciar_distribuida.sh registro cola estado-red
```

`scripts/config_por_host.sh` genera esas copias. El repositorio, el maestro y los trabajadores de analítica deben quedar en la máquina que tiene el dataset. `scripts/serie_b.sh` automatiza el despliegue del Experimento B en cuatro máquinas del laboratorio.

## Reproducir los experimentos

Los experimentos A1 (ingesta), A1f (caídas), A1p (pérdida), A2 (analítica), A2c, A2d y B tienen un script por serie en `src/scripts/` (`experimento_ingesta.sh`, `experimento_analitica.sh`, `serie_a1f.sh`, `serie_perdida.sh`, `serie_a2c.sh`, `serie_a2d.sh`, `serie_b.sh`). Los parámetros de cada uno y el orden de uso están en `src/scripts/LEEME.md`, y el protocolo y los resultados en la Sección 5 del informe. En modo `jdbc` la base se limpia entre repeticiones con `scripts/limpiar_bd.sh`.

## Autores

Jhoan Manuel Tovar, Juan Pablo Martínez y Juan José Gordillo ([@juanjgc0609](https://github.com/juanjgc0609)).
