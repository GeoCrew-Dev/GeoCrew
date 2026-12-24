import { useState } from 'preact/hooks'
import { whyNot } from './Chat.jsx'
import { t } from './i18n.js'

// Something under way, and why the last try came to nothing: run(what) does [what], and says whether it went well.
export function useRun(why = whyNot) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const run = async (what) => {
    setBusy(true)
    setError('')
    try {
      await what()
      return true
    } catch (e) {
      setError(why(e))
      return false
    } finally {
      setBusy(false)
    }
  }
  return { busy, error, run, say: setError }
}

// Asks once more before something others will notice; [children] say what will happen.
export function Sure({ children, action, busy, onDo, onCancel }) {
  return (
    <div class="theirs" role="group">
      <p>{children}</p>
      <div class="actions">
        <button type="button" disabled={busy} onClick={onDo}>{action}</button>
        <button type="button" class="link" onClick={onCancel}>{t('cancel')}</button>
      </div>
    </div>
  )
}

export const Wrong = ({ children }) => children && <p class="warn small" role="alert">{children}</p>
