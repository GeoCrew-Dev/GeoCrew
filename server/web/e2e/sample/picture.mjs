// Made-up outcrop photos as PNG, without a drawing library: sky over tilted beds, a different one for each [seed].
import { deflateSync } from 'node:zlib'

const CRC = Array.from({ length: 256 }, (_, n) => {
  let c = n
  for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1
  return c >>> 0
})

function chunk(type, data) {
  const body = Buffer.concat([Buffer.from(type, 'latin1'), data])
  let crc = 0xffffffff
  for (const b of body) crc = CRC[(crc ^ b) & 0xff] ^ (crc >>> 8)
  const out = Buffer.alloc(body.length + 8)
  out.writeUInt32BE(data.length, 0)
  body.copy(out, 4)
  out.writeUInt32BE((crc ^ 0xffffffff) >>> 0, body.length + 4)
  return out
}

const BEDS = [
  [196, 164, 120], [150, 118, 88], [214, 190, 150], [122, 104, 92], [172, 140, 112], [98, 92, 88],
]

export function outcrop(seed, width = 640, height = 480) {
  const raw = Buffer.alloc((width * 3 + 1) * height)
  const tilt = ((seed % 7) - 3) * 0.12
  for (let y = 0; y < height; y++) {
    const row = y * (width * 3 + 1)
    for (let x = 0; x < width; x++) {
      const top = height * (0.28 + 0.06 * Math.sin(x / 90 + seed) + 0.02 * Math.sin(x / 17 + seed * 2))
      let c
      if (y < top) c = [150 + (y / top) * 60, 190 + (y / top) * 30, 230]
      else {
        const bed = Math.floor((y + x * tilt + 8 * Math.sin(x / 40 + seed)) / (22 + (seed % 5) * 4))
        const grain = ((x * 7919 + y * 104729 + seed * 31) % 23) - 11
        c = BEDS[(((bed + seed) % BEDS.length) + BEDS.length) % BEDS.length].map((v) => v + grain)
      }
      for (let i = 0; i < 3; i++) raw[row + 1 + x * 3 + i] = Math.max(0, Math.min(255, c[i]))
    }
  }
  const head = Buffer.alloc(13)
  head.writeUInt32BE(width, 0)
  head.writeUInt32BE(height, 4)
  head[8] = 8
  head[9] = 2
  return Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', head), chunk('IDAT', deflateSync(raw)), chunk('IEND', Buffer.alloc(0))])
}
