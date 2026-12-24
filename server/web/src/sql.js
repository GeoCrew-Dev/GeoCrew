// The conditions of a layer's rules (ADR 0006, 0007): one SQLite expression over the layer's fields, worked out here as
// SQLite works it out on the phone. Integers are BigInt, reals are numbers, texts are strings, nothing is null; the
// affinities that decide how a column compares with a literal are followed too. test/sql.test.js runs the cases that
// protocol/testdata/styles/rules.json shares, whose answers are SQLite's own.

// Why a condition cannot be used: 'field' when it names one the layer has not (the phone skips it as well), 'web' when it
// uses something only the phone can work out, 'broken' when it is no expression.
export class SqlError extends Error {
  constructor(why, what) {
    super(`${why}: ${what}`)
    this.why = why
    this.what = what
  }
}

const TOKEN = /\s+|--[^\n]*|('(?:[^']|'')*')|("(?:[^"]|"")*"|`(?:[^`]|``)*`|\[[^\]]*\])|(0[xX][0-9a-fA-F]+|(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?)|([A-Za-z_\u0080-\uffff][\w$\u0080-\uffff]*)|(\|\||<<|>>|<=|>=|<>|!=|==|[-+*/%&|~<>=(),.])/gy

function tokens(sql) {
  const out = []
  TOKEN.lastIndex = 0
  while (TOKEN.lastIndex < sql.length) {
    const from = TOKEN.lastIndex
    const m = TOKEN.exec(sql)
    if (!m) throw new SqlError('broken', sql.slice(from, from + 20))
    if (m[1] !== undefined) out.push({ t: 'text', v: m[1].slice(1, -1).replaceAll("''", "'") })
    else if (m[2] !== undefined) {
      const q = m[2][0]
      out.push({ t: 'name', v: q === '[' ? m[2].slice(1, -1) : m[2].slice(1, -1).replaceAll(q + q, q) })
    } else if (m[3] !== undefined) out.push({ t: 'number', v: m[3] })
    else if (m[4] !== undefined) out.push({ t: 'word', v: m[4] })
    else if (m[5] !== undefined) out.push({ t: 'op', v: m[5] })
  }
  return out
}

const LEAST = -(2n ** 63n)
const MOST = 2n ** 63n - 1n
const fit = (i) => (i < LEAST || i > MOST ? Number(i) : i)

function numberOf(text) {
  if (/^0x/i.test(text)) return BigInt.asIntN(64, BigInt(text))
  return /^\d+$/.test(text) ? fit(BigInt(text)) : Number(text)
}

// A number as SQLite writes it: 15 digits, a real always with a point.
export function textOf(v) {
  if (v === null || typeof v === 'string') return v
  if (typeof v === 'bigint') return v.toString()
  if (!Number.isFinite(v)) return v > 0 ? 'Inf' : '-Inf'
  if (v === 0) return '0.0'
  const [digits, exp] = Math.abs(v).toExponential(14).split('e')
  const e = Number(exp)
  const plain = digits.replace('.', '').replace(/0+$/, '') || '0'
  const sign = v < 0 ? '-' : ''
  if (e < -4 || e >= 15) return `${sign}${plain[0]}.${plain.slice(1) || '0'}e${e < 0 ? '-' : '+'}${String(Math.abs(e)).padStart(2, '0')}`
  if (e < 0) return `${sign}0.${'0'.repeat(-e - 1)}${plain}`
  const whole = plain.slice(0, e + 1).padEnd(e + 1, '0')
  return `${sign}${whole}.${plain.slice(e + 1) || '0'}`
}

