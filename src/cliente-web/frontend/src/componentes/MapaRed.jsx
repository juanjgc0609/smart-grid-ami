import { useEffect, useMemo, useRef, useState } from 'react'
import { api } from '../api.js'
import { ESTADOS, ETIQUETA, entero, fecha } from '../formato.js'
import Insignia from './Insignia.jsx'

// Mapa esquematico de la red: zona -> circuito (alimentador) -> transformadores, coloreados por estado.
// Usa los mismos datos que la tabla de transformadores y se refresca con los cambios que llegan por callback (SSE).
const GRAVEDAD = { Normal: 0, SinDatos: 1, Alerta: 2, Critico: 3, SinServicio: 4 }
const DESTELLO_MS = 4000

export default function MapaRed({ resumen }) {
  const [lista, setLista] = useState([])
  const [cargado, setCargado] = useState(false)
  const [elegido, setElegido] = useState(null)
  const [soloNovedad, setSoloNovedad] = useState(false)
  const [historial, setHistorial] = useState({})     // transformerId -> [{estado, instante}]
  const [cambiados, setCambiados] = useState({})     // transformerId -> instante del ultimo cambio visto
  const anterior = useRef(null)
  const ultimaCarga = useRef(0)
  const pendiente = useRef(null)

  const cargar = useRef(() => {})
  cargar.current = () => {
    ultimaCarga.current = Date.now()
    api.transformadores('').then((nueva) => {
      const ahora = Date.now()
      if (anterior.current) {
        // El estado anterior se copia aqui: los actualizadores de React corren despues de reasignar anterior.current
        const previo = anterior.current
        const cambios = nueva
          .filter((t) => previo[t.transformerId] && previo[t.transformerId] !== t.estado)
          .map((t) => ({ id: t.transformerId, desde: previo[t.transformerId], estado: t.estado }))
        if (cambios.length) {
          setCambiados((c) => {
            const n = { ...c }
            cambios.forEach((x) => { n[x.id] = ahora })
            return n
          })
          setHistorial((h) => {
            const n = { ...h }
            cambios.forEach((x) => {
              n[x.id] = [{ estado: x.estado, desde: x.desde, instante: ahora }, ...(n[x.id] || [])].slice(0, 8)
            })
            return n
          })
        }
      }
      anterior.current = Object.fromEntries(nueva.map((t) => [t.transformerId, t.estado]))
      setLista(nueva)
      setCargado(true)
    }).catch(() => setCargado(true))
  }

  // Carga inicial y luego, como mucho cada segundo, cuando el resumen informa cambios nuevos
  useEffect(() => { cargar.current() }, [])
  useEffect(() => {
    if (pendiente.current) return
    const espera = Math.max(0, 1000 - (Date.now() - ultimaCarga.current))
    pendiente.current = setTimeout(() => {
      pendiente.current = null
      cargar.current()
    }, espera)
  }, [resumen?.cambiosAplicados])
  useEffect(() => () => clearTimeout(pendiente.current), [])

  // Apaga el destello de los transformadores que cambiaron hace mas de DESTELLO_MS
  useEffect(() => {
    const t = setInterval(() => {
      const limite = Date.now() - DESTELLO_MS
      setCambiados((c) => {
        const vivos = Object.entries(c).filter(([, v]) => v > limite)
        return vivos.length === Object.keys(c).length ? c : Object.fromEntries(vivos)
      })
    }, 1000)
    return () => clearInterval(t)
  }, [])

  const zonas = useMemo(() => {
    const porZona = new Map()
    for (const t of lista) {
      if (!porZona.has(t.zona)) porZona.set(t.zona, new Map())
      const circuitos = porZona.get(t.zona)
      if (!circuitos.has(t.circuitId)) circuitos.set(t.circuitId, [])
      circuitos.get(t.circuitId).push(t)
    }
    return [...porZona.entries()].sort(([a], [b]) => a.localeCompare(b)).map(([zona, circuitos]) => ({
      zona,
      circuitos: [...circuitos.entries()].sort(([a], [b]) => a.localeCompare(b)).map(([circuitId, trfs]) => ({
        circuitId,
        transformadores: trfs.sort((a, b) => a.transformerId.localeCompare(b.transformerId, undefined, { numeric: true })),
        peor: trfs.reduce((p, t) => (GRAVEDAD[t.estado] > GRAVEDAD[p] ? t.estado : p), 'Normal'),
      })),
    }))
  }, [lista])

  const contadores = useMemo(() => {
    const c = Object.fromEntries(ESTADOS.map((e) => [e, 0]))
    lista.forEach((t) => { c[t.estado] = (c[t.estado] || 0) + 1 })
    return c
  }, [lista])

  const detalle = elegido && lista.find((t) => t.transformerId === elegido)
  const conNovedad = (t) => t.estado !== 'Normal'

  if (!cargado) return <div className="tarjeta">Cargando el mapa de la red...</div>
  if (lista.length === 0) return <div className="tarjeta">Todavía no hay transformadores en sus zonas.</div>

  return (
    <div className="mapa">
      <section className="tarjeta mapa-lienzo">
        <div className="titulo-seccion">
          <h2>Mapa de la red</h2>
          <div className="leyenda">
            {ESTADOS.map((e) => (
              <span key={e} className="leyenda-item"><span className={`muestra e-fondo-${e}`} />{ETIQUETA[e]} ({entero(contadores[e])})</span>
            ))}
          </div>
          <label className="en-linea"><input type="checkbox" checked={soloNovedad} onChange={(e) => setSoloNovedad(e.target.checked)} />Solo con novedad</label>
        </div>

        <div className="mapa-zonas">
        {zonas.map(({ zona, circuitos }) => (
          <div key={zona} className="mapa-zona">
            <h3>{zona}</h3>
            <div className="mapa-circuitos">
              {circuitos.map(({ circuitId, transformadores, peor }) => {
                const visibles = soloNovedad ? transformadores.filter(conNovedad) : transformadores
                return (
                  <div key={circuitId} className={`circuito e-borde-${peor}`}>
                    <div className="circuito-cabecera">
                      <span className="subestacion" title="Alimentador de media tensión">⚡</span>
                      <strong>{circuitId}</strong>
                      <span className="sutil">{transformadores.length} transformadores</span>
                      <Insignia estado={peor} />
                    </div>
                    <div className="alimentador">
                      {visibles.length === 0 && <span className="sutil">Sin novedades en este circuito.</span>}
                      {visibles.map((t) => (
                        <button key={t.transformerId} type="button"
                          className={`nodo e-fondo-${t.estado} ${cambiados[t.transformerId] ? 'cambio' : ''} ${elegido === t.transformerId ? 'elegido' : ''} ${GRAVEDAD[t.estado] >= 3 ? 'grave' : ''}`}
                          title={`${t.transformerId} · ${ETIQUETA[t.estado] || t.estado}${t.ultimoEvento ? ` · ${t.ultimoEvento}` : ''}`}
                          onClick={() => setElegido(elegido === t.transformerId ? null : t.transformerId)}>
                          {t.transformerId.replace(/^T-?/, '')}
                        </button>
                      ))}
                    </div>
                  </div>
                )
              })}
            </div>
          </div>
        ))}
        </div>
      </section>

      <aside className="tarjeta mapa-detalle">
        {!detalle ? (
          <>
            <h2>Detalle</h2>
            <p className="sutil">Seleccione un transformador en el mapa para ver su estado, el último evento y los cambios recibidos en esta sesión.</p>
            <p className="sutil">Los nodos parpadean cuando su estado cambia y laten mientras están en Crítico o Sin servicio.</p>
          </>
        ) : (
          <>
            <div className="titulo-seccion">
              <h2 className="mono">{detalle.transformerId}</h2>
              <button className="secundario" onClick={() => setElegido(null)}>Cerrar</button>
            </div>
            <dl className="ficha">
              <dt>Estado</dt><dd><Insignia estado={detalle.estado} /></dd>
              <dt>Circuito</dt><dd>{detalle.circuitId}</dd>
              <dt>Zona</dt><dd>{detalle.zona}</dd>
              <dt>Último evento</dt><dd className="mono">{detalle.ultimoEvento || '-'}</dd>
              <dt>Medición</dt><dd>{fecha(detalle.tsMedicion)}</dd>
            </dl>
            <h3>Cambios en esta sesión</h3>
            {(historial[detalle.transformerId] || []).length === 0
              ? <p className="sutil">Sin cambios desde que abrió el mapa.</p>
              : (
                <ul className="historial">
                  {historial[detalle.transformerId].map((h, i) => (
                    <li key={i}><span className="sutil">{new Date(h.instante).toLocaleTimeString('es-CO')}</span> {ETIQUETA[h.desde] || h.desde} → <Insignia estado={h.estado} /></li>
                  ))}
                </ul>
              )}
          </>
        )}
      </aside>
    </div>
  )
}
