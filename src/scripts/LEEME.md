# Scripts de Smart Grid AMI

## Experimentos

`experimento_ingesta.sh` automatiza series locales, sin fijar cargas ni criterios del
protocolo. Requiere los lanzadores de `./gradlew installDist`, configuraciones y datos
ya preparados. No admite otros procesos administrados vivos y no sobrescribe una
repetición ni reutiliza un `outbox/<id>` existente. No ejecutar otros lanzadores
durante una serie. El modo `memoria` sirve para pruebas locales; las medidas de
persistencia requieren `jdbc` con `AMI_BD_CLAVE` exportada, nunca en argumentos.

Ejemplo de uso para una futura prueba local (no representa resultados medidos):

```bash
bash scripts/experimento_ingesta.sh --destino monolito --modo memoria \
  --etiqueta prueba-local --repeticiones 2 --al-fallar continuar -- \
  --Simulador.DuracionSeg=10 --Simulador.Factor=10
bash scripts/resumen_experimento.sh prueba-local
```

Para la distribuida, sustituir `--destino monolito` por `--destino distribuida` y
añadir `--trabajadores N` si corresponde. `--sonda SEGUNDOS` activa la sonda;
`--operadores N` cambia su número de operadores (30 por defecto); `--sonda-vigilancia SEG` (0 por defecto) activa la
vigilancia de suscripción de la sonda (ver "Escenarios de caída"). Se espera su
confirmación de suscripción antes de lanzar el simulador. La duración de la sonda
y del simulador la decide el equipo: se espera a ambos antes de apagar el servidor.
`AMI_ESPERA_SEG` controla los plazos de arranque y apagado existentes.
`--al-fallar abortar` es el valor predeterminado; `continuar` intenta las restantes.
`--drenar SEG` (0 por defecto) espera esos segundos entre el fin del simulador y el
apagado del servidor, para que la cola y el procesador de la distribuida terminen; se
registra en `parametros.txt`. Si el simulador falla, la sonda se detiene de inmediato.
Si el extra `--Simulador.DuracionSeg=N` es mayor que `--sonda`, se avisa por stderr;
si la duración viene del `.cfg`, el script no la compara: revisarlo a mano.

`--antes-de-cada-rep "comando"` ejecuta el comando (con `bash -c`, salida en
`orquestacion.log`) antes de arrancar el servidor en cada repetición, p. ej. para
truncar las tablas de PostgreSQL. Si falla, la repetición queda `FALLIDA` y no se
arranca nada.
`--despues-de-cada-rep "comando"` es el simétrico: se ejecuta con `bash -c` al terminar
cada repetición correcta, con los servicios ya detenidos, y exporta `AMI_REP_DIR` (carpeta
`r<N>`, ruta absoluta), `AMI_REP_ETIQUETA`, `AMI_REP_DESTINO` y `AMI_REP_ID_CORRIDA`
(`<etiqueta>-<destino>-r<N>`). Si falla, la repetición queda `FALLIDA`. Sirve para recoger
evidencia de la base (`conteo_bd.sh`) antes de que la limpieza de la repetición siguiente la
borre. Salida en `orquestacion.log`. Reiniciar el servidor no limpia PostgreSQL: **sin limpieza entre
repeticiones una serie `jdbc` no es válida**; el script imprime una ADVERTENCIA por
stderr, la deja en `parametros.txt` y continúa. `parametros.txt` también guarda si el
árbol Git está limpio o con cambios sin confirmar (y cuántos archivos). En un despliegue
copiado sin `.git` (como `~/ami/src` en 205m05) el script exige un archivo
`VERSION_GIT.txt` en `proyecto/src` con la revisión desplegada, la copia a `git_head`
y deja `git_estado=desconocido (despliegue sin .git)`; sin Git ni ese archivo no arranca. La semilla es
la misma en todas las repeticiones: la carga es idéntica y solo varía el sistema.

Las propiedades tras `--` se conservan como argumentos independientes, sin `eval`;
entrecomillar valores con espacios. El script reserva `Simulador.IdCorrida`,
`Simulador.Outbox`, `Simulador.Destino` y `Resultados.Carpeta` para evitar mezclar
evidencias; no acepta claves por argumentos. El identificador es
`<etiqueta>-<destino>-r<N>` y la etiqueta solo admite letras, cifras, punto, guion
y guion bajo, comenzando por letra o cifra. Usar otra etiqueta al repetir la serie.

Cada repetición inicia un servidor nuevo y lo detiene con los scripts existentes
(comando `salir`, que escribe la fila final). Guarda en
`resultados/experimentos/<etiqueta>/<destino>/r<N>/` los CSV del simulador, los CSV
de servicios, la salida de la sonda opcional, logs, copias de configuración y
`parametros.txt` con fecha, host, revisión Git, versión Java y comandos exactos.
Las copias cambian únicamente la carpeta de métricas; los `.cfg` originales no se
modifican. Las rutas y datos originales se interpretan desde `proyecto/src`.
Los CSV se escriben directamente en carpetas exclusivas para evitar colisiones por
fecha o recoger archivos de otra corrida; los logs de servicios se copian al cerrar.
El outbox se conserva fuera del experimento para inspeccionar críticas pendientes.

Un error crea `FALLIDA.txt`. Ctrl+C también cierra los procesos. Si falla el apagado
ordenado se fuerza la salida y se marca la repetición: sus métricas pueden carecer
de fila final y no deben tratarse como una medida válida. Reiniciar procesos no
reinicializa PostgreSQL: la preparación del estado de la base pertenece al protocolo.

`resumen_experimento.sh <etiqueta>` genera `resumen.csv`, con una fila por carpeta de
repetición (en orden numérico r1, r2, ..., r10) y las columnas del resumen del
simulador copiadas por nombre. Primero van `destino,repeticion,estado`; `estado` es
`ok` o `FALLIDA` (existe `FALLIDA.txt`) y al final se imprime el conteo de cada una
por destino. Los promedios deben hacerse solo sobre `estado=ok`. `resumen.csv` resume
solo el CSV del simulador; la fila final de los servidores queda en `servicios/*.csv`
de cada repetición. `destino` aparece una sola vez, conservando su nombre.
El resto conserva el orden de primera aparición. Una repetición sin resumen queda
con las celdas métricas vacías; consultar siempre su `FALLIDA.txt`. No se recalcula
ninguna métrica. Las críticas confiables de la distribuida quedan fuera de
`enviados`, `aceptados`, throughput, `success_rate` y `lat_*`; para compararlas con
el monolito usar su bloque `criticas_*` y `criticas_<id>.csv`, según los hallazgos.
La latencia de la sonda mezcla subidas y bajadas de estado, como indica su programa.

**`resultados/experimentos/` está versionado y debe contener únicamente corridas
reales. No guardar ejemplos, cifras inventadas ni pruebas de humo como mediciones.**
Estos scripts no ejecutan la analítica anual ni sustituyen el protocolo experimental
que debe acordar el equipo para las cargas, fallos, observadores y métricas.

Desde `proyecto/src`, con Java 17 y los lanzadores de `./gradlew installDist`.
En Windows, usar Git Bash y exportar antes
`ICE_HOME="C:\Program Files\ZeroC\Ice-3.7.10"`. Los jars usan ICE 3.7.9;
el compilador Slice de Windows es 3.7.10 (desviación conocida).
En Linux, ejecutar `chmod +x gradlew scripts/*.sh` si faltan permisos.
Los scripts cambian a la raíz Gradle; las rutas de configuración se interpretan allí.

## Terminal de campo

Activar en primer plano con `scripts/iniciar_simulador.sh monolito --Simulador.Terminal=true`
(o sustituir `monolito` por `distribuida`).

- `ayuda`: muestra la sintaxis.
- `codigos`: lista dos grupos: criticos (de la tabla `Eventos.*`; entrega confiable en la distribuida) y alertas (`VOLTAGE_SAG`, `OVERLOAD`; viajan en el lote normal).
  Solo lista como alertas las conocidas; `inyectar` acepta ademas cualquier otro codigo no critico definido con `Eventos.*` en la configuracion.
- `estado`: muestra corrida, contadores y solicitudes pendientes del terminal.
- `inyectar medidor SM-0001 LAST_GASP`: solicita un evento para ese dispositivo seleccionado; admite macromedidores.
- `inyectar transformador T-101 TAMPER_ALARM`: solicita un evento en su macromedidor.
- `inyectar terminal TP-T-101 VOLTAGE_SAG`: solicita un evento en el Terminal Portatil de Campo (ver abajo); requiere `Simulador.TerminalesCampo` >= 1.
- `salir`: termina la corrida y guarda los CSV mediante el apagado habitual.

Cada solicitud se aplica a la proxima lectura NORMAL del dispositivo, en orden de llegada;
no reemplaza eventos reales. Usa el mismo inyector y envio que las inyecciones programadas,
con origen `INYECTADO_TERMINAL` en `criticas_<id>.csv` y `TERMINAL` en `inyecciones_<id>.csv`.
En la distribuida pasa por `EmisorConfiable`. Una solicitud encolada todavia no es un envio:
puede quedar sin inyectar si se agota la fuente o termina la corrida (se avisa al cerrar).
Se admiten hasta 1000 solicitudes pendientes por transformador; al llenarse se rechazan nuevas.
Los errores de comando no detienen la corrida. EOF solo cierra el lector del terminal.
Los identificadores deben coincidir exactamente con los de la seleccion.
Se acepta cualquier codigo inyectable: los criticos (`LAST_GASP`, `TAMPER_ALARM`...) y las alertas
`VOLTAGE_SAG` (caida de tension) y `OVERLOAD` (sobrecarga); `NORMAL` y los desconocidos se rechazan.
Las alertas no son criticas: no usan la ruta confiable, viajan en el lote normal y llevan al transformador a Alerta.
`inyecciones_<id>.csv` registra criticos y alertas; `criticas_<id>.csv` y la columna `criticas` del resumen, solo criticos.
`Simulador.EventosProgramados` acepta los mismos codigos (pero no ids de TP).
Este terminal emite telemetria R12; la reproduccion de `eventos_cuadrillas.csv` como `ReporteCampo` no esta implementada.

### Terminal Portatil de Campo (dispositivos `TP-<transformador>`)

Con `Simulador.TerminalesCampo=N` (por defecto 0; error si supera los transformadores seleccionados)
se crea un dispositivo `TP-<transformador>` (ej. `TP-T-101`) en cada uno de los N primeros transformadores.
Cada `Simulador.TerminalCadenciaTicks` ticks (por defecto 10; el primero es el tick 0) emite una lectura R12 con el
`tsMedicion` y el voltaje de su macromedidor, potencia 0 y energia 0, por el mismo canal y emisor que el resto.
No recibe inyecciones aleatorias, ni programadas; solo las de la consola (`inyectar terminal <TP-id> <codigo>`).
Una inyeccion sobre un TP se aplica en su siguiente lectura, que puede tardar hasta `Simulador.TerminalCadenciaTicks` ticks;
mientras tanto aparece en `solicitudes_terminal_pendientes` del comando `estado`, y si la corrida termina antes no se emite (se avisa por stderr).
El plan nominal suma `TerminalesCampo / TerminalCadenciaTicks` dispositivos equivalentes; es una aproximacion (el TP emite tambien en el tick 0),
con un sesgo pequeno e igual en las dos arquitecturas.
El resumen tiene la columna nueva `lecturas_terminal` (al final). Cuenta las lecturas emitidas por los TP, incluidas las criticas inyectadas a un TP;
en la distribuida esas criticas van por la ruta confiable y no suman a `enviados`, asi que `lecturas_terminal` no es un subconjunto exacto de `enviados`. Las lecturas `TP-*` quedan en `telemetria.lectura`:
una consulta futura sobre esa tabla debe excluir `meter_id LIKE 'TP-%'`. No alteran el balance energetico (se calcula del CSV).
El estado de un transformador solo sube: si ya esta en Alerta o peor, `OVERLOAD` no notifica de nuevo.