const NUMERIC = /^[ \t\n\v\f\r]*([+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?)[ \t\n\v\f\r]*$/
const LEADING = /^[ \t\n\v\f\r]*([+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?)/
const parsed = (s) => (/^[+-]?\d+$/.test(s) ? fit(BigInt(s.replace('+', ''))) : Number(s))

// What a text column's or a number column's side makes of the other side of a comparison.
function toNumeric(v) {
  const m = typeof v === 'string' && NUMERIC.exec(v)
  return m ? parsed(m[1]) : v
}

// [v] in arithmetic: the number a text begins with, or 0.
function amount(v) {
  if (typeof v !== 'string') return v
  const m = LEADING.exec(v)
  return m ? parsed(m[1]) : 0n
}

function toInteger(v) {
  if (v === null || typeof v === 'bigint') return v
  if (typeof v === 'string') return BigInt.asIntN(64, BigInt(/^[ \t\n\v\f\r]*([+-]?\d+)/.exec(v)?.[1].replace('+', '') ?? 0))
  if (Number.isNaN(v)) return 0n
  return v <= -(2 ** 63) ? LEAST : v >= 2 ** 63 ? MOST : BigInt(Math.trunc(v))
}

function toReal(v) {
  return v === null ? null : Number(amount(v))
}

const isTrue = (v) => (v === null ? null : Number(amount(v)) !== 0)
const bool = (b) => (b === null ? null : b ? 1n : 0n)

const upper = (s) => s.replace(/[a-z]/g, (c) => c.toUpperCase())
const lower = (s) => s.replace(/[A-Z]/g, (c) => c.toLowerCase())

// -1, 0 or 1; numbers come before texts, texts go by their characters' codes.
function order(a, b, nocase) {
  if (typeof a !== 'string') return typeof b === 'string' ? -1 : a < b ? -1 : a > b ? 1 : 0
  if (typeof b !== 'string') return 1
  const [x, y] = nocase ? [lower(a), lower(b)] : [a, b]
  if (x === y) return 0
  const p = [...x]
  const q = [...y]
  for (let i = 0; i < Math.min(p.length, q.length); i++) if (p[i] !== q[i]) return p[i].codePointAt(0) < q[i].codePointAt(0) ? -1 : 1
  return p.length < q.length ? -1 : 1
}

// Compares two nodes, each bent to the other's affinity as SQLite does ("Type Conversions Prior To Comparison").
function comparing(a, b) {
  const number = (n) => n.affinity === 'number'
  const nocase = (a.nocase ?? b.nocase) === true
  let left = (v) => v
  let right = (v) => v
  if (number(a) && !number(b)) right = toNumeric
  else if (number(b) && !number(a)) left = toNumeric
  else if (a.affinity === 'text' && !b.affinity) right = textOf
  else if (b.affinity === 'text' && !a.affinity) left = textOf
  return (row) => {
    const x = a.get(row)
    const y = b.get(row)
    return x === null || y === null ? null : order(left(x), right(y), nocase)
  }
}

function likeTest(pattern, escape) {
  let out = ''
  const chars = [...pattern]
  for (let i = 0; i < chars.length; i++) {
    const c = chars[i]
    if (c === escape) {
      if (++i >= chars.length) return () => false
      out += quoted(chars[i])
    } else if (c === '%') out += '.*'
    else if (c === '_') out += '.'
    else out += quoted(c)
  }
  const re = new RegExp(`^${out}$`, 'su')
  return (s) => re.test(s)
}

// One character of a pattern: ASCII letters in either case, everything else as it is.
const quoted = (c) => (/[a-z]/i.test(c) && c.length === 1 && c < '\x80' ? `[${c.toLowerCase()}${c.toUpperCase()}]` : c.replace(/[\\^$.*+?()[\]{}|/-]/, '\\$&'))

function globTest(pattern) {
  const out = pattern.replace(/\[(\^?)(\]?[^\]]*)\]|[\s\S]/gu, (c, not, set) => {
    if (set !== undefined) return `[${not ? '^' : ''}${set.replace(/[\\\][^]/g, '\\$&')}]`
    return c === '*' ? '.*' : c === '?' ? '.' : c.replace(/[\\^$.*+?()[\]{}|/-]/, '\\$&')
  })
  const re = new RegExp(`^${out}$`, 'su')
  return (s) => re.test(s)
}

// A function of values that gives nothing when any of them is nothing.
const strict = (f) => (...v) => (v.includes(null) ? null : f(...v))
const strip = (from, to) => strict((s, set = ' ') => {
  const chars = [...textOf(s)]
  const off = new Set(textOf(set))
  let a = 0
  let b = chars.length
  if (from) while (a < b && off.has(chars[a])) a++
  if (to) while (b > a && off.has(chars[b - 1])) b--
  return chars.slice(a, b).join('')
})

