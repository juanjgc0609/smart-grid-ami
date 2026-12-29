import { ETIQUETA } from '../formato.js'

export default function Insignia({ estado }) {
  return <span className={`insignia e-${estado}`}>{ETIQUETA[estado] || estado}</span>
}
