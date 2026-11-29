import { render } from 'preact'
import { useEffect, useState } from 'preact/hooks'
import { api } from './api.js'
import { t } from './i18n.js'
import { Login } from './Login.jsx'
import './style.css'

// The console: the sign-in page until the session cookie says who this is (protocol v1 12.2).
function App() {
  const [session, setSession] = useState(undefined)

  const load = () =>
    api('GET', '/api/v1/web/session')
      .then(({ data }) => setSession(data))
      .catch(() => setSession(null))
  useEffect(() => {
    document.title = t('title')
    load()
  }, [])

  if (session === undefined) return null
  if (session === null) return <Login onSignedIn={load} />
  return (
    <main class="home">
      <header>
        <span>{t('signedInAs', { name: session.nickname })}</span>
        <button onClick={() => api('POST', '/api/v1/web/logout').finally(() => setSession(null))}>{t('logout')}</button>
      </header>
    </main>
  )
}

render(<App />, document.getElementById('app'))