function substr(s, from, length) {
  const chars = [...textOf(s)]
  let start = Number(toInteger(from))
  let n = length === undefined ? Infinity : Number(toInteger(length))
  if (start < 0) {
    start += chars.length
    if (start < 0) {
      if (n >= 0) n = Math.max(0, n + start)
      start = 0
    }
  } else if (start > 0) start--
  else if (n > 0) n--
  if (n < 0) return chars.slice(Math.max(0, start + n), start).join('')
  return chars.slice(start, start + n).join('')
}

function round(x, digits = 0n) {
  const n = Math.min(30, Math.max(0, Number(toInteger(digits))))
  const v = toReal(x)
  return Math.abs(v) >= 2 ** 52 ? v : Number((Math.sign(v) * Math.round(Number(`${Math.abs(v)}e${n}`))) / 10 ** n)
}

// [fewest, most arguments, what it gives]
const FUNCTIONS = {
  trim: [1, 2, strip(true, true)],
  ltrim: [1, 2, strip(true, false)],
  rtrim: [1, 2, strip(false, true)],
  lower: [1, 1, strict((s) => lower(textOf(s)))],
  upper: [1, 1, strict((s) => upper(textOf(s)))],
  length: [1, 1, strict((s) => BigInt([...textOf(s)].length))],
  substr: [2, 3, strict(substr)],
  substring: [2, 3, strict(substr)],
  instr: [2, 2, strict((s, part) => BigInt([...textOf(s).slice(0, Math.max(0, textOf(s).indexOf(textOf(part))))].length + (textOf(s).includes(textOf(part)) ? 1 : 0)))],
  replace: [3, 3, strict((s, a, b) => (textOf(a) === '' ? textOf(s) : textOf(s).replaceAll(textOf(a), () => textOf(b))))],
  abs: [1, 1, strict((v) => (typeof v === 'bigint' ? (v < 0n ? -v : v) : Math.abs(toReal(v))))],
  round: [1, 2, strict(round)],
  coalesce: [2, 100, (...v) => v.find((x) => x !== null) ?? null],
  ifnull: [2, 2, (a, b) => (a === null ? b : a)],
  nullif: [2, 2, (a, b) => (a !== null && b !== null && order(a, b) === 0 ? null : a)],
  typeof: [1, 1, (v) => (v === null ? 'null' : typeof v === 'bigint' ? 'integer' : typeof v === 'number' ? 'real' : 'text')],
  min: [2, 100, strict((...v) => v.reduce((a, b) => (order(b, a) < 0 ? b : a)))],
  max: [2, 100, strict((...v) => v.reduce((a, b) => (order(b, a) > 0 ? b : a)))],
}

// How a column of each type (protocol v1 7.2) holds a value, and how it compares.
const COLUMNS = {
  integer: ['number', (v) => (Number.isSafeInteger(v) ? BigInt(v) : v)],
  real: ['number', (v) => v],
  boolean: ['number', (v) => (v === true ? 1n : v === false ? 0n : v)],
  string: ['text', (v) => v],
  date: ['number', (v) => v],
  datetime: ['number', (v) => v],
  json: ['text', (v) => (typeof v === 'string' ? v : JSON.stringify(v))],
}

const ENDS = new Set(['and', 'or', 'then', 'when', 'else', 'end', 'as', 'escape', 'between', 'in', 'is', 'like', 'glob', 'match', 'regexp', 'isnull', 'notnull', 'collate', 'from', 'where', 'on'])

class Parser {
  constructor(sql, fields) {
    this.all = tokens(sql)
    this.at = 0
    this.fields = new Map(fields.map((f) => [f.name.toLowerCase(), f]))
  }

  op(...ops) {
    const k = this.all[this.at]
    return k?.t === 'op' && ops.includes(k.v) ? this.all[this.at++].v : null
  }

  word(...words) {
    const k = this.all[this.at]
    return k?.t === 'word' && words.includes(k.v.toLowerCase()) ? this.all[this.at++].v.toLowerCase() : null
  }

  need(found) {
    if (found === null) throw new SqlError('broken', this.all[this.at]?.v ?? '…')
    return found
  }

