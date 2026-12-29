// Cliente HTTP del backend (cliente-web). El token va en sessionStorage: se pierde al cerrar la pestana.
const CLAVE = 'ami.token'

export const token = () => sessionStorage.getItem(CLAVE)
export const guardarToken = (t) => sessionStorage.setItem(CLAVE, t)
export const borrarToken = () => sessionStorage.removeItem(CLAVE)

export class ErrorApi extends Error {
  constructor(estado, mensaje) {
    super(mensaje)
    this.estado = estado
  }
}

async function pedir(metodo, ruta, cuerpo) {
  const cabeceras = { Accept: 'application/json' }
  const t = token()
  if (t) cabeceras.Authorization = `Bearer ${t}`
  if (cuerpo !== undefined) cabeceras['Content-Type'] = 'application/json'
  let r
  try {
    r = await fetch(`/api${ruta}`, {
      method: metodo,
      headers: cabeceras,
      body: cuerpo === undefined ? undefined : JSON.stringify(cuerpo),
    })
  } catch {
    throw new ErrorApi(0, 'No hay conexión con el servidor web')
  }
  if (r.status === 204) return null
  const datos = await r.json().catch(() => null)
  if (!r.ok) throw new ErrorApi(r.status, datos?.mensaje || `Error ${r.status}`)
  return datos
}

export const api = {
  iniciarSesion: (usuario, clave) => pedir('POST', '/sesion', { usuario, clave }),
  sesion: () => pedir('GET', '/sesion'),
  cerrarSesion: () => pedir('DELETE', '/sesion'),
  estado: () => pedir('GET', '/estado'),
  refrescar: () => pedir('POST', '/estado/refrescar'),
  transformadores: (filtro) => pedir('GET', `/transformadores?filtro=${encodeURIComponent(filtro || '')}`),
  alertas: () => pedir('GET', '/alertas'),
  lanzarBalance: (p) => pedir('POST', '/analitica', p),
  trabajos: () => pedir('GET', '/analitica'),
  trabajo: (id) => pedir('GET', `/analitica/${encodeURIComponent(id)}`),
  balanceGuardado: (idCorrida, mes) =>
    pedir('GET', `/analitica/corridas/${encodeURIComponent(idCorrida)}/balance?mes=${mes}`),
}

// Eventos en tiempo real (SSE). Devuelve la funcion para cerrarlos.
export function abrirEventos(manejadores, alFallar) {
  const fuente = new EventSource(`/api/eventos?token=${encodeURIComponent(token())}`)
  for (const [nombre, f] of Object.entries(manejadores)) {
    fuente.addEventListener(nombre, (e) => f(JSON.parse(e.data)))
  }
  fuente.onopen = () => alFallar(false)
  fuente.onerror = () => alFallar(true)
  return () => fuente.close()
}
