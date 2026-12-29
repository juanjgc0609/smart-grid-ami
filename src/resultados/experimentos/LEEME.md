# Resultados de los experimentos

Medidos en 205m05 (sesion 15, 2026-11-16) con el codigo `c2c68ba`, la base `smartgrid` (PostgreSQL, puerto 5544) y 3 repeticiones por nivel. El analisis esta en `docs/borradores/Seccion5_Resultados_borrador.md`.

| Carpeta | Contenido |
|---|---|
| `s15-5a/` | Escenario 5a: analitica del anio completo con cache fria. Monolito y distribuida con 1, 2 y 4 trabajadores. Incluye `vmstat_s15_5a.log` (muestreo del disco durante la serie). |
| `s15-5b/` | Escenario 5b: meses 1 a 3 con cache caliente. |
| `s15-5b-calentamiento/` | Corrida de calentamiento de 5b, descartada del analisis. |
| `medicion_a2_s15.log` | Bitacora del script que lanzo las 24 corridas. |

Cada corrida (`<serie>/<sistema>-t<N>/r<k>/`) guarda los parametros, la configuracion usada, los logs de los servicios, las metricas por servicio (`servicios/`) y los balances que se compararon con `comparar_balances.sh`.