  whole() {
    const e = this.or()
    if (this.at < this.all.length) this.need(null)
    return e
  }

  or() {
    let a = this.and()
    while (this.word('or')) {
      const [x, y] = [a, this.and()]
      a = { get: (r) => { const p = isTrue(x.get(r)); if (p) return 1n; const q = isTrue(y.get(r)); return q ? 1n : p === null || q === null ? null : 0n } }
    }
    return a
  }

  and() {
    let a = this.not()
    while (this.word('and')) {
      const [x, y] = [a, this.not()]
      a = { get: (r) => { const p = isTrue(x.get(r)); if (p === false) return 0n; const q = isTrue(y.get(r)); return q === false ? 0n : p === null || q === null ? null : 1n } }
    }
    return a
  }

  not() {
    if (!this.word('not')) return this.equality()
    const e = this.not()
    return { get: (r) => { const v = isTrue(e.get(r)); return v === null ? null : bool(!v) } }
  }

  equality() {
    let a = this.comparison()
    for (;;) {
      const x = a
      const negated = this.all[this.at]?.v?.toLowerCase?.() === 'not' && this.all[this.at].t === 'word'
      let o
      if (!negated && (o = this.op('=', '==', '<>', '!='))) {
        const c = comparing(x, this.comparison())
        const same = o[0] === '='
        a = { get: (r) => { const v = c(r); return v === null ? null : bool((v === 0) === same) } }
      } else if (!negated && this.word('is')) a = this.is(x)
      else if (!negated && this.word('isnull')) a = { get: (r) => bool(x.get(r) === null) }
      else if (!negated && this.word('notnull')) a = { get: (r) => bool(x.get(r) !== null) }
      else {
        const mark = this.at
        if (negated) this.at++
        if (negated && this.word('null')) a = { get: (r) => bool(x.get(r) !== null) }
        else {
          const test = this.membership(x)
          if (!test) {
            this.at = mark
            return a
          }
          a = negated ? { get: (r) => { const v = test(r); return v === null ? null : bool(!v) } } : { get: (r) => bool(test(r)) }
        }
      }
    }
  }

  is(x) {
    const not = !!this.word('not')
    if (this.word('distinct')) {
      this.need(this.word('from'))
      return this.sameAs(x, this.comparison(), !not)
    }
    const k = this.all[this.at]
    if (k?.t === 'word' && /^(true|false)$/i.test(k.v) && !this.fields.has(k.v.toLowerCase())) {
      this.at++
      const wanted = k.v.toLowerCase() === 'true'
      return { get: (r) => bool((isTrue(x.get(r)) === wanted) !== not) }
    }
    return this.sameAs(x, this.comparison(), not)
  }

  // IS: nothing is the same as nothing.
  sameAs(x, y, not) {
    const c = comparing(x, y)
    return { get: (r) => { const v = c(r); return bool((v === null ? x.get(r) === null && y.get(r) === null : v === 0) !== not) } }
  }

  // The tests that NOT can go in front of: true, false or null; null when none follows.
  membership(x) {
    if (this.word('between')) {
      const low = comparing(x, this.equality())
      this.need(this.word('and'))
      const high = comparing(x, this.comparison())
      return (r) => { const p = low(r); const q = high(r); return (p !== null && p < 0) || (q !== null && q > 0) ? false : p === null || q === null ? null : true }
    }
    if (this.word('in')) {
      this.need(this.op('('))
      const list = []
      if (!this.op(')')) {
        do list.push(comparing(x, { ...this.or(), affinity: undefined, nocase: undefined }))
        while (this.op(','))
        this.need(this.op(')'))
      }
      return (r) => { let none = false; for (const c of list) { const v = c(r); if (v === 0) return true; if (v === null) none = true } return none ? null : false }
    }
    const how = this.word('like', 'glob')
    if (how) {
      const pattern = this.comparison()
      const escape = how === 'like' && this.word('escape') ? this.comparison() : null
      let last = null
      return (r) => {
        const s = textOf(x.get(r))
        const p = textOf(pattern.get(r))
        const e = escape && textOf(escape.get(r))
        if (s === null || p === null || (escape && e === null)) return null
        if (last?.p !== p || last.e !== e) last = { p, e, test: how === 'like' ? likeTest(p, e) : globTest(p) }
        return last.test(s)
      }
    }
    if (this.word('match', 'regexp')) throw new SqlError('web', 'REGEXP')
    return null
  }

