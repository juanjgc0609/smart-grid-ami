import { useEffect, useMemo, useState } from 'react'
import { api } from '../api.js'
import { MESES, duracion, entero, fecha, kwh, pct } from '../formato.js'
import GraficaPerdidas from './GraficaPerdidas.jsx'

const claseClasificacion = (c) => (c?.startsWith('ALTO RIESGO') ? 'c-alto' : c?.startsWith('NORMAL') ? 'c-normal' : 'c-sin')

const ESTADO_TRABAJO = { EN_CURSO: 'En curso', TERMINADO: 'Terminado', FALLIDO: 'Fallido' }

export default function PanelAnalitica({ version, avisar }) {
  const [desde, setDesde] = useState(1)
  const [hasta, setHasta] = useState(12)
  const [trabajadores, setTrabajadores] = useState(0)
  const [trabajos, setTrabajos] = useState([])
  const [elegido, setElegido] = useState(null)
  const [detalle, setDetalle] = useState(null)
  const [enviando, setEnviando] = useState(false)

  useEffect(() => {
    api.trabajos().then((l) => {
      setTrabajos(l)
      if (!elegido && l.length) setElegido(l[0].id)
    }).catch(() => {})
  }, [version]) // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    if (!elegido) return
    api.trabajo(elegido).then(setDetalle).catch((e) => avisar('error', e.message))
  }, [elegido, version, avisar])

  async function lanzar(e) {
    e.preventDefault()
    setEnviando(true)
    try {
      const t = await api.lanzarBalance({ mesDesde: Number(desde), mesHasta: Number(hasta), trabajadores: Number(trabajadores), transformadores: [] })
      setTrabajos((l) => [t, ...l])
      setElegido(t.id)
      avisar('info', `Balance ${t.id} lanzado (meses ${desde} a ${hasta}); el resultado llega solo`)
    } catch (err) {
      avisar('error', err.message)
    } finally {
      setEnviando(false)
    }
  }

  return (
    <>
      <section className="tarjeta">
        <div className="titulo-seccion"><h2>Balance energético y pérdidas no técnicas (R7)</h2></div>
        <form className="fila-form" onSubmit={lanzar}>
          <label>Mes desde
            <select value={desde} onChange={(e) => setDesde(e.target.value)}>
              {MESES.slice(1).map((m, i) => <option key={m} value={i + 1}>{i + 1} · {m}</option>)}
            </select>
          </label>
          <label>Mes hasta
            <select value={hasta} onChange={(e) => setHasta(e.target.value)}>
              {MESES.slice(1).map((m, i) => <option key={m} value={i + 1}>{i + 1} · {m}</option>)}
            </select>
          </label>
          <label>Trabajadores
            <input type="number" min="0" max="64" value={trabajadores} onChange={(e) => setTrabajadores(e.target.value)} />
            <span className="sutil">0 = los que decida el maestro</span>
          </label>
          <button type="submit" disabled={enviando || Number(desde) > Number(hasta)}>Calcular balance</button>
        </form>
        <p className="sutil">El cálculo del año completo tarda varios minutos (Master-Worker en la distribuida); la página sigue disponible y avisa al terminar.</p>
      </section>

      {trabajos.length > 0 && (
        <section className="tarjeta">
          <div className="titulo-seccion"><h2>Cálculos de esta sesión</h2></div>
          <table>
            <thead><tr><th>Id</th><th>Meses</th><th>Trabajadores</th><th>Inicio</th><th>Estado</th><th>Duración</th></tr></thead>
            <tbody>
              {trabajos.map((t) => (
                <tr key={t.id} className={`clic ${t.id === elegido ? 'elegida' : ''}`} onClick={() => setElegido(t.id)}>
                  <td className="mono">{t.id}</td>
                  <td>{t.parametros.mesDesde} a {t.parametros.mesHasta}</td>
                  <td>{t.parametros.trabajadores || 'auto'}</td>
                  <td>{fecha(t.inicio)}</td>
                  <td><span className={`insignia t-${t.estado}`}>{ESTADO_TRABAJO[t.estado]}</span></td>
                  <td>{t.fin ? duracion(t.fin - t.inicio) : '...'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>
      )}

      {detalle?.estado === 'FALLIDO' && <div className="tarjeta error">El cálculo {detalle.id} fallo: {detalle.error}</div>}
      {detalle?.estado === 'EN_CURSO' && <div className="tarjeta">Calculando {detalle.id}... <span className="girando" /></div>}
      {detalle?.resultado && <Resultado r={detalle.resultado} />}
    </>
  )
}

function Resultado({ r }) {
  const [mes, setMes] = useState(0)
  const [orden, setOrden] = useState('porcentajePerdidas')
  const mesesDisponibles = r.meses.map((m) => m.mes)
  const circuitos = useMemo(() => r.circuitos.filter((c) => !mes || c.mes === mes)
    .sort((a, b) => a.circuitId.localeCompare(b.circuitId) || a.mes - b.mes), [r, mes])
  const transformadores = useMemo(() => r.transformadores.filter((t) => !mes || t.mes === mes)
    .sort((a, b) => (orden === 'transformerId' ? a.transformerId.localeCompare(b.transformerId) : b[orden] - a[orden]))
    .slice(0, 300), [r, mes, orden])
  const total = r.meses.reduce((s, m) => ({ i: s.i + m.inyectadaKwh, f: s.f + m.medidoresKwh, p: s.p + m.perdidasKwh }), { i: 0, f: 0, p: 0 })

  return (
    <>
      <section className="tarjetas-estado">
        <div className="kpi neutro"><span className="kpi-valor">{duracion(r.duracionMs)}</span><span className="kpi-nombre">Duración ({r.implementacion}, {r.trabajadores} trabajadores)</span></div>
        <div className="kpi neutro"><span className="kpi-valor">{pct(total.i > 0 ? (total.p / total.i) * 100 : 0)}</span><span className="kpi-nombre">Pérdidas del periodo ({kwh(total.p)})</span></div>
        <div className="kpi e-borde-Critico"><span className="kpi-valor">{r.transformadoresCriticos.length}</span><span className="kpi-nombre">Transformadores críticos (alto riesgo en meses consecutivos)</span></div>
        <div className="kpi e-borde-Critico"><span className="kpi-valor">{r.circuitosCriticos.length}</span><span className="kpi-nombre">Circuitos críticos</span></div>
        <div className={`kpi ${r.filasSinCuadrar === 0 ? 'e-borde-Normal' : 'e-borde-Alerta'}`}><span className="kpi-valor">{r.filasSinCuadrar}</span><span className="kpi-nombre">Filas sin cuadrar · {r.tareasReasignadas} tareas reasignadas</span></div>
      </section>

      <section className="tarjeta">
        <div className="titulo-seccion"><h2>Energía por mes</h2><span className="sutil mono">corrida {r.idCorrida}</span></div>
        <GraficaPerdidas meses={r.meses} />
        <table>
          <thead><tr><th>Mes</th><th>Inyectada</th><th>Medidores</th><th>Pérdidas</th><th>% pérdidas</th><th>Trf. en alto riesgo</th></tr></thead>
          <tbody>
            {r.meses.map((m) => (
              <tr key={m.mes}><td>{MESES[m.mes]}</td><td>{kwh(m.inyectadaKwh)}</td><td>{kwh(m.medidoresKwh)}</td><td>{kwh(m.perdidasKwh)}</td><td>{pct(m.porcentajePerdidas)}</td><td>{m.transformadoresCriticos}</td></tr>
            ))}
          </tbody>
        </table>
      </section>

      {(r.transformadoresCriticos.length > 0 || r.circuitosCriticos.length > 0) && (
        <section className="tarjeta">
          <div className="titulo-seccion"><h2>Puntos críticos con fugas o hurto continuo</h2></div>
          <p><strong>Circuitos:</strong> {r.circuitosCriticos.join(', ') || 'ninguno'}</p>
          <p><strong>Transformadores:</strong> <span className="mono">{r.transformadoresCriticos.join(', ') || 'ninguno'}</span></p>
        </section>
      )}

      <section className="tarjeta">
        <div className="titulo-seccion">
          <h2>Detalle</h2>
          <label className="en-linea">Mes
            <select value={mes} onChange={(e) => setMes(Number(e.target.value))}>
              <option value={0}>Todos</option>
              {mesesDisponibles.map((m) => <option key={m} value={m}>{MESES[m]}</option>)}
            </select>
          </label>
        </div>
        <h3>Por circuito</h3>
        <div className="desplazable corto">
          <table>
            <thead><tr><th>Circuito</th><th>Mes</th><th>Inyectada</th><th>Medidores</th><th>Pérdidas</th><th>%</th><th>Trf. en alto riesgo</th></tr></thead>
            <tbody>{circuitos.map((c) => (
              <tr key={c.circuitId + c.mes}><td>{c.circuitId}</td><td>{MESES[c.mes]}</td><td>{kwh(c.inyectadaKwh)}</td><td>{kwh(c.medidoresKwh)}</td><td>{kwh(c.perdidasKwh)}</td><td>{pct(c.porcentajePerdidas)}</td><td>{c.transformadoresCriticos}</td></tr>
            ))}</tbody>
          </table>
        </div>
        <h3>Por transformador <span className="sutil">({transformadores.length} filas)</span></h3>
        <label className="en-linea">Ordenar por
          <select value={orden} onChange={(e) => setOrden(e.target.value)}>
            <option value="porcentajePerdidas">% de pérdidas</option>
            <option value="perdidasKwh">Pérdidas kWh</option>
            <option value="transformerId">Transformador</option>
          </select>
        </label>
        <div className="desplazable">
          <table>
            <thead><tr><th>Transformador</th><th>Circuito</th><th>Mes</th><th>Inyectada</th><th>Medidores</th><th>Pérdidas</th><th>%</th><th>Clasificación</th><th>Medidores con datos</th><th>Eventos campo</th></tr></thead>
            <tbody>{transformadores.map((t) => (
              <tr key={t.transformerId + t.mes}>
                <td className="mono">{t.transformerId}</td><td>{t.circuitId}</td><td>{MESES[t.mes]}</td>
                <td>{kwh(t.inyectadaKwh)}</td><td>{kwh(t.medidoresKwh)}</td><td>{kwh(t.perdidasKwh)}</td><td>{pct(t.porcentajePerdidas)}</td>
                <td><span className={`insignia ${claseClasificacion(t.clasificacion)}`}>{t.clasificacion || '-'}</span></td>
                <td>{entero(t.medidoresConDatos)} / {entero(t.medidoresEsperados)}</td><td>{t.eventosCampo}</td>
              </tr>
            ))}</tbody>
          </table>
        </div>
      </section>
    </>
  )
}
