import { render } from 'preact'
import { useEffect, useState } from 'preact/hooks'
import { api } from './api.js'
import { LANG, t } from './i18n.js'
import { Console } from './Console.jsx'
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
    document.documentElement.lang = LANG
    document.title = t('title')
    load()
  }, [])

  if (session === undefined) return null
  if (session === null) return <Login onSignedIn={load} />
  return <Console session={session} onSignedOut={() => setSession(null)} />
}

render(<App />, document.getElementById('app'))