  comparison() {
    let a = this.bits()
    for (let o; (o = this.op('<', '<=', '>', '>=')); ) {
      const c = comparing(a, this.bits())
      const fits = { '<': (v) => v < 0, '<=': (v) => v <= 0, '>': (v) => v > 0, '>=': (v) => v >= 0 }[o]
      a = { get: (r) => { const v = c(r); return v === null ? null : bool(fits(v)) } }
    }
    return a
  }

  binary(next, ops, work) {
    let a = next()
    for (let o; (o = this.op(...ops)); ) {
      const [x, y, f] = [a, next(), work[o]]
      a = { get: (r) => { const p = x.get(r); const q = y.get(r); return p === null || q === null ? null : f(p, q) } }
    }
    return a
  }

  bits() {
    const shift = (a, n) => (n >= 64n ? 0n : n <= -64n ? (a < 0n ? -1n : 0n) : BigInt.asIntN(64, n >= 0n ? a << n : a >> -n))
    const int = (f) => (a, b) => f(toInteger(a), toInteger(b))
    return this.binary(() => this.sum(), ['&', '|', '<<', '>>'], { '&': int((a, b) => a & b), '|': int((a, b) => a | b), '<<': int(shift), '>>': int((a, n) => shift(a, -n)) })
  }

  sum() {
    return this.binary(() => this.product(), ['+', '-'], { '+': arithmetic((a, b) => a + b), '-': arithmetic((a, b) => a - b) })
  }

  product() {
    return this.binary(() => this.joined(), ['*', '/', '%'], {
      '*': arithmetic((a, b) => a * b),
      '/': arithmetic((a, b) => (Number(b) === 0 ? null : a / b)),
      '%': (a, b) => { const [x, y] = [toInteger(a), toInteger(b)]; if (y === 0n) return null; const v = x % y; return typeof amount(a) === 'number' || typeof amount(b) === 'number' ? Number(v) : v },
    })
  }

  joined() {
    return this.binary(() => this.collated(), ['||'], { '||': (a, b) => textOf(a) + textOf(b) })
  }

  collated() {
    let e = this.unary()
    while (this.word('collate')) {
      const name = this.all[this.at++]?.v?.toLowerCase()
      if (name !== 'nocase' && name !== 'binary') throw new SqlError('web', `COLLATE ${name ?? ''}`)
      e = { ...e, nocase: name === 'nocase' }
    }
    return e
  }

  unary() {
    const o = this.op('-', '+', '~')
    if (!o) return this.primary()
    const e = this.unary()
    if (o === '+') return { get: e.get }
    if (o === '~') return { get: (r) => { const v = toInteger(e.get(r)); return v === null ? null : ~v } }
    return { get: (r) => { const v = amount(e.get(r)); return v === null ? null : typeof v === 'bigint' ? fit(-v) : -v } }
  }

  primary() {
    const k = this.all[this.at++]
    if (!k) this.need(null)
    if (k.t === 'text') return { get: () => k.v }
    if (k.t === 'number') {
      const v = numberOf(k.v)
      return { get: () => v }
    }
    if (k.t === 'name') return this.column(k.v)
    if (k.t === 'op') {
      if (k.v !== '(') {
        this.at--
        this.need(null)
      }
      if (/^select$/i.test(this.all[this.at]?.v)) throw new SqlError('web', 'SELECT')
      const e = this.or()
      this.need(this.op(')'))
      return e
    }
    const word = k.v.toLowerCase()
    if (this.op('(')) return this.call(word)
    if (word === 'null') return { get: () => null }
    if (word === 'case') return this.when()
    if (this.fields.has(word)) return this.column(k.v)
    if (word === 'true' || word === 'false') return { get: () => bool(word === 'true') }
    if (/^current_(date|time|timestamp)$/.test(word) || word === 'exists') throw new SqlError('web', k.v)
    if (ENDS.has(word)) {
      this.at--
      this.need(null)
    }
    return this.column(k.v)
  }