## Distribuida

Verificado el 2026-11-14 en Windows/Git Bash, modo memoria:
`iniciar_distribuida.sh` (nueve servicios), `estado_distribuida.sh`,
`detener_distribuida.sh` dos veces seguidas (es idempotente),
`iniciar_distribuida.sh --trabajadores 2` e `iniciar_distribuida.sh registro cola ingesta`.
**Probado en humo el 15 de noviembre en 205m05 (Ubuntu 24.04, bash 5.2, mawk):** los 9
servicios y el monolito, en memoria y en `jdbc`, con `experimento_ingesta.sh` (1
repetición, sonda y `--drenar`) y `resumen_experimento.sh`. **No probado:** el
despliegue en varias máquinas, `iniciar_distribuida.sh --jdbc --trabajadores N` con la
analítica, y una serie `jdbc` de varias repeticiones con limpieza entre ellas.

```bash
scripts/iniciar_distribuida.sh
scripts/estado_distribuida.sh
scripts/detener_distribuida.sh
```

El modo predeterminado es memoria: usa `repositorio-memoria.cfg` y requiere
la muestra `datos-muestra/m1` ya existente. Los demás servicios usan su `.cfg`
habitual. Orden: registro, repositorio, cola, estado-red, maestro, acceso,
procesador, ingesta y trabajadores. Con un trabajador son nueve procesos Java.
La parada recorre el orden inverso y es idempotente.

Otros ejemplos de uso (los dos primeros ya se ejecutaron en modo memoria, ver arriba):

```bash
scripts/iniciar_distribuida.sh --memoria --trabajadores 2
scripts/iniciar_distribuida.sh registro cola ingesta
# Sin probar: con PostgreSQL preparado y AMI_BD_CLAVE ya exportada:
scripts/iniciar_distribuida.sh --jdbc --trabajadores 2
```

`--trabajadores N` se ignora si no se arranca el servicio `analitica-trabajador`
(por ejemplo, con un subconjunto que no lo incluye).

El subconjunto no añade dependencias: las ausentes deben estar en otras máquinas
o se acepta que algunas operaciones fallen. Para repartir, preparar copias de los
`.cfg` con IP, `Registro.Proxy` y puertos correctos, y usar
`AMI_CONFIG_DIR=ruta/a/config scripts/iniciar_distribuida.sh registro cola ingesta`.
El estado solo enumera procesos locales.

Puertos predeterminados: registro 10000, repositorio 10080, cola 10020,
estado-red 10040, maestro 10060, acceso 10050, procesador 10030, ingesta 10010.
Los trabajadores parten del puerto del `.cfg` (10070), incrementan uno por instancia
y saltan 10080. Su `Ami.IdInstancia` incluye servicio, host y puerto; cada proceso
usa un nombre local `analitica-trabajador-N`. Al cambiar configuraciones, evitar
solapamientos de puertos. El número de trabajadores debe ser positivo y caber en
los puertos disponibles. Para analítica con muchos hilos, ajustar el pool del maestro
(el `.cfg` explica la relación); arrancar N procesos no recalibra ese pool.

Cada proceso escribe `resultados/logs/<nombre>.log`. Sus archivos de control están
en `resultados/pids/`: PID del lanzador que ejecuta Java, puerto, entrada de comandos
y PID de `tail`, que alimenta esa entrada. Ambas carpetas ya están ignoradas por Git.
El arranque espera la línea `escuchando en` del log nuevo, emitida tras activar el
adaptador. `AMI_ESPERA_SEG` cambia el plazo por servicio (45 s por defecto).
Un fallo conserva los PID de procesos que sigan vivos: ejecutar la parada para cerrar
un arranque parcial. Reiniciar un proceso vivo da error y conserva su log.

Cada servicio lee `salir` de un archivo alimentado por `tail -f`, y no de la terminal:
los servicios se apagan con el comando `salir` por la entrada estándar para escribir
la fila final de métricas, y en segundo plano no hay terminal de la que leer.
Tras la caída de un servicio hay que ejecutar `detener_distribuida.sh` para limpiar
el `tail` y el PID que quedaron.
Ese `tail` ignora SIGINT a propósito (`trap "" INT` en `distribuida_comun.sh`), para
que un Ctrl+C o una interrupción del experimento no corte la entrada del servicio
antes de que `detener_*` le mande `salir`. Un Ctrl+C real en Git Bash (Windows) no se
probó a mano; la señal de consola puede llegar también a los `java.exe`.

La parada envía `salir`, espera la salida y retira los archivos de control y el
alimentador. Si vence el plazo, conserva los archivos y falla sin detener dependencias;
revisar el log y reintentar. No borrar `resultados/pids/` mientras haya servicios vivos.
Si un script fue interrumpido y dejó `.operacion`, revisar los procesos antes de retirar
ese directorio de bloqueo. `estado_distribuida.sh` informa vida por PID y puerto
registrado; no hace una llamada ICE de salud.

## Monolito y clientes

`iniciar_monolito.sh --fondo config/monolito-memoria.cfg` seguido de
`detener_monolito.sh` se verificó el 2026-11-14 en Windows/Git Bash. Otros ejemplos de uso:

```bash
scripts/iniciar_monolito.sh config/monolito-memoria.cfg
scripts/iniciar_simulador.sh monolito --Simulador.DuracionSeg=20
scripts/iniciar_simulador.sh distribuida --Simulador.DuracionSeg=20
scripts/iniciar_cliente.sh distribuida
scripts/iniciar_sonda.sh --Cliente.Modo=registro '--Registro.Proxy=RegistroServicios:tcp -h 127.0.0.1 -p 10000'
```

`iniciar_monolito.sh` mantiene su ejecución en primer plano (apagar escribiendo
`salir` en esa consola). `--fondo`, como primer argumento, habilita log y PID para
`detener_monolito.sh`; este último solo administra esa ejecución en segundo plano.
El `.cfg` predeterminado del monolito usa JDBC y el puerto predeterminado es 11000.
En `--fondo` el endpoint se configura en el `.cfg`, para registrar el puerto correcto.

Cada corrida del simulador hacia la distribuida debe usar un `Simulador.IdCorrida`
nuevo o vaciar `outbox/<id>`: un outbox con restos se reenvía al arrancar.

Simulador, cliente y sonda siguen en primer plano y aceptan sus sobrescrituras
`--Propiedad=valor`. La sonda necesita arrancar antes del simulador para observar
cambios. `distribuida_comun.sh` es una biblioteca interna, no un lanzador.
Los lanzadores Gradle respetan `JAVA_OPTS` para memoria de la JVM; no se fija un
tamaño sin medir. Las claves se pasan exclusivamente por `AMI_BD_CLAVE` y `AMI_CLAVE`,
nunca se escriben en archivos ni se añaden como argumentos de estos scripts.

## Cliente web

`iniciar_web.sh [distribuida|monolito] [--registro IP:PUERTO] [--callback IP] [--puerto N] [--abierto] [--fondo]`
arranca `cliente-web/build/libs/cliente-web.jar` (`./gradlew :cliente-web:bootJar`) con `config/cliente-web.cfg`
o `config/cliente-web-monolito.cfg`. Escucha en `127.0.0.1:8090` salvo `--abierto`. Con los servicios en otra
máquina, `--callback` debe ser la IP de esta máquina (estado-red le abre conexión para los callbacks). Con
`--fondo` deja el log en `resultados/logs/cliente-web.log` y el PID en `resultados/pids/cliente-web.pid`
(detener con `kill "$(cat resultados/pids/cliente-web.pid)"`). Detalle en `cliente-web/README.md`.

## Consulta externa (R14, escenario 4b)

`iniciar_consumidor_externo.sh` lanza el cliente de un tercero (por ejemplo un regulador). Consulta los
índices de calidad (energía inyectada y medida, % de pérdidas, transformadores de alto riesgo, cortes
`LAST_GASP` y hundimientos `VOLTAGE_SAG`) y el historial de consumo por transformador y mes de **una
zona**. Es el mismo cliente contra las dos arquitecturas; solo cambia el `.cfg`.

```bash
./gradlew :consumidor-externo:installDist
AMI_CLAVE=regulador01 scripts/iniciar_consumidor_externo.sh distribuida regulador01 "<zona>" 1 12
AMI_CLAVE=regulador01 scripts/iniciar_consumidor_externo.sh monolito regulador01 "<zona>" 1 12
```

- Argumentos: `[monolito|distribuida] <usuario> <zona> <mesDesde> <mesHasta>`. La clave va **solo** en
  `AMI_CLAVE` (nunca como argumento: se vería en la lista de procesos). Sin esa variable el script falla.
- Códigos de salida: 0 bien, 1 error, 2 acceso denegado (imprime `DENEGADO: <razón>`).
- `regulador01` (clave igual al usuario, solo demostración) tiene rol `OPERADOR` y **una** zona: la menor
  (`min(zona)`) de la topología, tanto en memoria como en `sql/02_semilla.sql`. En la muestra `m1` es
  `Comuna 1 (Zona Muestra / Santa Mónica)`. Una base ya sembrada necesita volver a ejecutar
  `sql/02_semilla.sql` (es idempotente) para crear el usuario.
- Distribuida: el Proxy de protección `ProxyAccesoConsultaExterna` vive en `acceso` (puerto 10050, identidad
  `ConsultaExterna`); comprueba la sesión y la zona y delega en `ConsultaExternaI` (en `repositorio`, anunciado
  como `ConsultaExterna.Interno`). El tercero NO usa el registro: su `.cfg`
  (`config/consumidor-externo-distribuida.cfg`) trae proxies directos al puerto 10050. Monolito: el mismo
  contrato en el adaptador `Monolito` (puerto 11000, `config/consumidor-externo-monolito.cfg`).
- Limitación de seguridad: el RealSubject (`ConsultaExternaI`) confía en las zonas de la credencial que le pasa el
  Proxy; la protección depende de que el puerto del repositorio solo sea accesible desde la máquina de `acceso`
  (misma limitación que `estado-red`, regla C5; no se configuró IceSSL).
- Errores: el tercero solo ve los mensajes de validación propios (rango de meses inválido, sin corrida
  publicada, la corrida publicada no existe o no tiene balances, topología no cargada, zona no permitida). Cualquier otro fallo
  (base de datos, bug) responde `consulta externa no disponible` y el detalle queda en el log del servidor.
  Monolito y distribuida responden igual. El rol Operador puede usar la consulta en su zona (`regulador01` lo comparte).
- Los datos salen de la corrida de analítica indicada en `Ami.CorridaPublicada` (en `repositorio*.cfg` y
  `monolito*.cfg`); vacía = la última corrida guardada. Sin ninguna corrida, el servicio responde
  `no hay corrida de analitica publicada`: hay que ejecutar antes la analítica (lanzador).
- Los cortes y hundimientos salen de `telemetria.evento` (lo recibido en operación; en modo memoria, los
  últimos 10.000 eventos), mientras las pérdidas salen de la corrida sobre el año histórico: son fuentes
  distintas. No hay SAIDI/SAIFI (no existe evento de restablecimiento) ni historial por medidor.
