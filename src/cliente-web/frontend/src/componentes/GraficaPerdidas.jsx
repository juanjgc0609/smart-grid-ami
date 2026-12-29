import { MESES, kwh, pct } from '../formato.js'

// Barras de energia inyectada y facturada por mes, con el % de perdidas encima de cada mes.
export default function GraficaPerdidas({ meses }) {
  if (!meses.length) return null
  const ancho = 720
  const alto = 260
  const margen = { izq: 70, der: 16, arr: 50, aba: 30 }
  const max = Math.max(...meses.map((m) => m.inyectadaKwh), 1)
  const paso = (ancho - margen.izq - margen.der) / meses.length
  const barra = Math.min(28, paso / 3)
  const y = (v) => margen.arr + (alto - margen.arr - margen.aba) * (1 - v / max)
  const marcas = [0, 0.25, 0.5, 0.75, 1].map((f) => f * max)

  return (
    <svg className="grafica" viewBox={`0 0 ${ancho} ${alto}`} role="img" aria-label="Energía y pérdidas por mes">
      {marcas.map((v) => (
        <g key={v}>
          <line x1={margen.izq} x2={ancho - margen.der} y1={y(v)} y2={y(v)} className="rejilla" />
          <text x={margen.izq - 6} y={y(v) + 4} textAnchor="end" className="eje">{Math.round(v).toLocaleString('es-CO')}</text>
        </g>
      ))}
      {meses.map((m, i) => {
        const x = margen.izq + i * paso + paso / 2
        return (
          <g key={m.mes}>
            <rect x={x - barra - 1} y={y(m.inyectadaKwh)} width={barra} height={y(0) - y(m.inyectadaKwh)} className="b-inyectada">
              <title>{`Inyectada: ${kwh(m.inyectadaKwh)}`}</title>
            </rect>
            <rect x={x + 1} y={y(m.medidoresKwh)} width={barra} height={y(0) - y(m.medidoresKwh)} className="b-medidores">
              <title>{`Medidores: ${kwh(m.medidoresKwh)}`}</title>
            </rect>
            <text x={x} y={y(m.inyectadaKwh) - 6} textAnchor="middle" className="etiqueta-pct">{pct(m.porcentajePerdidas)}</text>
            <text x={x} y={alto - 10} textAnchor="middle" className="eje">{MESES[m.mes] || m.mes}</text>
          </g>
        )
      })}
      <text x={12} y={16} className="eje">kWh</text>
      <g transform={`translate(${margen.izq + 40}, 6)`}>
        <rect width="12" height="12" className="b-inyectada" /><text x="16" y="10" className="eje">Inyectada (macromedidor)</text>
        <rect x="190" y="0" width="12" height="12" className="b-medidores" /><text x="206" y="10" className="eje">Suma de medidores (facturada)</text>
      </g>
    </svg>
  )
}
