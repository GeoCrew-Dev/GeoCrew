import { useEffect, useMemo, useRef, useState } from 'preact/hooks'
import { Large } from './Chat.jsx'
import { Filter } from './Filter.jsx'
import { useFile } from './files.js'
import { t } from './i18n.js'
import { byDay, photosOf } from './photos.js'
import { among, daysOf, filtering, timeText } from './rows.js'

// So many at a time: a team's month in the field is thousands.
const STEP = 120

// Every photo of the team over the map, the newest first, by layer, by who took it and by day. A click goes to where it
// was taken. [version] changes when anything comes in; [nameOf] says in a few words what a photo hangs on.
export function Photos({ ws, team, version, layers, names, nameOf, onGo, onClose }) {
  const [layer, setLayer] = useState('')
  const [choice, setChoice] = useState({ people: [], days: null })
  const [upTo, setUpTo] = useState(STEP)
  const [large, setLarge] = useState(null)
  const all = useMemo(() => photosOf(team, layers.map((l) => l.id)), [team, version])
  const takers = useMemo(() => [...new Set(all.map((p) => p.owner))].sort((x, y) => (names[x] ?? '\uffff').localeCompare(names[y] ?? '\uffff')), [all, names])
  const filter = { people: choice.people, ...daysOf(choice.days) }
  const found = among(layer ? all.filter((p) => p.layer === layer) : all, filter)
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
        <Filter choice={choice} active={takers} names={names} onChange={narrow(setChoice)} />
      </div>
      {found.length === 0 && <p class="muted">{t(all.length && (layer || filtering(filter)) ? 'noPhotosHere' : 'noPhotos')}</p>}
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

// One photo, read only once it is nearly in sight.
function Tile({ ws, photo, where, who, onGo, onLarge }) {
  const box = useRef(null)
  const [near, setNear] = useState(false)
  useEffect(() => {
    const eye = new IntersectionObserver((seen) => seen.some((x) => x.isIntersecting) && setNear(true), { rootMargin: '300px' })
    eye.observe(box.current)
    return () => eye.disconnect()
  }, [])
  const { url, error } = useFile(ws, near ? photo.thumb || photo.sha256 : null, photo.thumb ? 'image/jpeg' : photo.type)
  const said = [where, who, timeText(photo.made)].filter(Boolean).join(t('comma'))
  return (
    <li ref={box}>
      <button class="tile" onClick={onGo} aria-label={t('photoToMap', { what: said })} title={t('photoToMap', { what: said })}>
        {url ? <img src={url} alt="" /> : <span class="muted small">{error ? t('photoNotHere') : t('loading')}</span>}
      </button>
      <div class="small">
        <span class="name" title={where}>{where}</span>
        <span class="muted">{who} · {timeText(photo.made).slice(11)}</span>
        <button class="link" onClick={onLarge} aria-label={`${t('enlarge')}${t('comma')}${said}`}>{t('enlarge')}</button>
      </div>
    </li>
  )
}