- Si la consola de Windows no es UTF-8, el nombre de la zona puede verse con caracteres cambiados en la
  salida, aunque la consulta funciona (se comprobó el 15 de noviembre).

Humo del 15 de noviembre en Windows/Git Bash, modo memoria, muestra `m1` (humo, **no** una medida): simulador
20 s con `LAST_GASP` inyectado, lanzador de la analítica (meses 1 y 2), consumidor con su zona (dos tablas,
código 0) y con una zona ajena (`DENEGADO`, código 2), contra la distribuida y contra el monolito. La salida
quedó en `resultados/humo_consulta_externa/`. **Sin probar:** con PostgreSQL (`contarEventos`,
`ultimaCorrida` y la semilla de `regulador01`), en Linux ni repartido en varias máquinas.

## Limpieza, evidencia de la base y series de analítica anual

Estado de pruebas: los scripts se ejecutaron en Windows en modo memoria (ganchos, límite,
interrupciones y resumen; `experimento_analitica.sh` con monolito y distribuida). Siguen
**SIN probar contra PostgreSQL**: `limpiar_bd.sh`, `conteo_bd.sh`, `comparar_balances.sh` con
datos reales (solo se probó con CSV hechos a mano) y el modo `jdbc`.

### limpiar_bd.sh

Ejecuta `sql/04_limpiar_corridas.sql` con `EjecutorSql` y las bibliotecas de
`arquitectura-distribuida/repositorio/build/install/repositorio/lib/*`.
Borra **todas** las corridas de la base (la máquina es compartida): lecturas (incluidas
particiones), eventos, inbox, estado, reportes de campo, corridas de analítica y sus balances.
Conserva topología, usuarios y `telemetria.balance_referencia`. No borra outbox ni CSV.
Exige, antes de conectarse:

- `AMI_BD_URL` (sin parámetros ni credenciales) y `AMI_BD_USUARIO`.
- `AMI_BD_CLAVE` no vacía (nunca en archivos ni argumentos).
- `AMI_LIMPIAR_CONFIRMA` igual al nombre de la base (lo que sigue a la última `/` de
  `AMI_BD_URL`). Si falta o no coincide, el error dice qué exportar y sale con 1. La URL debe cumplir
  `jdbc:postgresql://host[:puerto]/base` (base con letras, dígitos y `_`); cualquier otra forma
  (`jdbc:postgresql://host`, `host:puerto`, parámetros, credenciales) se rechaza antes de comparar.
- Ningún argumento (se rechaza con el uso y salida 1). `--help` muestra el uso y sale con 0.

Detener antes todos los servicios, también los de otras máquinas: el script solo detecta los
procesos locales administrados. Verificar que `AMI_BD_URL` coincide con `Bd.Url` del servidor.
El SQL usa `SET LOCAL lock_timeout = '10s'`: `TRUNCATE` pide bloqueo exclusivo y, si otra
sesión tiene una transacción abierta, esperaría sin límite; así falla a los 10 s.
La secuencia `id_evento` no se reinicia con la limpieza (es inocuo).

```bash
export AMI_BD_URL=jdbc:postgresql://localhost:5544/smartgrid_prueba AMI_BD_USUARIO=ami
export AMI_BD_CLAVE=...                  # solo en el entorno
# La confirmación va solo en la línea del comando (nota: no la exporte en la sesión).
AMI_LIMPIAR_CONFIRMA=smartgrid_prueba bash scripts/limpiar_bd.sh
# Gancho compatible con experimento_ingesta.sh y experimento_analitica.sh:
# --antes-de-cada-rep "AMI_LIMPIAR_CONFIRMA=smartgrid_prueba bash scripts/limpiar_bd.sh"
```

### conteo_bd.sh (evidencia de la base antes de limpiar)

Solo ejecuta `SELECT` con `ConsultaSqlMain` (en `comun`, JDBC puro, un CSV con cabecera por
consulta; también existe la tarea `./gradlew :comun:consultaSql -Pargs="consulta.sql salida.csv"`).
Usa `AMI_BD_URL`, `AMI_BD_USUARIO` y `AMI_BD_CLAVE`. Las consultas están en `sql/consultas/`.

- `conteo_bd.sh salida.csv`: por `id_corrida`, filas en `telemetria.lectura`, `telemetria.evento`
  e `telemetria.inbox_mensaje`. Además `salida_metricas.csv` (vista `v_metricas_corrida`) y
  `salida_duplicados.csv` (vista `v_duplicados_criticos`) y `salida_criticas.csv` (eventos por código, con `id_mensaje` distintos).
- `conteo_bd.sh --balances salida.csv`: `salida.csv` es `corrida_analitica`; además
  `salida_balance_transformador.csv` y `salida_balance_circuito.csv`.

`ConsultaSqlMain` abre la conexión en solo lectura (`setReadOnly(true)`, sin autocommit y con
`rollback` al final): el motor rechaza cualquier escritura aunque el `.sql` no sea un `SELECT`.
Una ruta relativa se cuenta desde `proyecto/src`; en los ganchos usar `$AMI_REP_DIR` (absoluta).

```bash
bash scripts/experimento_ingesta.sh --destino monolito --modo jdbc --etiqueta ej --repeticiones 2 \
  --antes-de-cada-rep 'AMI_LIMPIAR_CONFIRMA=smartgrid_prueba bash scripts/limpiar_bd.sh' \
  --despues-de-cada-rep 'bash scripts/conteo_bd.sh "$AMI_REP_DIR/conteo_bd.csv"' -- --Simulador.DuracionSeg=10
bash scripts/experimento_analitica.sh --destino monolito --modo jdbc --etiqueta ej2 --repeticiones 2 \
  --antes-de-cada-rep 'AMI_LIMPIAR_CONFIRMA=smartgrid_prueba bash scripts/limpiar_bd.sh' \
  --despues-de-cada-rep 'bash scripts/conteo_bd.sh --balances "$AMI_REP_DIR/balances_bd.csv"'
```

### experimento_analitica.sh

Opciones: `--destino monolito|distribuida`, `--modo memoria|jdbc`, `--etiqueta ID`,
`--repeticiones N`, `--trabajadores "1 2 4 8"` (solo distribuida), `--antes-de-cada-rep "cmd"`,
`--despues-de-cada-rep "cmd"`, `--limite SEG` (3600 por defecto), `--espera-trabajadores SEG`
(10 por defecto), `--caida-esperada SERVICIO` (ver "Escenarios de caída") y `--al-fallar abortar|continuar` (abortar por defecto). Sin argumentos muestra
el uso y falla. Exige `AMI_CLAVE` exportada y, en JDBC, `AMI_BD_CLAVE`.
No escribir secretos en los ganchos: su texto queda en `parametros.txt`.
El modo memoria es para comprobaciones; JDBC sin gancho de limpieza avisa y no produce una
serie válida del protocolo.

- `--limite SEG`: si el lanzador no termina en ese tiempo se detiene (como en una interrupción)
  y la repetición queda `FALLIDA`. Antes `wait` esperaba para siempre si el maestro se colgaba.
- `--espera-trabajadores SEG`: en la distribuida el script espera "escuchando en", pero los
  trabajadores se anuncian al maestro algo después y no dejan una línea propia en el log; sin
  esta pausa el lanzador podía fallar con "trabajadores disponibles insuficientes". Es una pausa
  fija antes de lanzar (no aplica al monolito); subirla si hay muchos trabajadores.
- `--despues-de-cada-rep "cmd"`: igual que en ingesta, con `AMI_REP_DIR`, `AMI_REP_ETIQUETA` y
  `AMI_REP_DESTINO`. Solo tras repeticiones correctas, con los servicios ya detenidos.
  **Advertencia:** no corre en repeticiones `FALLIDA`; con `--al-fallar continuar`, la limpieza
  siguiente (`--antes-de-cada-rep`) borra la evidencia de la repetición fallida.
- Una interrupción durante el cierre ya no apaga dos veces la misma repetición.

```bash
# Ejemplo de interfaz, no una medida del protocolo:
bash scripts/experimento_analitica.sh --destino distribuida --modo memoria \
  --trabajadores "1 2 4 8" --repeticiones 2 --etiqueta prueba-analitica --limite 900 -- \
  --Lanzador.MesDesde=1 --Lanzador.MesHasta=12
# Para monolito, omitir --trabajadores y cambiar --destino.
```

### Limitar los meses (experimento 5b) y caché de disco

No hace falta una opción nueva: los meses se limitan con los extras del lanzador, igual en la
distribuida y en el monolito (los dos lanzadores leen `Lanzador.MesDesde` y `Lanzador.MesHasta`):

```bash
bash scripts/experimento_analitica.sh --destino distribuida --modo memoria --trabajadores "1 2 4"   --repeticiones 3 --etiqueta ej5b -- --Lanzador.MesDesde=1 --Lanzador.MesHasta=3
```

Los extras quedan en `comando_lanzador` de `parametros.txt` y los meses en las columnas `mesDesde` y
`mesHasta` de `lanzador_analitica.csv`. Para la caché fría no hay nada automático: el gancho
`--antes-de-cada-rep` es el lugar donde se pone, por ejemplo (descarta de la caché de página el CSV
de telemetría sin ser root; **ajustar `<csv>` a cada archivo del dataset** y avisar en la máquina
compartida, porque afecta al rendimiento de otros grupos):

```bash
--antes-de-cada-rep 'dd if=<csv> iflag=nocache count=0 status=none'
```

Para la caché caliente (5b) se hace una corrida de calentamiento descartada antes de la serie.

Los extras tras `--` se pasan al lanzador como argumentos independientes.
Se reservan `Lanzador.Trabajadores`, `Lanzador.Etiqueta`, `Lanzador.EscribirCsv`,
`Ami.ResultadosCarpeta` e `Ice.Config`; se rechazan claves en argumentos.
Las configuraciones proceden de `AMI_CONFIG_DIR` o de `config`; no deben contener
secretos. Preparar allí dataset, índice, método, tolerancia, endpoints y parámetros del servidor;
los extras del cliente no cambian el método de energía del servidor.

Cada repetición inicia un servidor nuevo, ejecuta un único `lanzador-analitica` y
apaga con `detener_*`. No se admiten dos corridas de analítica a la vez.
La serie guarda en `resultados/experimentos/<etiqueta>/analitica-<destino>-t<N>/r<n>/`
`parametros.txt`, configuraciones, logs, `servicios/*.csv` y
`analitica/lanzador_analitica.csv`. Para monolito N es 1.
No sobrescribe repeticiones. Registra Git o exige `VERSION_GIT.txt` si no hay `.git`.
Un fallo o señal crea `FALLIDA.txt`; se intenta cerrar ordenadamente y, si falla,
se fuerza el cierre de los procesos propios. Revisar los logs antes de reutilizar
el entorno. El éxito del proceso no valida por sí solo los balances calculados.
`resumen_experimento.sh` solo resume ingesta; para estas carpetas usar `resumen_analitica.sh`.

### resumen_analitica.sh

