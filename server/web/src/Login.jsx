import { useEffect, useRef, useState } from 'preact/hooks'
import qrcode from 'qrcode-generator'
import { api, deviceName } from './api.js'
import { t } from './i18n.js'

// Signing in without a password (protocol v1 12.1): a code a member's phone approves; the page waits for it.
export function Login({ onSignedIn }) {
  const [login, setLogin] = useState(null)
  const [note, setNote] = useState('')
  const attempt = useRef(0)

  useEffect(() => {
    let stopped = false
    let timer
    const start = async () => {
      try {
        const { data } = await api('POST', '/api/v1/web/logins', { device: deviceName() })
        if (stopped) return
        setLogin(data)
        attempt.current = 0
        poll(data)
      } catch {
        setNote(t('loginFailed'))
        timer = setTimeout(start, 5000 * Math.min(++attempt.current, 6))
      }
    }
    const poll = async (l) => {
      if (stopped) return
      try {
        const { status, data } = await api('POST', `/api/v1/web/logins/${l.id}/claim`)
        if (status === 200) return onSignedIn(data)
        timer = setTimeout(() => poll(l), 2000)
      } catch (e) {
        if (e.status === 404) {
          setNote(t('loginExpired'))
          return start()
        }
        setNote(t('loginFailed'))
        timer = setTimeout(() => poll(l), 5000)
      }
    }
    start()
    return () => {
      stopped = true
      clearTimeout(timer)
    }
  }, [])

  const code = login ? login.code.slice(0, 4) + '-' + login.code.slice(4) : ''
  const qr = login ? qrSvg(`geocrew://web-login?server=${encodeURIComponent(location.origin)}&code=${login.code}`) : ''
  return (
    <main class="login">
      <h1>{t('loginTitle')}</h1>
      <ol>
        <li>{t('loginStep1')}</li>
        <li>{t('loginStep2')}</li>
        <li>{t('loginStep3')}</li>
      </ol>
      <div class="qr" dangerouslySetInnerHTML={{ __html: qr }} />
      <p class="code">{code}</p>
      <p class="note">{note || (login ? t('loginWaiting') : '')}</p>
      <a class="licenses" href="/licenses.txt">{t('licenses')}</a>
    </main>
  )
}

// The QR code as SVG; the library builds it from the text alone, nothing of the page goes in.
function qrSvg(text) {
  const q = qrcode(0, 'M')
  q.addData(text)
  q.make()
  return q.createSvgTag({ cellSize: 6, margin: 2, scalable: true })
}
