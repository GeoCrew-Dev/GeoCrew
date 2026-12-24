import { useEffect, useMemo, useRef, useState } from 'preact/hooks'
import { Large } from './Chat.jsx'
import { Filter } from './Filter.jsx'
import { useFile } from './files.js'
import { t } from './i18n.js'
import { byDay, photosOf } from './photos.js'
import { playTime, sizeText } from './chat.js'
import { among, daysOf, filtering, timeText } from './rows.js'

// So many at a time: a team's month in the field is thousands.
const STEP = 120

// Every photo, film and recording of the team over the map, the newest first, by what it is, by layer, by who took it and by day. A click goes to where it
// was taken. [version] changes when anything comes in; [nameOf] says in a few words what a photo hangs on.
export function Photos({ ws, team, version, layers, names, nameOf, onGo, onClose }) {
  const [layer, setLayer] = useState('')
  const [kind, setKind] = useState('')
  const [choice, setChoice] = useState({ people: [], days: null })
  const [upTo, setUpTo] = useState(STEP)
  const [large, setLarge] = useState(null)
  const all = useMemo(() => photosOf(team, layers.map((l) => l.id)), [team, version])
  const takers = useMemo(() => [...new Set(all.map((p) => p.owner))].sort((x, y) => (names[x] ?? '\uffff').localeCompare(names[y] ?? '\uffff')), [all, names])
  const filter = { people: choice.people, ...daysOf(choice.days) }
  const kinds = ['photo', 'video', 'sound'].filter((k) => all.some((p) => p.kind === k))
  const found = among(all.filter((p) => (!layer || p.layer === layer) && (!kind || p.kind === kind)), filter)
  const narrow = (set) => (value) => {
    setUpTo(STEP)
    set(value)
  }
  const withPhotos = new Set(all.map((p) => p.layer))
  return (
    <section class="stats wall" aria-label={t('photoWall')}>
      <div class="card-head">
        <strong>{t('photoWall')}</strong>
        <span class="muted" role="status">{found.length === all.length ? t('photosAll', { n: all.length }) : t('photosSome', { n: found.length, total: all.length })}</span>
        <button class="link" onClick={onClose}>{t('close')}</button>
      </div>
      <div class="stats-ask">
        <select aria-label={t('photoLayer')} value={layer} onChange={(e) => narrow(setLayer)(e.currentTarget.value)}>
          <option value="">{t('allLayers')}</option>
          {layers.filter((l) => withPhotos.has(l.id)).map((l) => <option key={l.id} value={l.id}>{l.name || t('unnamed')}</option>)}
        </select>
        {kinds.length > 1 && (
          <div class="chips" role="group" aria-label={t('photoKind')}>
            {['', ...kinds].map((k) => <button key={k} class={`chip${kind === k ? ' on' : ''}`} aria-pressed={kind === k} onClick={() => narrow(setKind)(k)}>{t(k ? KIND_NAMES[k] : 'allKinds')}</button>)}
          </div>
        )}
        <Filter choice={choice} active={takers} names={names} onChange={narrow(setChoice)} />
      </div>
      {found.length === 0 && <p class="muted">{t(all.length && (layer || kind || filtering(filter)) ? 'noPhotosHere' : 'noPhotos')}</p>}
      {byDay(found.slice(0, upTo)).map(({ day, photos }) => (
        <section key={day} aria-label={day || t('noDate')}>
          <h2>{day || t('noDate')}</h2>
          <ul class="tiles-of-photos">
            {photos.map((p) => (
              <Tile key={p.id} ws={ws} photo={p} where={nameOf(p)} who={names[p.owner] ?? t('leftTeam')} onGo={() => onGo(p)} onLarge={() => setLarge(p)} />
            ))}
          </ul>
        </section>
      ))}
      {found.length > upTo && <button onClick={() => setUpTo(upTo + STEP)}>{t('morePhotos', { n: found.length - upTo })}</button>}
      {large && <Large ws={ws} file={large} onClose={() => setLarge(null)} />}
    </section>
  )
}

const KIND_NAMES = { photo: 'photo', video: 'video', sound: 'recording' }

// One of them, its likeness read only once it is nearly in sight; a film and a recording only when they are asked for.
function Tile({ ws, photo, where, who, onGo, onLarge }) {
  const box = useRef(null)
  const [near, setNear] = useState(false)
  useEffect(() => {
    const eye = new IntersectionObserver((seen) => seen.some((x) => x.isIntersecting) && setNear(true), { rootMargin: '300px' })
    eye.observe(box.current)
    return () => eye.disconnect()
  }, [])
  const { kind, thumb } = photo
  const { url, error } = useFile(ws, near ? thumb || (kind === 'photo' ? photo.sha256 : null) : null, thumb ? 'image/jpeg' : photo.type)
  const plain = kind === 'photo' ? null : `${t(KIND_NAMES[kind])}${photo.duration_ms ? ` ${playTime(photo.duration_ms)}` : ''} · ${sizeText(photo.size)}`
  const said = [plain && t(KIND_NAMES[kind]), where, who, timeText(photo.made)].filter(Boolean).join(t('comma'))
  return (
    <li ref={box}>
      <button class="tile" onClick={onGo} aria-label={t('photoToMap', { what: said })} title={t('photoToMap', { what: said })}>
        {url ? <img src={url} alt="" /> : <span class="muted small">{plain && (error || !thumb) ? <Medium kind={kind} /> : error ? t('photoNotHere') : t('loading')}</span>}
        {plain && <span class="is">{plain}</span>}
      </button>
      <div class="small">
        <span class="name" title={where}>{where}</span>
        <span class="muted">{who} · {timeText(photo.made).slice(11)}</span>
        <button class="link" onClick={onLarge} aria-label={`${t(plain ? 'play' : 'enlarge')}${t('comma')}${said}`}>{t(plain ? 'play' : 'enlarge')}</button>
      </div>
    </li>
  )
}

// Stands for a film without a likeness, or a recording.
const Medium = ({ kind }) => (
  <svg viewBox="0 0 24 24" width="40" height="40" aria-hidden="true" fill="currentColor">
    <path d={kind === 'video' ? 'M4 6h11a1.5 1.5 0 0 1 1.5 1.5v2.3L21 7v10l-4.5-2.8v2.3A1.5 1.5 0 0 1 15 18H4a1.5 1.5 0 0 1-1.5-1.5v-9A1.5 1.5 0 0 1 4 6z' : 'M12 3a3 3 0 0 0-3 3v6a3 3 0 0 0 6 0V6a3 3 0 0 0-3-3zM6 11a6 6 0 0 0 5 5.9V20H8v1.5h8V20h-3v-3.1A6 6 0 0 0 18 11h-1.5a4.5 4.5 0 0 1-9 0z'} />
  </svg>
)