`resumen_analitica.sh <etiqueta>` (una repetición `FALLIDA` no se lee: su fila lleva solo el
estado y las demás columnas vacías; un CSV malo en una `ok` sí es error) recorre `resultados/experimentos/<etiqueta>/analitica-*/r*/` y
escribe `resumen_analitica.csv` con una fila por repetición: `serie`, `repeticion`, `estado`
(`FALLIDA` si existe `FALLIDA.txt` o falta el CSV del lanzador; `ok` en otro caso) y las
columnas de `lanzador_analitica.csv`. Imprime, por serie, el promedio de `paredMs` y de
`duracionServicioMs` solo sobre las filas `ok` y cuántas repeticiones entraron.

```bash
bash scripts/resumen_analitica.sh prueba-analitica
```

### comparar_balances.sh

`comparar_balances.sh <a.csv> <b.csv> [tolerancia_kwh]` compara dos CSV exportados por
`conteo_bd.sh --balances` (`*_balance_transformador.csv` o `*_balance_circuito.csv`; cada uno con
una sola corrida). Empareja por transformador o circuito y mes, e ignora `id_corrida`. Informa filas
en cada archivo, filas solo en a, solo en b, filas con clasificación distinta y la diferencia
absoluta máxima de cada columna `*_kwh` (los números se comparan como números, no como texto).
**Solo compara las columnas `*_kwh` y la `clasificacion`**; cualquier otra columna se ignora.
Si alguno de los archivos está vacío o sin filas de datos, o si las columnas `*_kwh` de los dos
archivos no coinciden, no compara y termina con 2. Imprime la lista de columnas comparadas.
Tolerancia por defecto 0.000001 kWh. Termina con 0 si son `IGUALES`, 1 si son `DISTINTOS` y 2 si
los argumentos o los archivos no sirven.

```bash
bash scripts/comparar_balances.sh   resultados/experimentos/ej2/analitica-monolito-t1/r1/balances_bd_balance_transformador.csv   resultados/experimentos/ej2/analitica-distribuida-t4/r1/balances_bd_balance_transformador.csv 0.01
```

### Método de energía y tolerancia

El método por defecto es `ULTIMA_MENOS_ULTIMA_MES_ANTERIOR` (`monolito.cfg`, `monolito-memoria.cfg`
y `analitica-maestro.cfg`). El maestro compara cada balance con la referencia con la tolerancia
`Ami.ToleranciaKwh` (1.0 kWh por defecto, en `analitica-maestro.cfg`): una fila cuadra si la
diferencia absoluta de energía es menor o igual y la clasificación coincide; eso alimenta
`filasSinCuadrar` del lanzador. El monolito y el maestro validan ahora igual contra la referencia
(`ValidadorReferencia.contarSinCuadrar`, `Ami.ToleranciaKwh` en `monolito.cfg`,
`monolito-memoria.cfg` y `analitica-maestro.cfg`; `-1` si no hay archivo de referencia) y ambos
registran `toleranciaKwh` en `parametros`. La validación se hace después de medir `duracionMs`, así
que ninguno la incluye en esa duración. `AnaliticaLocalMain` cuenta igual y admite la tolerancia
como séptimo argumento. Las muestras de `datos-muestra` no versionadas
pueden haberse generado con otro método (`m1` con `ULTIMA_MENOS_PRIMERA`): sobre `m1` con el
método nuevo, `filasSinCuadrar` puede no ser 0; regenerar la muestra con el mismo método para
comparar con la referencia.

Este script administra exclusivamente procesos locales. Para varias máquinas usar
subconjuntos de `iniciar_distribuida.sh` y coordinación manual según el borrador del
protocolo; no combinar ese despliegue con el orquestador local de series.

## Escenario 3: eventos programados y cruce de receptores

Probado el 16 de noviembre en Windows/Git Bash, modo memoria, con la muestra `m1` (humo, no es una medida): con
`--por-zona 4` (2 pasadas) se dispararon las 8 inyecciones y el cruce dio 8 OK. El generador se probó además en 205m05
con mawk 1.3.4 y la topología real: 100 eventos (25 por zona, 4 zonas), 80 medidores distintos, 80 `FRAUD` y 20
`LAST_GASP`; duración mínima 230 s con Factor 30 y 536 s con Factor 1. El cruce no se ha ejecutado aún con mawk.

### generar_eventos_programados.sh

Genera el archivo de `Simulador.EventosProgramados` desde la topología del dataset. Lee solo `circuitos.csv`,
`transformadores.csv` y `medidores.csv` de la carpeta indicada (nunca el CSV grande de telemetría).

```bash
# Escenario 3 completo: 100 eventos, 25 por zona (4 zonas), para una corrida con Simulador.Factor=30
bash scripts/generar_eventos_programados.sh --dataset <carpeta con la topologia real> --por-zona 25 --factor 30
# Humo con la muestra m1 (2 zonas, 2 transformadores por zona)
bash scripts/generar_eventos_programados.sh --dataset datos-muestra/m1 --por-zona 5 --factor 30 --salida resultados/eventos_m1.csv
```

- Opciones: `--salida` (por defecto `config/eventos_programados.csv`), `--factor`, `--ventana-ms` (por defecto el
  `Ami.VentanaNormalizacionMs` de `config/procesador-eventos.cfg`), `--margen-seg` (60), `--paso-seg` (2),
  `--inicio-seg` (30) y `--codigos` (por defecto `FRAUD,LAST_GASP`: el código se elige por pasada sobre los
  transformadores de la zona; la primera vez `FRAUD`, Critico, gravedad 2, y en la reutilización `LAST_GASP`,
  SinServicio, gravedad 3; desde la tercera pasada se repite el último código).
- Reparto: por turnos entre las zonas (orden alfabético) y, dentro de cada zona, entre sus transformadores. Cada
  evento va al primer medidor inteligente (`SM-*`) del transformador o, si no tiene, al primero que no sea
  macromedidor; los macromedidores no reciben inyecciones programadas. El script falla si una zona no tiene
  transformadores, si un transformador solo tiene macromedidores o si el total no es por-zona x zonas.
- Columna `segundo`: segundos de reloj nominal desde el inicio de la corrida. Cada tick dura 30/Factor s de reloj y
  avanza 30 s de dataset (tiempo de dataset = reloj x Factor).
- Regla de normalización: con 20 transformadores por zona y 25 eventos, 5 transformadores por zona se reutilizan.
  Un `VOLTAGE_SAG` real del dataset renueva la ventana (`ReglasEstado`) pero no sube la gravedad; por eso la
  reutilización usa un código más grave, que notifica aunque la ventana se haya renovado. Como seguridad adicional, el
  paso entre eventos se agranda hasta que la reutilización quede separada, en tiempo de dataset, por más que la
  ventana más el margen. **Hay que pasar el mismo `--factor` de la corrida**; con `Simulador.PerfilCarga` el cálculo
  no vale.
- La corrida debe durar al menos `Simulador.DuracionSeg` mínima que imprime el script (también queda como comentario
  `#` en el archivo); la ventana de fechas del simulador debe tener datos para todos los transformadores en ese tiempo
  de dataset.
- Se ejecuta con `--Simulador.EventosProgramados=<archivo> --Simulador.ProbCritico=0.0`. El simulador falla al
  arrancar si algún medidor o código no existe (ya validado).
- Limitación: desde la tercera pasada sobre un mismo transformador (solo pasa si una zona tiene menos de la mitad de
  transformadores que eventos, como en `m1`) se repite `LAST_GASP`, y un `VOLTAGE_SAG` real dentro de la ventana
  impide la notificación. En el humo con `m1` y `--por-zona 5`, 1 de 10 salió `SIN_NOTIFICACION` por eso. Con la
  topología real hay como máximo 2 pasadas. El cruce detecta estos casos.
- Arrancar la sonda antes del simulador y un monolito (o `estado-red` y procesador) recién iniciado, para que no
  haya transformadores ya en `Critico` (ver `config/sonda.cfg`).
- `Sonda.DuracionSeg` (60 por defecto) cuenta desde que la sonda suscribe a todos, y el simulador arranca después. Debe ser
  mayor que el retardo entre arrancar la sonda y el simulador más la `Simulador.DuracionSeg` mínima, con margen (p. ej.
  120). Si no, los últimos eventos se emiten con la sonda ya terminada y el cruce los marca `SIN_NOTIFICACION`
  aunque el sistema sí los notificó (reproducido con `m1`, `--por-zona 4`, sonda de 60 s y simulador lanzado 12 s
  después: fallaron justo los 2 últimos `LAST_GASP`; el contador `cambiosNotificados` del monolito era 19 en ese
  humo y en uno correcto; humo local del 16 de noviembre, archivos no conservados). El cruce imprime un AVISO cuando
  eso ocurre (solo si la sonda recibió algo). El aviso compara relojes del simulador y de la sonda: vale si corren en
  la misma máquina o con relojes sincronizados.

### cruce_receptores.sh

Cruza, por evento, los receptores esperados con los que lo recibieron. Solo lee archivos (compatible con mawk).

```bash
bash scripts/cruce_receptores.sh --dataset <carpeta de topologia> \
  --inyecciones resultados/.../inyecciones_<id>.csv --latencias resultados/.../latencias_<id>.csv \
  --resumen resultados/.../resumen_<id>.txt [--salida cruce.csv] [--umbral-ms 5000]
```

- Esperados de un evento: operadores cuya sesión dijo tener la zona del transformador (líneas `zonas=[...]` de
  `resumen_<id>.txt` de la sonda) y zona del transformador según `circuitos.csv` y `transformadores.csv`. Son fuentes
  distintas de lo recibido, así que el cruce no es circular.
- Recibidos: filas de `latencias_<id>.csv` con el mismo `transformerId` y `tsEmisionOrigen` igual a `ts_emision_ms` de
  `inyecciones_<id>.csv`. Una fila sin evento (cambio a `Normal` al vencer la ventana, o un evento que no cambió el
  estado) se cuenta aparte.
- CSV por evento (por defecto `cruce_<id>.csv` junto a las latencias): `orden,ts_emision_ms,meter_id,transformer_id,zona,codigo,esperados,recibidos,faltantes,inesperados,lat_min_ms,lat_p50_ms,lat_p95_ms,lat_max_ms,estado`.
  `inesperados` = operadores de otra zona que lo recibieron. Las latencias son de los receptores correctos. `estado`:
  `OK`, `SIN_NOTIFICACION` (nadie lo recibió: el estado no cambió), `DIFIERE` (faltan o sobran receptores), `ZONA_SIN_OPERADORES` o `SIN_ZONA` (el transformador no tiene zona
  en la topología). Si dos eventos de un mismo transformador tienen el mismo `ts_emision_ms`, el cruce avisa de la
  colisión.
- El resumen impreso da eventos por estado, receptores esperados/recibidos/faltantes/inesperados, cobertura y p50/p95/p99/max
  de las latencias (percentil por rango superior, igual que la sonda). `--umbral-ms` solo se usa si se indica (no hay valor
  por defecto); el umbral del Escenario 3 es el de la Sección 2 del informe
  (`docs/borradores/Seccion2_Drivers_QAW_Tradeoffs.md`).
- La zona de un operador con varias zonas se separa por `, `; los nombres de zona no pueden contener coma ni punto y coma
  (los de la topología actual no los tienen).
- Un evento `SIN_NOTIFICACION` no es un fallo del sistema por sí solo: el protocolo debe decidir cuántos se aceptan y si se
  repiten; no se fija aquí.

## Escenario 4a: cronometraje del restablecimiento

Dos consultas SELECT; no probadas contra PostgreSQL (solo su validación con `ConsultaSqlMain.validarSoloLectura`, en pruebas).

