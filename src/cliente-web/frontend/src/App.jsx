import { useCallback, useEffect, useState } from 'react'
import { api, borrarToken, guardarToken, token } from './api.js'
import Login from './componentes/Login.jsx'
import Panel from './componentes/Panel.jsx'

export default function App() {
  const [sesion, setSesion] = useState(null)
  const [cargando, setCargando] = useState(Boolean(token()))

  // Al recargar la pagina se recupera la sesion si el token sigue vigente en el servidor
  useEffect(() => {
    if (!token()) return
    api.sesion()
      .then(setSesion)
      .catch(() => borrarToken())
      .finally(() => setCargando(false))
  }, [])

  const entrar = useCallback(async (usuario, clave) => {
    const s = await api.iniciarSesion(usuario, clave)
    guardarToken(s.token)
    setSesion(s)
  }, [])

  const salir = useCallback(async () => {
    try {
      await api.cerrarSesion()
    } catch {
      // la sesion ya no existia
    }
    borrarToken()
    setSesion(null)
  }, [])

  const vencida = useCallback(() => {
    borrarToken()
    setSesion(null)
  }, [])

  if (cargando) return <div className="centro">Cargando...</div>
  return sesion ? <Panel sesion={sesion} alSalir={salir} alVencer={vencida} /> : <Login alEntrar={entrar} />
}
