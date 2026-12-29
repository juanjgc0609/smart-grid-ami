import { useCallback, useEffect, useRef, useState } from 'react'
import { abrirEventos, api } from '../api.js'
import PanelEstado from './PanelEstado.jsx'
import MapaRed from './MapaRed.jsx'
import PanelAlertas from './PanelAlertas.jsx'
import PanelAnalitica from './PanelAnalitica.jsx'

const ROL = { Operador: 'Operador', Analista: 'Analista', Administrador: 'Administrador' }

export default function Panel({ sesion, alSalir, alVencer }) {
  const [pestana, setPestana] = useState('estado')
  const [resumen, setResumen] = useState(null)
  const [alertas, setAlertas] = useState([])
  const [avisos, setAvisos] = useState([])
  const [sinEventos, setSinEventos] = useState(false)
  const [caida, setCaida] = useState('')          // aviso de suscripcion perdida hasta que llegue "Reconectado"
  const [versionAnalitica, setVersionAnalitica] = useState(0)
  const [noLeidas, setNoLeidas] = useState(0)
  const pestanaRef = useRef(pestana)
  pestanaRef.current = pestana

  const avisar = useCallback((tipo, texto) => {
    const id = `${Date.now()}-${Math.random()}`
    setAvisos((a) => [{ id, tipo, texto }, ...a].slice(0, 4))
    setTimeout(() => setAvisos((a) => a.filter((x) => x.id !== id)), 6000)
  }, [])

  useEffect(() => {
    api.estado().then(setResumen).catch((e) => (e.estado === 401 ? alVencer() : avisar('error', e.message)))
    api.alertas().then(setAlertas).catch(() => {})
    const cerrar = abrirEventos(
      {
        resumen: setResumen,
        alerta: (a) => {
          setAlertas((l) => [a, ...l].slice(0, 100))
          if (pestanaRef.current !== 'alertas') setNoLeidas((n) => n + 1)
          avisar('alerta', `${a.transformerId} (${a.circuitId}) paso a ${a.estado}: ${a.ultimoEvento || 'sin codigo'}`)
        },
        aviso: (a) => {
          avisar(a.tipo, a.texto)
          if (a.tipo === 'error' && /perdida|restablecer/i.test(a.texto)) setCaida(a.texto)
          if (/^Reconectado/i.test(a.texto)) setCaida('')
        },
        analitica: (t) => {
          setVersionAnalitica((v) => v + 1)
          avisar(t.estado === 'TERMINADO' ? 'info' : 'error',
            t.estado === 'TERMINADO' ? `Balance ${t.id} terminado` : `Balance ${t.id} fallo: ${t.error}`)
        },
      },
      async (fallo) => {
        setSinEventos(fallo)
        if (fallo) {
          try {
            await api.sesion()
          } catch (e) {
            if (e.estado === 401) alVencer()
          }
        }
      },
    )
    return cerrar
  }, [alVencer, avisar])

  const conectado = resumen?.conectado !== false && !sinEventos && !caida
  const puedeAnalitica = sesion.rol !== 'Operador'

  return (
    <div className="app">
      <header className="barra">
        <div className="marca">Smart Grid AMI</div>
        <nav>
          <button className={pestana === 'estado' ? 'activa' : ''} onClick={() => setPestana('estado')}>Estado de la red</button>
          <button className={pestana === 'mapa' ? 'activa' : ''} onClick={() => setPestana('mapa')}>Mapa</button>
          <button className={pestana === 'alertas' ? 'activa' : ''} onClick={() => { setPestana('alertas'); setNoLeidas(0) }}>
            Alertas {noLeidas > 0 && <span className="contador">{noLeidas}</span>}
          </button>
          <button className={pestana === 'analitica' ? 'activa' : ''} onClick={() => setPestana('analitica')}>Balance energético</button>
        </nav>
        <div className="usuario">
          <span className={`punto ${conectado ? 'ok' : 'mal'}`} title={conectado ? 'Conectado' : caida || resumen?.aviso || 'Sin eventos en tiempo real'} />
          <div>
            <strong>{sesion.usuario}</strong>
            <div className="sutil" title={sesion.zonas.join(', ')}>{ROL[sesion.rol] || sesion.rol} · {sesion.modo === 'registro' ? 'distribuida' : 'monolito'}</div>
          </div>
          <button className="secundario" onClick={alSalir}>Salir</button>
        </div>
      </header>

      {!conectado && (
        <div className="franja-error">{caida || resumen?.aviso || 'Se perdió la conexión de eventos; reintentando...'}</div>
      )}

      <main>
        {pestana === 'estado' && <PanelEstado sesion={sesion} resumen={resumen} alRefrescar={setResumen} avisar={avisar} />}
        {/* El mapa queda montado aunque no se vea, para conservar el historial de cambios de la sesión */}
        <div hidden={pestana !== 'mapa'}><MapaRed resumen={resumen} /></div>
        {pestana === 'alertas' && <PanelAlertas alertas={alertas} />}
        {pestana === 'analitica' && (puedeAnalitica
          ? <PanelAnalitica version={versionAnalitica} avisar={avisar} />
          : <div className="tarjeta">El balance energético anual es solo para analistas y administradores (R7). Su rol es Operador.</div>)}
      </main>

      <div className="avisos">
        {avisos.map((a) => <div key={a.id} className={`aviso ${a.tipo}`}>{a.texto}</div>)}
      </div>
    </div>
  )
}
