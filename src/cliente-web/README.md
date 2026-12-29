# Cliente web del operador (despliegue web)

Es la interfaz gráfica del sistema, otra Vista del mismo MVC que la consola. Es una interfaz web para el operador y el analista, con la misma funcionalidad que la consola de `cliente-operador`:

- inicio de sesión con los usuarios del sistema (rol y zonas los decide el servicio de acceso, no el navegador);
- estado de la red por zona, circuito y transformador, actualizado en tiempo real;
- alertas en tiempo real (transformadores que pasan a Crítico o Sin servicio);
- balance energético y pérdidas no técnicas (R7), solo para analista y administrador, con la tabla por mes, por circuito y por transformador, y una gráfica de energía inyectada frente a facturada.

## Arquitectura

```
navegador (React) --HTTP/JSON + SSE--> cliente-web (Spring Boot) --ICE--> registro / acceso / estado-red / analítica
                                                                <--ICE callback (ObservadorEstado)--
```

El navegador no habla ICE. `cliente-web` actúa como Backend for Frontend: por cada sesión del navegador abre una sesión de operador con el mismo código del cliente de consola (`ModeloRed`, `ConexionServicios`, `VigilanteSuscripcion`, `ResumenMes` de `cliente-operador`), registra su propio `ObservadorEstado` en el adaptador `Callback` y reenvía al navegador los cambios por Server-Sent Events. En la distribuida localiza los servicios en el registro (Broker) y pasa por el Proxy de acceso, así que el filtrado por zona y por rol es el mismo que en la consola. Si `estado-red` se cae y vuelve, el vigilante re-suscribe y el navegador muestra el aviso de desconexión y de reconexión.

El token del navegador es opaco y distinto del token del servicio, que nunca sale del servidor. Las credenciales escritas en el login viven solo en memoria, igual que en la consola, para que el vigilante pueda volver a iniciar sesión si el servicio se reinicia.

| Método y ruta | Uso |
|---|---|
| `POST /api/sesion` | Inicia sesión (`{"usuario","clave"}`); devuelve el token. |
| `GET` / `DELETE /api/sesion` | Sesión actual / cerrar sesión. |
| `GET /api/estado`, `POST /api/estado/refrescar` | Resumen por estado y por circuito; refresco de la foto. |
| `GET /api/transformadores?filtro=` | Transformadores (filtro por circuito, transformador o zona). |
| `GET /api/alertas` | Últimas alertas. |
| `GET /api/eventos?token=` | SSE: `resumen`, `alerta`, `aviso`, `analitica`. |
| `POST /api/analitica`, `GET /api/analitica[/{id}]` | Lanza el balance (asíncrono) y consulta los cálculos de la sesión. |
| `GET /api/analitica/corridas/{idCorrida}/balance?mes=` | Balance guardado de una corrida. |

Las rutas protegidas usan `Authorization: Bearer <token>`. Errores: 401 sin sesión web, 403 acceso denegado, 400 petición inválida, 503 servicio no disponible.

## Compilar y ejecutar

Desde `proyecto/src`:

```bash
./gradlew :cliente-web:bootJar                 # deja cliente-web/build/libs/cliente-web.jar
bash scripts/iniciar_web.sh distribuida        # o: monolito
```

Abrir `http://localhost:8090`. Usuarios de la semilla: `operador01` … `operador30`, `analista01`, `admin01` (clave igual al usuario; con el modo `memoria`, los de demostración del repositorio en memoria).

El frontend compilado ya está en `src/main/resources/static`, así que no hace falta Node para compilar el jar. Para modificarlo: `cd cliente-web/frontend && npm install && npm run dev` (servidor en `http://localhost:5173` con `/api` redirigido al backend en 8090) y, al terminar, `npm run build` (o `./gradlew :cliente-web:construirFrontend`) para actualizar `static/`.

En una máquina sin acceso a Maven Central se puede compilar el resto del proyecto sin este módulo: `./gradlew -PsinWeb build installDist`.

## Despliegue en el laboratorio

`cliente-web` tiene que correr en la red del laboratorio, porque `estado-red` le abre conexión para los callbacks; desde un portátil fuera de la universidad no funcionaría. Se corre en 205m05 y se entra por un túnel SSH. Antes, el commit con este módulo tiene que estar desplegado en `~/ami/src` (trae `config/cliente-web.cfg` y `scripts/iniciar_web.sh`); como con cualquier despliegue en 205m05, se avisa al equipo y se anota el commit en `~/ami/VERSION_GIT.txt`.

```bash
# en el portátil: compilar y copiar el jar (el salto por 104m10 es el mismo del README)
./gradlew :cliente-web:bootJar
ssh -J usuario@10.0.0.110 usuario@192.168.113.65 mkdir -p ami/src/cliente-web/build/libs
scp -J usuario@10.0.0.110 cliente-web/build/libs/cliente-web.jar usuario@192.168.113.65:ami/src/cliente-web/build/libs/

# en 205m05, desde ~/ami/src (registro en 205m04 con los puertos 8xxx del Experimento B)
bash scripts/iniciar_web.sh distribuida --registro 192.168.113.64:8000 --callback 192.168.113.65 --puerto 8090 --fondo

# en el portátil: túnel y navegador en http://localhost:8090
ssh -J usuario@10.0.0.110 -N -L 8090:127.0.0.1:8090 usuario@192.168.113.65
```

Con todo en 205m05 y los puertos oficiales basta `bash scripts/iniciar_web.sh distribuida --fondo`. Con el monolito: `bash scripts/iniciar_web.sh monolito --fondo`. Para detenerlo: `kill "$(cat resultados/pids/cliente-web.pid)"`. Por defecto escucha solo en `127.0.0.1` (claves de demostración en una máquina compartida); `--abierto` lo expone a la red.

## Pruebas

`./gradlew :cliente-web:test`: `GestorSesionesTest` (sesiones, rol, validación, analítica asíncrona, cambios por callback) y `ApiControladorTest` (códigos HTTP de la API), con la capa ICE reemplazada por un doble.

Verificado además de punta a punta el 28 de noviembre, en local con la muestra `datos-muestra/m1` en modo memoria: contra el monolito y contra los 9 servicios de la distribuida, login correcto e incorrecto, foto inicial, cambios y alertas por SSE con el simulador a factor 600, restricción por zona (operador01 ve 2 de 4 transformadores) y por rol (operador recibe 403 en la analítica), balance de los meses 1 y 2 (6,796 % y 6,793 % de pérdidas en las dos arquitecturas), y caída y relanzamiento de `estado-red` con aviso de desconexión y re-suscripción automática. No se ha probado en 205m05.