- `sql/consultas/restablecimiento_4a.sql` (sin parámetros): por corrida, el hueco más largo entre dos lecturas persistidas
  consecutivas (`ts_ultima_antes`, `ts_primera_despues`, `hueco_ms`). Es una cota superior del restablecimiento (incluye el
  intervalo normal entre lecturas). Se ejecuta con
  `./gradlew :comun:consultaSql -Pargs="sql/consultas/restablecimiento_4a.sql salida.csv"`.
- `scripts/cronometraje_4a.sh <id_corrida> <instante_cero_epoch_ms> <salida.csv> <umbral_hueco_ms>`: restablecimiento =
  fin del primer hueco >= umbral (obligatorio, sin valor por defecto) entre filas consecutivas persistidas después del
  instante cero (`ts_persistido`, `lag`) menos ese instante; si no hay hueco, la primera fila. El CSV trae además el hueco
  más largo (`hueco_max_ms`, `ts_fin_hueco_max`) y la primera fila (`primera_fila_ms`); el script imprime siempre
  `primera_fila_ms` y `restablecimiento_ms` juntos. Limitación: `telemetria.lectura` no tiene columna de instancia, así que
  no se distingue la instancia vieja de la nueva; si la vieja persiste un lote tras `salir`, la primera fila subestima y por
  eso se usa el hueco.
  - Cómo elegir el umbral: mayor que el intervalo normal entre lotes persistidos (30000 ms / Factor, más margen) y menor que
    el restablecimiento esperado. Con Factor bajo las lecturas llegan cada 30000 ms y un umbral de 1000 ms tomaría ese
    intervalo como hueco y desplazaría el resultado. Sin el cuarto argumento el script falla explicando esto.
  - Qué columna usar: `restablecimiento_ms` solo si hubo un hueco >= umbral tras el cero (`ts_fin_primer_hueco` no vacío: la
    instancia vieja persistió algo después de `salir`); si no hubo hueco, `primera_fila_ms`.
  - Un `<salida.csv>` relativo se interpreta desde `proyecto/src` (el script hace `cd` a esa carpeta).
  - Ejemplo: `bash scripts/cronometraje_4a.sh corrida1 1763300000000 resultados/4a.csv 40000`
  - Usa la plantilla `sql/consultas/restablecimiento_4a_desde_cero.sql.plantilla`, que el script completa con valores
    validados (id de corrida, 13 cifras y umbral). El instante cero se anota al ejecutar `salir` en la máquina de origen:
    `date +%s%3N` (GNU date). Necesita `installDist` del repositorio y `AMI_BD_URL`, `AMI_BD_USUARIO`, `AMI_BD_CLAVE`.
- Los relojes de la máquina de origen y de la base deben coincidir; si no, se declara el desfase (nota de `03_vistas_metricas.sql`).
- El umbral (≤ 30 s) lo compara quien redacta el protocolo; la consulta no lo aplica.

## Escenarios de caída: A1f (ingesta) y A2d (analítica)

Estos escenarios matan un servicio con `kill -9` durante una corrida. Se apoyan en tres piezas: dos opciones
nuevas de los orquestadores, el inyector `inyectar_caida.sh` y dos series para 205m05. Las series completas
(JDBC, 205m05) **no se han probado aquí**; solo se probaron en Windows con el modo memoria (ver al final).

### Opciones nuevas

- `experimento_ingesta.sh --sonda-vigilancia SEG` (0 por defecto): añade `--Cliente.VigilanciaSeg=SEG` a la sonda
  (cada operador revisa su suscripción cada SEG segundos y se re-suscribe si el servicio volvió). Se registra en
  `parametros.txt` (`sonda_vigilancia_seg`) y el resumen de la sonda trae `PERDIDA:`/`RECONEXION:` y `resuscripciones=N`.
- `experimento_analitica.sh --caida-esperada NOMBRE`: el servicio debe ser uno de los previstos (p. ej.
  `analitica-trabajador-2` con 4 trabajadores; si no, el script se rechaza). En el chequeo final de la repetición ese servicio
  **debe estar muerto** (si sigue vivo: `FALLIDA.txt` con "La caida prevista no ocurrio") y se excluye del chequeo "todos
  vivos". Se registra en `parametros.txt` (`caida_esperada`). Como la repetición no queda `FALLIDA`, el
  `--despues-de-cada-rep` (p. ej. exportar balances) sí se ejecuta.
- `conteo_bd.sh` (sin `--balances`) escribe además `<salida>_criticas.csv` (`sql/consultas/criticas_corrida.sql`): por
  `id_corrida` y `codigo` (columna `codigo_evento` de `telemetria.evento`): `filas`, `id_mensaje_distintos` y
  `filas_sin_id_mensaje`.

### inyectar_caida.sh

```bash
bash scripts/inyectar_caida.sh --carpeta <rN> --servicio <nombre> --sincronizar simulador|lanzador|arranque \
  --matar-en SEG [--relanzar-tras SEG] [--reintento-relanzar SEG] [--plazo-relanzar SEG] --modo jdbc|memoria [--plazo SEG]
```

Se lanza **en segundo plano y antes (o a la vez) que el orquestador**: espera (sondeo de 0,2 s, hasta `--plazo`, 600 s por
defecto) a que aparezca la evidencia de `<rN>` y no crea nada en esa carpeta antes (los orquestadores rechazan carpetas
existentes). `<rN>` es la carpeta de la repetición: `resultados/experimentos/<etiqueta>/<destino>/r1` (ingesta) o
`resultados/experimentos/<etiqueta>/analitica-distribuida-t<N>/r1` (analítica).

- Instante cero (`--sincronizar`): `simulador` = primera línea de `<rN>/simulador.log`; `lanzador` = aparece
  `<rN>/lanzador.log`; `arranque` = línea `Arranque completado` en `<rN>/orquestacion.log` (monolito: `monolito vivo`).
- Tras `--matar-en` segundos: comprueba que el simulador/lanzador no terminó (si terminó: `CAIDA_TARDIA`), que el experimento
  sigue activo, que el PID de `resultados/pids/<nombre>.pid` vive y es `java`; anota `t_kill_ms` y `uptime_s`; `kill -9`
  (en Git Bash, si no basta, `taskkill` con el PID de Windows); espera hasta 10 s a que muera y se libere el puerto, y copia
  `resultados/logs/<nombre>.log` a `<rN>/logs/<nombre>.antes-caida.log` (el relanzamiento vacía el log).
- Con `--relanzar-tras SEG`: espera, comprueba otra vez que la corrida sigue y relanza con la misma configuración y puerto:
  `AMI_CONFIG_DIR=<rN>/config bash scripts/iniciar_distribuida.sh --<modo> <servicio>` (monolito:
  `iniciar_monolito.sh --fondo <rN>/config/monolito[-memoria].cfg`). No se admite relanzar `analitica-trabajador-N`.
  **Reintentos:** si el arranque falla (el script de inicio sale con error o el proceso muere al arrancar, p. ej. `BindException:
  Address already in use` porque el puerto aún no se puede reutilizar), el inyector reintenta cada `--reintento-relanzar SEG`
  (2 por defecto) hasta `--plazo-relanzar SEG` (120 por defecto) desde el primer intento, comprobando en cada uno que la corrida
  sigue. Antes de reintentar mata un proceso a medias del intento anterior y limpia el `.pid` (con `limpiar_pid`). Guarda el log
  de cada intento fallido en `<rN>/logs/<servicio>.relanzamiento-<n>.log` y lo anota en `caida.txt`
  (`intento_relanzar_<n>_ms=... motivo=...`) junto con `ocupante_intento_<n>=<estado local remoto>` (primer socket de `ss -tan` con ese
  puerto; `ss` solo lo muestra si el puerto ocupado es el local del socket; la salida completa de `ss -tanp` queda en `caida_relanzamiento.log`; sin `ss` no falla). Agotado el plazo: `CAIDA_FALLIDA: no arranco el relanzamiento tras N intentos`.
  Anota `intentos_relanzar`, `t_primer_intento_ms`, `motivo_fallos`, `t_relanzar_ms` (inicio del intento que funcionó),
  `t_escuchando_ms` (resolución 0,2 s), `pid_nuevo`, `escuchando_menos_kill_ms` (incluye los intentos fallidos) y, para `estado-red` y
  monolito, la línea `estado recuperado` del log nuevo (el monolito en memoria no la imprime: no hay nada que recuperar).
- Salida: `<rN>/caida.txt` (clave=valor: `t_sync_ms`, `pid_antes`, `puerto`, `t_kill_ms`, `t_muerto_ms`, ...) cuya
  última línea es `CAIDA_OK` o `CAIDA_FALLIDA: motivo`; el relanzamiento deja `caida_relanzamiento.log`. Código de salida 0/1.

### serie_a2d.sh (A2d: analítica con caída de un trabajador)

```bash
nohup bash scripts/serie_a2d.sh > resultados/experimentos/serie_a2d_$(date +%Y%m%d).log 2>&1 &
```

Variables al inicio (sobrescribibles por entorno): `CONFIG_DIR` (`~/ami/config-a1-10150`, con el acceso en 10150),
`DATASET`, `CSV_TELEMETRIA` (el CSV que se saca de la caché), `REFERENCIA` (balances de `s15-5a`, 4 trabajadores), `SERIE`
(`a2d-<fecha>`), `AMI_BD_*` (la clave se lee de `~/pg_ami/credencial.txt` si no está exportada) y `AMI_CLAVE`
(`analista01` por defecto). Exige que no haya otro experimento ni procesos propios vivos.

Todas las corridas: `experimento_analitica.sh --destino distribuida --modo jdbc --trabajadores 4 --repeticiones 1
--limite 3600`, con los ganchos de la serie 5a (`limpiar_bd.sh` + `dd iflag=nocache count=0` sobre el CSV, y
`conteo_bd.sh --balances`). Orden: `control-p1`, luego tres pares alternando `inicio`/`mitad` (p1: inicio, mitad; p2: mitad,
inicio; p3: inicio, mitad). Etiquetas: `<SERIE>-<caso>-p<n>`.

- `control`: sin fallo.
- `mitad`: mata `analitica-trabajador-2` a 210 s del arranque del lanzador, sin relanzar (`--caida-esperada`).
- `inicio`: mata `analitica-trabajador-2` a 12 s de `Arranque completado`, con `--espera-trabajadores 20` (el lanzador arranca a
  los 20 s y ya no encuentra ese trabajador), sin relanzar.

Tras cada corrida: `comparacion_referencia_{transformador,circuito}.txt` (`comparar_balances.sh` contra `REFERENCIA`),
`comparacion_control_*.txt` (contra el control, salvo en el propio control) y `validez.txt` (línea final `VALIDA` o
`INVALIDA: motivos`). Criterios: `control`: `trabajadores=4`, `tareasReasignadas=0`, `trabajadoresOmitidos=0`;
`mitad`: `caida.txt` con `CAIDA_OK` y sin `CAIDA_TARDIA`, `tareasReasignadas>=1`, `trabajadores=4`, `filasTransformador=960`,
`filasCircuito=48`, `filasSinCuadrar=0`; `inicio`: `trabajadoresOmitidos=1` (última fila del CSV del maestro en
`servicios/`), `trabajadores=3`, `tareasReasignadas=0`. La igualdad de balances se anota pero no decide la validez (una
diferencia es un hallazgo). La serie se detiene ante una corrida fallida o inválida (`SERIE_CONTINUAR_SI_INVALIDA=1` salta
solo las inválidas); repetirla con la misma `SERIE` omite los casos ya `VALIDA`. Termina con `SERIE_FINALIZADA`.

