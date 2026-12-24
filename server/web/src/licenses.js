// The notices that vite.config.js writes, parted: each begins with "name version (license)" over a line of equals signs.
export function partsOf(text) {
  const heads = [...text.matchAll(/^(\S+ \S+ \(.+\))\n={60}\n/gm)]
  return heads.map((m, i) => ({ title: m[1], text: text.slice(m.index + m[0].length, heads[i + 1]?.index).trim() }))
}
