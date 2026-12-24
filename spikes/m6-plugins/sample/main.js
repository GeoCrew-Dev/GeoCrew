// A plugin sets tools[name] to what does the work; geocrew.call(what, args) asks the app, and always answers later.
tools.check_attitudes = async ({ layer, dip = '倾角', direction = '倾向' }) => {
  const wrong = []
  let checked = 0
  for (let after = null; ;) {
    const page = await geocrew.call('features.read', { layer, after, limit: 500 })
    for (const f of page.features) {
      checked++
      const [d, a] = [f.values[dip], f.values[direction]]
      const why = []
      if ((d == null) !== (a == null)) why.push(d == null ? '没填倾角' : '没填倾向')
      if (d != null && !(d >= 0 && d <= 90)) why.push(`倾角 ${d}`)
      if (a != null && !(a >= 0 && a <= 360)) why.push(`倾向 ${a}`)
      if (why.length) wrong.push({ id: f.id, why: why.join('，') })
    }
    after = page.next
    if (!after) return { checked, wrong }
  }
}