### serie_a1f.sh (A1f: caída de un servicio durante la ingesta, con relanzamiento)

```bash
nohup bash scripts/serie_a1f.sh > resultados/experimentos/serie_a1f_$(date +%Y%m%d).log 2>&1 &
```

Variables: `CONFIG_DIR`, `DATASET`, `INDICE`, `EVENTOS_F30` (eventos programados de factor 30; se reutiliza si existe y, si no, se
genera con `generar_eventos_programados.sh`), `SERIE` (`a1f-<fecha>`), `AMI_BD_*`.

3 pares; en cada par se cae una vez cada caso `procesador-eventos`, `cola`, `ingesta`, `estado-red` (distribuida) y `monolito`
(p1 y p3 en ese orden; p2 al revés). Cada corrida usa el mismo comando que el factor 30 de `serie_a1_media_rafaga.sh` (600 s,
semilla 42, 30 operadores, sonda de 780 s, drenaje 120 s, ventana 2025-01-31 a 2025-02-02) con `--sonda-vigilancia 2` en
`estado-red` y `monolito`, e `inyectar_caida.sh --sincronizar simulador --matar-en 120 --relanzar-tras 30`. Etiquetas:
`<SERIE>-p<n>-<servicio>`. `resumen_a1f.csv` termina con la columna `intentos_relanzar` (intentos de arranque del servicio relanzado). Si hubo más de un intento, `validez` dice
`OK_con_<N>_intentos_relanzar` (la caída duró más de 30 s) en lugar de `OK`.

**Puertos bajos (causa del `BindException` de la primera serie).** En 205m05 `/proc/sys/net/ipv4/ip_local_port_range` es `9000 65000`:
los puertos 10000-10150 y 11000 están dentro del rango efímero, así que mientras un servicio está caído cualquier conexión saliente
de la máquina (reintentos del procesador, JDBC a PostgreSQL 5544, otros equipos) puede recibir ese puerto como puerto local y quedar
ESTABLISHED, y el `bind` del relanzamiento falla con `Address already in use`. Prueba controlada del 2026-11-21 en reposo (respaldo en `resultados/experimentos/a1f-diagnostico-puerto-20261121/`:
`prueba_bind_20261121.txt`, `rango_efimero_20261121.txt`): tras
`kill -9` solo queda TIME-WAIT y la cola se relanzó al primer intento (ICE usa SO_REUSEADDR). Solución: puertos < 9000.
- `bash scripts/config_puertos_bajos.sh ORIGEN DESTINO` copia una config (falla si DESTINO existe) y reescribe todo `-p N`:
  10000-10999 -> N-2000 (10000->8000, 10020->8020, 10080->8080, 10150->8150) y 11000 -> 8900; nada más (5544 no se toca). Imprime
  los puertos por archivo y falla si alguno reescrito queda >= 9000. Ejemplo:
  `bash scripts/config_puertos_bajos.sh ~/ami/config-a1-10150 ~/ami/config-a1f-8000`.
- `serie_a1f.sh` usa por defecto `CONFIG_DIR=$HOME/ami/config-a1f-8000` y, antes de lanzar nada: (1) aborta si algún `-p N`
  de esa config cae en el rango efímero leído de `/proc` (si no existe, p. ej. Git Bash, avisa y sigue; `RANGO_EFIMERO="min max"` lo
  simula para pruebas); (2) aborta si algún puerto de escucha (`*.Endpoints`) ya está ocupado según `ss -ltn` (sin `ss`, avisa y
  sigue); (3) aborta si `<SERIE>_resumen_a1f.csv` existe con otro encabezado (use otra `SERIE`).
- Ahora leen de `${AMI_CONFIG_DIR:-config}` (antes fijo en `config/`): `iniciar_simulador.sh`, `iniciar_sonda.sh`, `iniciar_cliente.sh`,
  `iniciar_consumidor_externo.sh`, `iniciar_monolito.sh` (cfg por defecto) y las comprobaciones y copias de `experimento_ingesta.sh`. El
  puerto del registro de la sonda y el salto del repositorio en `iniciar_distribuida.sh` salen de `registro.cfg` y de
  `repositorio.cfg` (`repositorio-memoria.cfg` en `--memoria`) de esa config.

Tras cada corrida, antes de la limpieza siguiente: `restablecimiento.csv` (`cronometraje_4a.sh <id> <t_kill_ms> ... 5000`; 5000 ms
= decisión 13 del protocolo: mayor que 1000 ms, el intervalo normal entre lotes a factor 30 (30000/30), y menor que los
30 s de caída), `cruce_receptores.csv` y una fila en `<etiqueta>/resumen_a1f.csv` (y en
`resultados/experimentos/<SERIE>_resumen_a1f.csv`) con: servicio, `t_kill_ms`, críticas emitidas / confirmadas / reintentos
(`simulador/criticas_*.csv` y `resumen_*.csv`; confirmadas = `CONFIRMADO` en distribuida y `ACEPTADO` en monolito), críticas registradas (`conteo_bd_criticas.csv`: `id_mensaje` distintos en distribuida, filas en monolito), duplicados (filas de
`conteo_bd_duplicados.csv`), aceptados del simulador frente a lecturas en la base, `restablecimiento_ms`, `primera_fila_ms`,
`ts_fin_primer_hueco`, `escuchando_menos_kill_ms`, re-suscripciones y pérdidas de la sonda, primer `RECONEXION`
(epoch ms y menos `t_kill_ms`), `estado_recuperado` y `validez`. Usar `restablecimiento_ms` solo si `ts_fin_primer_hueco` no
está vacío; si no, `primera_fila_ms` (ver el escenario 4a). Se detiene ante la primera corrida fallida.

Columnas añadidas al final (`criticas_sin_confirmar`, `criticas_perdidas`) y significado por destino:

| Columna | Distribuida | Monolito |
|---|---|---|
| `criticas_confirmadas` | filas con `resultado=CONFIRMADO` (outbox con Reliable Messaging) | filas con `resultado=ACEPTADO` (confirmadas por el receptor; no hay Reliable Messaging) |
| `criticas_sin_confirmar` | filas con otro resultado (p. ej. `SIN_CONFIRMAR`) | ídem |
| `criticas_registradas_distintas` | suma de `id_mensaje_distintos` de los códigos inyectados en `conteo_bd_criticas.csv` | suma de `filas` de los códigos inyectados (en monolito no existe `id_mensaje`: no se distinguen duplicados por id; los duplicados por clave los da `conteo_bd_duplicados.csv`) |
| `criticas_perdidas` | emitidas válidas menos registradas (vacío si falta alguno) | ídem, pero es cota inferior de la pérdida: registradas incluye duplicados, y un duplicado podría compensar una pérdida; se lee junto a `duplicados` |
| `criticas_invalidas` | filas con `resultado=INVALIDA` (nunca enviadas); se excluyen de emitidas y de sin confirmar | ídem |

Solo cuentan los códigos que el simulador inyectó (p. ej. `VOLTAGE_SAG` lo deriva el procesador y se excluye) y solo las filas de `conteo_bd_criticas.csv` cuyo `id_corrida` es el de la corrida. La amenaza de códigos naturales del dataset queda descartada en la ventana 2025-01-31 a 2025-02-02: en la corrida distribuida `a1f-20261121b-p1-cola` la base tiene exactamente 80 FRAUD y 20 LAST_GASP, igual a lo inyectado.

`SERIE=<serie> bash scripts/serie_a1f.sh --solo-resumir` recalcula los resúmenes de las carpetas
`resultados/experimentos/<SERIE>-p*-*/` ya existentes sin lanzar nada (sin comprobar puertos, PIDs ni credenciales). Escribe
`<etiqueta>/resumen_a1f_v2.csv` y `resultados/experimentos/<SERIE>_resumen_a1f_v2.csv` (se sobrescribe); los originales no se tocan. La variable opcional `BASE_EXP` (por defecto `resultados/experimentos`) permite resumir carpetas en otra ruta, p. ej. `BASE_EXP=resultados/experimentos/descartadas`.

La `CABECERA` ahora tiene más columnas: una serie empezada con la versión anterior no se reanuda (la comprobación del CSV global la rechaza); se resume con `--solo-resumir` (v2).

### Escenario A2c: analítica anual con ingesta activa

Mide qué le pasa a la latencia de notificación (sonda) y a la persistencia cuando una analítica anual se ejecuta **mientras** la
ingesta sigue en marcha, y cuánto tarda la analítica así (frente a A2d control y a 5a). Dos scripts nuevos y una consulta:
`lanzar_analitica_en.sh`, `serie_a2c.sh` y `sql/consultas/lecturas_ventana.sql.plantilla`. `experimento_ingesta.sh` no se modificó.

```bash
nohup bash scripts/serie_a2c.sh > resultados/experimentos/serie_a2c_$(date +%Y%m%d).log 2>&1 &
# opcional: esperar a que termine otra serie (su log contiene SERIE_FINALIZADA, SERIE_TERMINADA o SERIE_DETENIDA y no quedan sus procesos)
ESPERAR_LOG=resultados/experimentos/serie_a1f_20261121.log nohup bash scripts/serie_a2c.sh > resultados/experimentos/serie_a2c_$(date +%Y%m%d).log 2>&1 &
SERIE=a2c-20261122 bash scripts/serie_a2c.sh --solo-resumir     # recalcula resúmenes y agregado (escribe *_v2)
```

#### lanzar_analitica_en.sh

```bash
bash scripts/lanzar_analitica_en.sh --carpeta <rN> --lanzar-en SEG --trabajadores N [--solo-marcar] [--plazo SEG=1800] [--limite SEG=1500] [-- --Lanzador.X=v ...]
```

Se lanza en segundo plano junto a `experimento_ingesta.sh` (igual que `inyectar_caida.sh`). No crea nada en `<rN>` hasta que aparece
la primera línea de `<rN>/simulador.log` (espera hasta `--plazo`); entonces anota `t_sync_ms`, espera `--lanzar-en` segundos y
comprueba que el simulador no haya terminado (`simulador/resumen_*.csv`) y que el experimento siga activo (bloqueo
`resultados/pids/.experimento` y sin `FALLIDA.txt`). Con `--solo-marcar` (caso control) anota `t_lanzar_ms` y `MARCA_OK`. Si no,
crea `<rN>/analitica/`, lanza en segundo plano `lanzador-analitica` con `<rN>/config/lanzador-analitica.cfg`,
`--Lanzador.MesDesde=1 --Lanzador.MesHasta=12 --Lanzador.Transformadores= --Lanzador.Trabajadores=N --Lanzador.Etiqueta=<id_corrida>
--Lanzador.EscribirCsv=1 --Ami.ResultadosCarpeta=<rN>/analitica` (salida en `<rN>/lanzador.log`) y vigila cada 0,2 s: fin del
lanzador (`t_fin_ms`, `codigo_lanzador`), aparición del resumen del simulador (`t_sim_fin_ms`), experimento inactivo o `--limite`
superado (TERM y, a los 10 s, KILL). El id de corrida se deduce de la ruta `<etiqueta>/<destino>/rN` (`<etiqueta>-<destino>-rN`,
el mismo que usa `experimento_ingesta.sh`). Exige `AMI_CLAVE` (salvo `--solo-marcar`). Rechaza como extras
`--Lanzador.Trabajadores/Etiqueta/EscribirCsv`, `--Ami.ResultadosCarpeta`, `--Ice.Config` y cualquier `*Clave/*Password`.

