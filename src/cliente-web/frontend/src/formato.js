export const ESTADOS = ['Normal', 'Alerta', 'Critico', 'SinServicio', 'SinDatos']

export const ETIQUETA = {
  Normal: 'Normal',
  Alerta: 'Alerta',
  Critico: 'Crítico',
  SinServicio: 'Sin servicio',
  SinDatos: 'Sin datos',
}

const num = new Intl.NumberFormat('es-CO', { maximumFractionDigits: 2 })
const ent = new Intl.NumberFormat('es-CO', { maximumFractionDigits: 0 })

export const kwh = (v) => `${num.format(v)} kWh`
export const pct = (v) => `${num.format(v)} %`
export const entero = (v) => ent.format(v)

export function fecha(ms) {
  if (!ms) return '-'
  return new Date(ms).toLocaleString('es-CO', { dateStyle: 'short', timeStyle: 'medium' })
}

export function duracion(ms) {
  if (ms < 1000) return `${ms} ms`
  const s = ms / 1000
  if (s < 120) return `${num.format(s)} s`
  return `${Math.floor(s / 60)} min ${Math.round(s % 60)} s`
}

export const MESES = ['', 'Ene', 'Feb', 'Mar', 'Abr', 'May', 'Jun', 'Jul', 'Ago', 'Sep', 'Oct', 'Nov', 'Dic']