  column(name) {
    // The phone's own number of a row, which the others do not know.
    if (name.toLowerCase() === 'fid' && !this.fields.has('fid')) throw new SqlError('web', 'fid')
    const field = this.fields.get(name.toLowerCase())
    if (!field) throw new SqlError('field', name)
    const [affinity, hold] = COLUMNS[field.type] ?? COLUMNS.string
    return { affinity, get: (row) => { const v = row[field.id]; return v === undefined || v === null ? null : hold(v) } }
  }

  call(name) {
    if (name === 'cast') return this.cast()
    if (name === 'iif' || name === 'if') {
      const [test, yes, no] = this.arguments()
      if (!yes) this.need(null)
      return { get: (r) => (isTrue(test.get(r)) ? yes.get(r) : no ? no.get(r) : null) }
    }
    const f = Object.hasOwn(FUNCTIONS, name) ? FUNCTIONS[name] : null
    if (!f) throw new SqlError('web', `${name}()`)
    const args = this.arguments()
    if (args.length < f[0] || args.length > f[1]) throw new SqlError('broken', `${name}()`)
    return { get: (r) => f[2](...args.map((a) => a.get(r))) }
  }

  arguments() {
    const out = []
    if (this.op(')')) return out
    do out.push(this.or())
    while (this.op(','))
    this.need(this.op(')'))
    return out
  }

  cast() {
    const e = this.or()
    this.need(this.word('as'))
    let type = ''
    while (!this.op(')')) {
      const k = this.all[this.at++]
      if (!k) this.need(null)
      if (k.v === '(') while (this.need(this.all[this.at]?.v ?? null) && this.all[this.at++].v !== ')');
      else type += k.v.toUpperCase()
    }
    if (/INT/.test(type)) return { affinity: 'number', get: (r) => toInteger(e.get(r)) }
    if (/CHAR|CLOB|TEXT/.test(type)) return { affinity: 'text', get: (r) => textOf(e.get(r)) }
    if (type === '' || /BLOB/.test(type)) throw new SqlError('web', `CAST AS ${type}`)
    if (/REAL|FLOA|DOUB/.test(type)) return { affinity: 'number', get: (r) => toReal(e.get(r)) }
    return { affinity: 'number', get: (r) => { const v = amount(e.get(r)); return typeof v === 'number' && Number.isSafeInteger(v) && typeof e.get(r) === 'string' ? BigInt(v) : v } }
  }

  when() {
    const base = this.word('when') ? (this.at--, null) : this.or()
    const arms = []
    while (this.word('when')) {
      const w = this.or()
      this.need(this.word('then'))
      const c = base && comparing(base, w)
      arms.push([base ? (r) => c(r) === 0 : (r) => isTrue(w.get(r)), this.or()])
    }
    if (!arms.length) this.need(null)
    const other = this.word('else') ? this.or() : null
    this.need(this.word('end'))
    return { get: (r) => { for (const [test, then] of arms) if (test(r)) return then.get(r); return other ? other.get(r) : null } }
  }
}

function arithmetic(f) {
  return (a, b) => {
    const [x, y] = [amount(a), amount(b)]
    const v = typeof x === 'bigint' && typeof y === 'bigint' ? f(x, y) : f(Number(x), Number(y))
    return typeof v === 'bigint' ? fit(v) : v === null || Number.isNaN(v) ? null : v
  }
}

// Reads condition [sql] over [fields] ({id, name, type}): gives a test of a row's values by field id, true where the
// condition holds. Throws SqlError for one that cannot be used.
export function condition(sql, fields) {
  if (sql.includes(';')) throw new SqlError('broken', ';')
  const e = new Parser(sql, fields).whole()
  return (values) => isTrue(e.get(values)) === true
}

// Reads expression [sql] as condition does: gives the text it comes to for a row, null for nothing.
export function text(sql, fields) {
  if (sql.includes(';')) throw new SqlError('broken', ';')
  const e = new Parser(sql, fields).whole()
  return (values) => textOf(e.get(values))
}

// What [sql] comes to for a row, as SQLite's own value: for the tests.
export function valueOf(sql, fields, values) {
  return new Parser(sql, fields).whole().get(values)
}
