import { fecha } from '../formato.js'
import Insignia from './Insignia.jsx'

export default function PanelAlertas({ alertas }) {
  return (
    <section className="tarjeta">
      <div className="titulo-seccion">
        <h2>Alertas en tiempo real</h2>
        <span className="sutil">Transformadores que pasaron a Crítico o Sin servicio (la más reciente primero)</span>
      </div>
      {alertas.length === 0 ? <p className="sutil">No hay alertas desde que inició sesión.</p> : (
        <table>
          <thead><tr><th>Medición</th><th>Transformador</th><th>Circuito</th><th>Zona</th><th>Estado</th><th>Evento</th></tr></thead>
          <tbody>
            {alertas.map((a, i) => (
              <tr key={`${a.transformerId}-${a.tsMedición}-${i}`} className={i === 0 ? 'nueva' : ''}>
                <td>{fecha(a.tsMedición)}</td>
                <td className="mono">{a.transformerId}</td>
                <td>{a.circuitId}</td>
                <td>{a.zona}</td>
                <td><Insignia estado={a.estado} /></td>
                <td className="mono">{a.ultimoEvento || '-'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  )
}
