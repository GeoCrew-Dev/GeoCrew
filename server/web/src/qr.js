import qrcode from 'qrcode-generator'

// The QR code as SVG; the library builds it from the text alone, nothing of the page goes in.
export function qrSvg(text) {
  const q = qrcode(0, 'M')
  q.addData(text)
  q.make()
  return q.createSvgTag({ cellSize: 6, margin: 2, scalable: true })
}
