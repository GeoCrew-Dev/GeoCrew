import { useEffect, useState } from 'preact/hooks'
import { t } from './i18n.js'
import { partsOf } from './licenses.js'
import { useModal } from './modal.js'

// The console's own license, and those of what it is made of: the same notices as /licenses.txt, one to unfold each.
export function Licenses({ onClose }) {
  const box = useModal()
  const [parts, setParts] = useState(null)
  const [error, setError] = useState(false)
  useEffect(() => {
    fetch('/licenses.txt').then((r) => (r.ok ? r.text() : Promise.reject(r.status))).then((text) => setParts(partsOf(text)), () => setError(true))
  }, [])
  return (
    <div class="licenses-page" ref={box} role="dialog" aria-modal="true" aria-labelledby="licenses-title" onKeyDown={(e) => e.key === 'Escape' && onClose()}>
      <div class="card-head">
        <h1 id="licenses-title" tabIndex={-1}>{t('licenses')}</h1>
        <button class="link" onClick={onClose}>{t('close')}</button>
      </div>
      <p>{t('ownLicense')}</p>
      {error && <p class="warn" role="alert">{t('licensesNotHere')}</p>}
      {!parts && !error && <p class="muted">{t('loading')}</p>}
      {parts && <p>{t('madeWith', { n: parts.length })}</p>}
      {parts?.map((p) => (
        <details key={p.title}>
          <summary>{p.title}</summary>
          <pre tabIndex={0}>{p.text}</pre>
        </details>
      ))}
      <p><a href="/licenses.txt" target="_blank" rel="noreferrer">{t('licensesAll')}</a></p>
    </div>
  )
}

// A button that opens it, for the sign-in page and the foot of the layers.
export function LicensesButton() {
  const [open, setOpen] = useState(false)
  return (
    <>
      <button class="link licenses" onClick={() => setOpen(true)}>{t('licenses')}</button>
      {open && <Licenses onClose={() => setOpen(false)} />}
    </>
  )
}
