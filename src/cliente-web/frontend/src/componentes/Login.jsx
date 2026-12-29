import { useState } from 'react'

export default function Login({ alEntrar }) {
  const [usuario, setUsuario] = useState('')
  const [clave, setClave] = useState('')
  const [error, setError] = useState('')
  const [enviando, setEnviando] = useState(false)

  async function enviar(e) {
    e.preventDefault()
    setError('')
    setEnviando(true)
    try {
      await alEntrar(usuario, clave)
    } catch (err) {
      setError(err.message)
    } finally {
      setEnviando(false)
    }
  }

  return (
    <div className="login">
      <form className="tarjeta login-caja" onSubmit={enviar}>
        <h1>Smart Grid AMI</h1>
        <p className="sutil">Centro de operación de la red de distribucion</p>
        <label>
          Usuario
          <input value={usuario} onChange={(e) => setUsuario(e.target.value)} autoFocus autoComplete="username" />
        </label>
        <label>
          Clave
          <input type="password" value={clave} onChange={(e) => setClave(e.target.value)} autoComplete="current-password" />
        </label>
        {error && <div className="error">{error}</div>}
        <button type="submit" disabled={enviando || !usuario || !clave}>
          {enviando ? 'Conectando...' : 'Iniciar sesión'}
        </button>
      </form>
    </div>
  )
}
