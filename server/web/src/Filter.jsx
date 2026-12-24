import { t } from './i18n.js'

const DAYS = ['today', 'yesterday', 'week']

// Who collected it and when, for the map and the tables alike. [choice] is { people: ids, days: 'today', 'yesterday',
// 'week', { first, last } or null }; [active] are the members with anything collected, [names] everyone's.
export function Filter({ choice, active, names, onChange }) {
  const { people = [], days = null } = choice
  const own = days !== null && typeof days === 'object'
  const chip = (on, text, press) => (
    <button class={on ? 'chip on' : 'chip'} aria-pressed={on} onClick={press}>{text}</button>
  )
  return (
    <div class="filter">
      <div class="chips" role="group" aria-label={t('byPerson')}>
        {active.map((id) => (
          <span key={id}>{chip(people.includes(id), names[id] ?? t('leftTeam'), () => onChange({ ...choice, people: people.includes(id) ? people.filter((x) => x !== id) : [...people, id] }))}</span>
        ))}
      </div>
      <div class="chips" role="group" aria-label={t('byTime')}>
        {DAYS.map((d) => <span key={d}>{chip(days === d, t(d), () => onChange({ ...choice, days: days === d ? null : d }))}</span>)}
        {chip(own, t('ownDays'), () => onChange({ ...choice, days: own ? null : { first: '', last: '' } }))}
      </div>
      {own && (
        <div class="pair">
          <input type="date" aria-label={t('firstDay')} value={days.first} max={days.last || undefined} onInput={(e) => onChange({ ...choice, days: { ...days, first: e.currentTarget.value } })} />
          –
          <input type="date" aria-label={t('lastDay')} value={days.last} min={days.first || undefined} onInput={(e) => onChange({ ...choice, days: { ...days, last: e.currentTarget.value } })} />
        </div>
      )}
    </div>
  )
}