Salida `<rN>/analitica.txt` (clave=valor: `carpeta`, `trabajadores`, `lanzar_en_s`, `t_sync_ms`, `t_lanzar_ms`, `comando_lanzador`,
`t_fin_ms`, `t_sim_fin_ms`, `codigo_lanzador`); la última línea es `ANALITICA_OK`, `MARCA_OK` o `ANALITICA_FALLIDA: motivo`
(simulador ya terminado, experimento inactivo, límite, código distinto de 0 o `tardia`: `t_fin_ms > t_sim_fin_ms`). Código de
salida 0/1. Instantes en epoch ms con resolución de 0,2 s.

#### serie_a2c.sh

Cada corrida es una ingesta de factor 30 (misma orden que `serie_a1f.sh`: semilla 42, 80 transformadores, 30 operadores,
2025-01-31 a 2025-02-02, `Simulador.DuracionSeg=900`) con 100 eventos críticos programados (`EVENTOS_A2C`, 25 por zona desde el
segundo `EVENTOS_INICIO`=70, cada `EVENTOS_PASO`=3 s: caen en 70..367 s, dentro de la ventana de la analítica, que va de ~60 s a ~485 s, con más de 100 s de margen; el archivo por defecto se llama `eventos_a2c_f30_i<INICIO>_p<PASO>.csv` para no reutilizar uno generado con otros parámetros), `experimento_ingesta.sh --destino distribuida --modo jdbc --trabajadores 4
--sonda 1080 --drenar 120`, y:

- `a2c`: a los 60 s del simulador se lanza la analítica anual (4 trabajadores). Ventana = `[t_lanzar_ms, t_fin_ms]`.
- `control`: la misma ingesta sin analítica (`--solo-marcar`). Ventana = `[t_lanzar_ms, t_lanzar_ms + D]`, con `D` = media de `paredMs` de
  las corridas `a2c` válidas (se fija en la agregación). Las columnas por corrida del control usan un `D_PROV_MS` provisional
  (por defecto 422902, la media de 5a); la agregación recalcula la sonda con el `D` real. `persist_*`, `lecturas_ventana` y la tasa `lecturas_ventana_por_s` del
  control quedan con `D_PROV_MS` (la base se limpia en la corrida siguiente y no se puede recalcular).

Orden por defecto `CASOS="control-1 a2c-1 a2c-2 control-2 control-3 a2c-3"` (`<caso>-<par>`; alterna: p1 control,a2c; p2 a2c,control;
p3 control,a2c). Etiquetas `<SERIE>-<caso>-p<par>`; carpeta `resultados/experimentos/<etiqueta>/distribuida/r1/`. Ganchos: limpieza de la
BD + `dd iflag=nocache` antes; `conteo_bd.sh` y `conteo_bd.sh --balances` después. Con la base intacta se ejecutan la consulta
`lecturas_ventana.sql.plantilla` (`lecturas_ventana.csv`: lecturas persistidas en la ventana, por segundo y p95/p99 de
`ts_persistido - ts_emision` con `ts_emision > 0`), `cruce_receptores.sh` y, en `a2c`, `comparar_balances.sh` contra `REFERENCIA`.

Variables (sobrescribibles por entorno): `CONFIG_DIR` (`~/ami/config-a1f-8000`), `DATASET`, `INDICE`, `CSV_TELEMETRIA`,
`REFERENCIA` (balances de `s15-5a/analitica-distribuida-t4/r1`), `EVENTOS_A2C`, `EVENTOS_INICIO`, `EVENTOS_PASO`, `SERIE`
(`a2c-<fecha>`), `DURACION` (900), `DRENAR` (120), `MARGEN` (60), `SONDA` (= `DURACION + DRENAR + MARGEN` = 1080), `LANZAR_EN` (60),
`LIMITE_ANALITICA` (1500), `FILAS_T` (960), `FILAS_C` (48), `EVENTOS_ESPERADOS` (100), `CASOS`, `ESPERAR_LOG`, `REF_A2D_MS` (426002),
`REF_5A_MS` (422902), `D_PROV_MS`, `SERIE_CONTINUAR_SI_INVALIDA`, `AMI_BD_*` (la clave se lee de `~/pg_ami/credencial.txt`) y
`AMI_CLAVE` (`analista01`, la credencial de la semilla de demostración), `ESPERAR_MAX_SEG` (7200; tope de la espera de `ESPERAR_LOG`, pasado el cual la serie aborta; `pgrep` se limita al usuario actual). Las comprobaciones previas son las de `serie_a1f.sh` (rango efímero, puertos libres incluidos los 4 de trabajadores saltando el del repositorio, sin bloqueo ni PIDs
vivos, CSV global con otra cabecera) (los puertos libres incluyen los de los 4 trabajadores, saltando el del repositorio) más el binario del lanzador, los balances de referencia y el CSV de telemetría. Genera
`EVENTOS_A2C` con `generar_eventos_programados.sh --por-zona 25 --factor 30` si no existe (usa `Ami.VentanaNormalizacionMs` de
`$CONFIG_DIR/procesador-eventos.cfg`). `vmstat -t 5` de toda la serie va a `resultados/experimentos/<SERIE>_vmstat.log`.

Salidas: `<etiqueta>/resumen_a2c.csv` (una fila), `resultados/experimentos/<SERIE>_resumen_a2c.csv` (todas) y, al final,
`<SERIE>_agregado_a2c.csv` con `caso,n_corridas,D_ms,n_filas,p50,p95,p99,max,cumple_p95_5000,paredMs_media,paredMs_desv,dif_vs_a2d_ms,dif_vs_5a_ms,receptores_esperados,receptores_recibidos,cumple_e3`:
une las **filas** de la sonda (con `tsEmisionOrigen` en la ventana) de las corridas válidas de cada caso y calcula percentiles por
rango más cercano (`sort -n`, `k = int((p*n+99)/100)`, como `RegistroLatencias.percentil`); no promedia percentiles.
`cumple_p95_5000` es `SI` si p95 ≤ 5000 ms. `paredMs_desv` es la desviación muestral (n-1); `dif_vs_*` = `paredMs_media` menos
426002 (A2d control) y 422902 (5a t4); solo en la fila `a2c`.

**Validez frente a `cumple_e3`.** `validez.txt` (última línea `VALIDA` o `INVALIDA: motivos`) dice solo que el experimento **se
ejecutó correctamente**; no juzga si el sistema cumple el Escenario 3, porque eso es justo lo que A2c mide (exigirlo sesgaría la
muestra a las corridas donde la analítica no molesta). Comunes: sin `FALLIDA.txt`, existe `conteo_bd.csv`, críticas emitidas (sin
`INVALIDA`) = críticas registradas distintas (`id_mensaje_distintos` de `conteo_bd_criticas.csv` para los códigos inyectados,
filtrado por `id_corrida`) = `EVENTOS_ESPERADOS`, 0 duplicados, `eventos_en_ventana=EVENTOS_ESPERADOS` solo en `a2c` (inyecciones con
`ts_emision_ms` en la ventana; en el control la ventana es provisional) y `cruce_receptores.csv` con una fila por evento (el cruce se hizo). `a2c`: además `ANALITICA_OK`,
`trabajadores=4`, `filasTransformador=960`, `filasCircuito=48`, `filasSinCuadrar=0`, `tareasReasignadas=0` y
`trabajadoresOmitidos=0` (CSV del maestro). `control`: además `MARCA_OK`. El resultado del cruce (`cruce_ok`, receptores recibidos
frente a esperados) y la sonda se registran como datos y **no** deciden la validez; tampoco la igualdad de balances
(`balances_ref_*`). La última columna `cumple_e3` es `SI` si `cruce_ok=SI` y `sonda_p95_ventana` ≤ 5000 ms (vacía si faltan datos).
En el agregado, `receptores_esperados` y `receptores_recibidos` suman las corridas válidas del caso y `cumple_e3` es `SI` si todas
tuvieron todos los eventos del cruce en `OK` y `cumple_p95_5000=SI`.
`cumple_e3` combina el cruce de toda la corrida con el p95 de la ventana; en el control la ventana usa `D_PROV_MS`.

**Reanudar.** La serie se detiene ante la primera corrida fallida o no `VALIDA` (`SERIE_CONTINUAR_SI_INVALIDA=1` salta solo las
inválidas). Con la misma `SERIE`, una corrida cuya carpeta ya existe **no se vuelve a ejecutar**: si tiene `validez.txt` (de cualquier
valor) se re-resume desde su evidencia con los criterios actuales (reescribe `validez.txt` y guarda el anterior como
`validez_v1.txt`; la fila de `<SERIE>_resumen_a2c.csv` se reemplaza); solo se ejecutan las que no tienen carpeta; si la carpeta existe
sin `validez.txt` aborta (revisión manual). Un `<SERIE>_resumen_a2c.csv` con la cabecera antigua (42 columnas, sin `cumple_e3`) se
renombra a `.v1` y se empieza uno nuevo. Termina con `SERIE_FINALIZADA` (o `SERIE_DETENIDA`).

`--solo-resumir` (con `SERIE`, `CASOS` y opcional `BASE_EXP`) recalcula cada resumen y `validez_v2.txt` desde los archivos de la
corrida y escribe `<etiqueta>/resumen_a2c_v2.csv`, `<SERIE>_resumen_a2c_v2.csv` y `<SERIE>_agregado_a2c_v2.csv`.

Probado en Windows/Git Bash: `bash -n`; `lanzar_analitica_en.sh` con carpetas sintéticas y un lanzador falso (`ANALITICA_OK`,
`MARCA_OK`, simulador ya terminado, experimento inactivo, código ≠ 0, `--limite`, `tardia`, TERM, rechazo de extras reservados y de
`AMI_CLAVE` ausente) y `--solo-resumir` con CSV sintéticos de n conocido (percentiles, ventana, `D`, desviación, exclusión de
corridas inválidas). **No probado:** la serie completa, la consulta `lecturas_ventana.sql.plantilla` contra PostgreSQL, el
lanzador real, `ESPERAR_LOG`, `vmstat` y mawk (los `awk` usan solo funciones POSIX).

### Seguridad, interrupción y lectura de los resúmenes

- **Solo procesos propios (máquina compartida).** Antes de `kill -9`, `inyectar_caida.sh` exige que el PID sea `java`, que su
  línea de comandos (`/proc/<pid>/cmdline`; si no existe, se omite solo esta comprobación) nombre el repo (`$SRC`, también en
  forma `C:/...` de Git Bash) o `<rN>/config`, y que `resultados/pids/<servicio>.pid` sea más nuevo que
  `resultados/pids/.experimento`. Si no, escribe `CAIDA_FALLIDA` y no mata nada.
- **Carpeta existente = otra SERIE.** Las dos series abortan con "carpeta existe: use otra SERIE" si la carpeta de la corrida ya
  existe (así el inyector no trunca el `caida.txt` de una evidencia previa). Tras una corrida FALLIDA o INVALIDA hay que usar
  otra `SERIE` (`SERIE=... bash scripts/serie_a2d.sh`); repetir la misma solo omite los casos ya terminados.
- **Detener una serie.** `kill <PID de la serie>` (el PID se imprime en la primera línea del log; SIGINT/SIGTERM): la serie detiene
  al orquestador y al inyector hijos y el orquestador apaga sus servicios. Si quedaran servicios vivos:
  `bash scripts/detener_distribuida.sh` y `bash scripts/detener_monolito.sh`.
