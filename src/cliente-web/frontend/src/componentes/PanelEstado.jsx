import { useEffect, useRef, useState } from 'react'
import { api } from '../api.js'
import { ESTADOS, ETIQUETA, entero, fecha } from '../formato.js'
import Insignia from './Insignia.jsx'

export default function PanelEstado({ sesion, resumen, alRefrescar, avisar }) {
  const [filtro, setFiltro] = useState('')
  const [soloEstado, setSoloEstado] = useState('')
  const [lista, setLista] = useState([])
  const ultimaCarga = useRef(0)
  const pendiente = useRef(null)

  // La tabla se recarga al cambiar el filtro (tras 300 ms sin escribir) y, como mucho cada 2 s,
  // cuando llegan cambios por SSE
  const cargar = useRef(() => {})
  cargar.current = () => {
    ultimaCarga.current = Date.now()
    api.transformadores(filtro).then(setLista).catch(() => {})
  }
  useEffect(() => {
    const t = setTimeout(() => cargar.current(), 300)
    return () => clearTimeout(t)
  }, [filtro])
  useEffect(() => {
    if (pendiente.current) return
    const espera = Math.max(0, 2000 - (Date.now() - ultimaCarga.current))
    pendiente.current = setTimeout(() => {
      pendiente.current = null
      cargar.current()
    }, espera)
  }, [resumen?.cambiosAplicados])
  useEffect(() => () => {
    clearTimeout(pendiente.current)
    pendiente.current = null
  }, [])

  async function refrescar() {
    try {
      alRefrescar(await api.refrescar())
      avisar('info', 'Foto del estado actualizada')
    } catch (e) {
      avisar('error', e.message)
    }
  }

  if (!resumen) return <div className="tarjeta">Cargando el estado de la red...</div>
  const visibles = soloEstado ? lista.filter((t) => t.estado === soloEstado) : lista
  const maxCircuito = Math.max(1, ...resumen.circuitos.map((c) => c.total))

  return (
    <>
      <section className="tarjetas-estado">
        {ESTADOS.map((e) => (
          <button key={e} className={`kpi e-borde-${e} ${soloEstado === e ? 'elegido' : ''}`}
            onClick={() => setSoloEstado(soloEstado === e ? '' : e)} title="Filtrar la tabla por este estado">
            <span className="kpi-valor">{entero(resumen.contadores[e] || 0)}</span>
            <span className="kpi-nombre">{ETIQUETA[e]}</span>
          </button>
        ))}
        <div className="kpi neutro">
          <span className="kpi-valor">{entero(resumen.transformadores)}</span>
          <span className="kpi-nombre">Transformadores en {sesion.zonas.length} {sesion.zonas.length === 1 ? 'zona' : 'zonas'}</span>
        </div>
      </section>

      <section className="tarjeta">
        <div className="titulo-seccion">
          <h2>Circuitos</h2>
          <span className="sutil">{entero(resumen.cambiosAplicados)} cambios recibidos por callback</span>
          <button className="secundario" onClick={refrescar}>Refrescar foto</button>
        </div>
        {resumen.circuitos.length === 0 ? <p className="sutil">Sin transformadores en sus zonas todavia.</p> : (
          <table>
            <thead><tr><th>Zona</th><th>Circuito</th><th>Transformadores</th><th style={{ width: '45%' }}>Distribución por estado</th></tr></thead>
            <tbody>
              {resumen.circuitos.map((c) => (
                <tr key={c.zona + c.circuitId} className="clic" onClick={() => setFiltro(c.circuitId)}>
                  <td>{c.zona}</td>
                  <td>{c.circuitId}</td>
                  <td>{c.total}</td>
                  <td>
                    <div className="barra-apilada" style={{ width: `${(c.total / maxCircuito) * 100}%` }}>
                      {ESTADOS.filter((e) => c.porEstado[e] > 0).map((e) => (
                        <div key={e} className={`seg e-fondo-${e}`} style={{ flex: c.porEstado[e] }}
                          title={`${ETIQUETA[e]}: ${c.porEstado[e]}`} />
                      ))}
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </section>

      <section className="tarjeta">
        <div className="titulo-seccion">
          <h2>Transformadores</h2>
          <input className="buscador" placeholder="Circuito, transformador o zona" value={filtro}
            onChange={(e) => setFiltro(e.target.value)} />
          {(filtro || soloEstado) && <button className="secundario" onClick={() => { setFiltro(''); setSoloEstado('') }}>Quitar filtros</button>}
          <span className="sutil">{visibles.length} de {lista.length}</span>
        </div>
        <div className="desplazable">
          <table>
            <thead><tr><th>Transformador</th><th>Circuito</th><th>Zona</th><th>Estado</th><th>Último evento</th><th>Medición</th></tr></thead>
            <tbody>
              {visibles.map((t) => (
                <tr key={t.transformerId}>
                  <td className="mono">{t.transformerId}</td>
                  <td>{t.circuitId}</td>
                  <td>{t.zona}</td>
                  <td><Insignia estado={t.estado} /></td>
                  <td className="mono">{t.ultimoEvento || '-'}</td>
                  <td>{fecha(t.tsMedicion)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>
    </>
  )
}