- **A1f, críticas.** `criticas_emitidas` y `criticas_confirmadas` salen de `simulador/criticas_*.csv` (una fila por crítica enviada
  por la ruta confiable; `resultado=CONFIRMADO`). `criticas_registradas_distintas` suma `id_mensaje_distintos` de
  `conteo_bd_criticas.csv` **solo para los códigos que aparecen en `criticas_*.csv`** (con los eventos programados de factor 30:
  `FRAUD` y `LAST_GASP`), no para los demás eventos de `telemetria.evento`. Comparación: `criticas_confirmadas` (el simulador
  recibió el acuse) frente a `criticas_registradas_distintas` (la base las guardó); sin pérdida ni duplicados son iguales y
  `duplicados` es 0. Una confirmada no registrada sería pérdida; `duplicados` > 0 indica reentrega no deduplicada.
- **A1f, recuperación según el servicio.** En `procesador-eventos` y `estado-red` la persistencia de lecturas no se interrumpe,
  así que `restablecimiento_ms`, `primera_fila_ms` y `ts_fin_primer_hueco` del resumen valen `no_aplica` (`restablecimiento.csv`
  sí se genera, pero no se interpreta). Para `estado-red` la recuperación es `primera_reconexion_menos_kill_ms` (sonda, con
  vigilancia 2 s) y `estado_recuperado`. Para `procesador-eventos` **queda declarado como no medido** por estos scripts: no hay
  una consulta simple sobre `telemetria.evento` para esto y el CSV de métricas del procesador relanzado no se procesa aquí; las
  señales disponibles son `escuchando_menos_kill_ms` (tiempo hasta que el procesador vuelve a escuchar), `criticas_*` y
  `duplicados`. Para `cola`, `ingesta` y `monolito` sí aplica `restablecimiento_ms` / `primera_fila_ms` (4a).

### Qué se probó (Windows, Git Bash, memoria, muestra `m1`) y qué no

Probado: `bash -n` de todos los scripts; inyector con `procesador-eventos`, `estado-red` (la sonda registró `PERDIDA` y luego
`RECONEXION`, 30 re-suscripciones, `estado recuperado`) y `monolito`, con `--sincronizar simulador --matar-en 20
--relanzar-tras 10` (`CAIDA_OK`, PID nuevo, mismo puerto, `.antes-caida.log`); A2d `inicio` con 4 trabajadores
(`trabajadoresOmitidos=1`, `trabajadores: 3`); `CAIDA_TARDIA` con la sincronización `lanzador`; `--caida-esperada` con el
trabajador vivo (`FALLIDA`) y con un servicio no previsto (rechazo). **No probado:** las dos series completas, `cronometraje_4a.sh`
y `conteo_bd.sh` contra PostgreSQL, `comparar_balances.sh` sobre corridas con caída, el caso `mitad` con el lanzador vivo
(el lanzador sobre `m1` dura menos de 2 s), `dd iflag=nocache` y mawk (los `awk` de las series usan solo funciones POSIX, pero
se probaron con el `awk` de Git Bash).

## Experimento B: reubicar la ingesta entre máquinas (escenario 4a)

Tres piezas: `config_por_host.sh`, `serie_b.sh` y `cronometraje_4a_emision.sh`. El Experimento B corre desde 205m05
(repositorio, PostgreSQL, simulador y sonda); el registro y el resto del núcleo van en 205m04, y la ingesta se mueve entre
205m06 (A) y 205m08 (B). Las repeticiones alternan el sentido: r1 A→B, r2 B→A, r3 A→B.

### config_por_host.sh

```bash
bash scripts/config_por_host.sh ORIGEN DESTINO IP_PROPIA IP_REGISTRO
```

Copia una carpeta de configuración (p. ej. `~/ami/config-a1f-8000`) y cambia solo el host: en las líneas
`*.Endpoints=` pone `-h IP_PROPIA`, en `Registro.Proxy=` pone `-h IP_REGISTRO`, y en `sonda.cfg` deja
`Callback.Endpoints=tcp -h IP_PROPIA` (lo crea si falta). Los servicios se anuncian en el registro con el host de su
endpoint; con `127.0.0.1` otra máquina no los alcanzaría (no se usa `0.0.0.0`). Falla si DESTINO existe, no toca puertos ni
líneas comentadas, y al final comprueba que ningún `Endpoints` ni `Registro.Proxy` conserve `127.0.0.1` o `localhost`.

### serie_b.sh

Los sockets de control ssh los abre la persona antes (así el script no maneja claves); una vez por máquina remota, con la
contraseña de `usuario`:

```bash
mkdir -p ~/ami/ssh
for ip in 192.168.113.64 192.168.113.66 192.168.113.68; do
  ssh -M -S ~/ami/ssh/$ip -o ControlPersist=6h -fN usuario@$ip
done
```

Todo ssh/scp del script usa esos sockets (`ssh -n -S ...`, `scp -o ControlPath=...`); si un socket no está vivo, el script
se detiene y dice cuál abrir. Después, desde `proyecto/src` en 205m05 (con `VERSION_GIT.txt` y `installDist` ya hechos):

```bash
bash scripts/serie_b.sh --preparar    # config por máquina, copia del despliegue a .64/.66/.68 y comparación de jars
bash scripts/serie_b.sh --comprobar   # sockets, Java 17, rango efímero, puertos libres, carga, who, reloj, PostgreSQL 5544
export AMI_BD_CLAVE=...               # nunca en archivos ni argumentos
bash scripts/serie_b.sh --humo        # una corrida corta (240 s, mover a los 90 s, sonda de 200 s: SONDA_HUMO); no cuenta
nohup bash scripts/serie_b.sh > resultados/experimentos/serie_b_$(date +%Y%m%d).log 2>&1 &    # la serie
bash scripts/serie_b.sh --solo-resumir   # recalcula resumenes de la SERIE existente (escribe *_v2.csv)
```

`--preparar` crea `config-b-205m05`, `config-b-nucleo`, `config-b-ingA` y `config-b-ingB` (si ya existen no las rehace) y
copia a cada máquina remota `arquitectura-distribuida/*/build/install`, `comun/build/install` si existe, `scripts/` y
`VERSION_GIT.txt` en `~/ami/src`; no compila allí. Variables que se pueden sobrescribir: `SERIE`, `CONFIG_BASE`,
`IP_205`, `IP_NUCLEO`, `IP_A`, `IP_B`, `DIR_REMOTO`, `SSH_CTL`, `REPETICIONES` (3), `MOVER_EN` (120), `DURACION` (600),
`DRENAR` (120), `SONDA` (780; 0 = sin sonda), `EVENTOS`, `UMBRAL_HUECO_MS` (5000), `DATASET`, `INDICE`.

Cada corrida: limpia la base; arranca registro (.64), repositorio `--jdbc` (.65), cola, estado-red, acceso y
procesador-eventos (.64) e ingesta en el origen, comprobando cada puerto desde 205m05; lanza sonda y simulador (mismos
parámetros que A1f: factor 30, semilla 42, 2025-01-31 a 2025-02-02, 2 terminales de campo, sin críticas aleatorias, eventos
programados). A los `MOVER_EN` s de la primera línea del log del simulador anota `t_cero`, detiene la ingesta de origen
(`t_muerte`), arranca la del destino (`t_escuchando`) y lo guarda en `movimiento.txt`. Espera, drena, para
(ingesta de destino, núcleo, repositorio), copia logs y CSV de métricas a `<corrida>/remoto/<rol>/` y mide con
`conteo_bd.sh`, `cronometraje_4a.sh`, `cronometraje_4a_emision.sh` y `cruce_receptores.sh`. Salida en
`resultados/experimentos/<SERIE>-rN/` (`parametros.txt`, `clientes.txt` y `clientes_despues.txt`, `movimiento.txt`,
`control.txt`, `validez.txt`, `resumen_b.csv`) y una fila por corrida en `resultados/experimentos/<SERIE>_resumen_b.csv`.

- `validez` = `VALIDA` si todos los servicios vivieron hasta la parada, existe el resumen del simulador, hubo movimiento
  (`t_escuchando` presente y la ingesta nueva registró `recibidas > 0` en su CSV de métricas) y existe el conteo de la base.
  La serie se detiene ante la primera corrida no `VALIDA`; reanudar con la misma `SERIE` omite las ya `VALIDA`.
- `cumple_4a` es aparte de la validez: `restablecimiento_emision_ms` ≤ 30000, 0 críticas perdidas y clientes sin cambios
  (mismos cfg del simulador y de la sonda y mismo jar del simulador antes y después).
- Ctrl+C o `kill` sobre la serie apaga los servicios en las cuatro máquinas.
- Los `ssh` de arranque redirigen stdin, stdout y stderr del script remoto a `resultados/orq_b.log` para que el canal vuelva
  aunque `arrancar` deje procesos en segundo plano.

### cronometraje_4a_emision.sh

```bash
bash scripts/cronometraje_4a_emision.sh <id_corrida> <t_cero_ms> <t_muerte_ms> <salida.csv>
```

Solo SELECT (plantilla `sql/consultas/restablecimiento_4a_por_emision.sql.plantilla`). `ts_emision` y `ts_persistido` son
`bigint` en epoch ms. `restablecimiento_emision_ms` = mínimo `ts_persistido` de las lecturas con `ts_emision` ≥ `t_muerte`,
menos `t_cero`; `fin_drenaje_viejo_ms` = máximo `ts_persistido` de las lecturas con `ts_emision` < `t_cero`, menos `t_cero`;
además `lecturas_antes`, `lecturas_en_parada` y `lecturas_despues`. No necesita umbral de hueco.
Requiere `AMI_BD_URL`, `AMI_BD_USUARIO` y `AMI_BD_CLAVE`.

### serie_perdida.sh (Escenario 2: 30 % de pérdida en el enlace medidor → sistema)

Seis corridas (3 pares, monolito y distribuida alternados) con los parámetros de A1 a factor 30, `Fallos.Perdida=0.3`,
repositorio jdbc y `limpiar_bd.sh` antes de cada una. En 205m05, con `config-a1f-8000`:
`nohup bash scripts/serie_perdida.sh > resultados/experimentos/serie_perdida_$(date +%Y%m%d).log 2>&1 &` Se lanza desde `proyecto/src` (en 205m05, `~/ami/src`); la redirección del log es relativa a esa carpeta.
`--seco` imprime las 6 corridas sin ejecutar nada. Variables: `PERDIDA`, `PERDER_ACK`, `CORTE_SEG`, `CORTE_INICIO_SEG`, `SERIE`, `FECHA`,
`CONFIG_DIR` (`$HOME_AMI/config-a1f-8000`), `HOME_AMI` (`$HOME/ami`), `DATASET` (`$HOME/ami_datos/dataset_anual_completo`),
`INDICE` (`$HOME_AMI/indice`) y `EVENTOS_F30` (`$HOME_AMI/eventos_a1_f30_20261119.csv`).
Por corrida escribe `parametros_serie.txt`, `clientes_serie.txt` (SHA-256) y `veredicto.csv`/`veredicto.txt`
(`VALIDA`/`INVALIDA` del experimento y `CUMPLE_E2`/`NO_CUMPLE_E2` del sistema); resumen global `<SERIE>_resumen_perdida.csv`.
No se reanuda: para repetir, otra `SERIE` o `FECHA`. Se espera `NO_CUMPLE_E2` en el monolito (hipótesis: no tiene Reliable Messaging; la decide la medición).
