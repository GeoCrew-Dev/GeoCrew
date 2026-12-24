import { useLayoutEffect, useRef } from 'preact/hooks'

const REACH = 'a[href], button:not(:disabled), input:not(:disabled), select:not(:disabled), textarea:not(:disabled), [tabindex]:not([tabindex="-1"])'

// What lies over the page now, the last one on top: only that one minds the keyboard.
const open = []

// For what lies over the whole page: the keyboard goes into it, stays in it going round with Tab, and goes back to where
// it was when it closes. Returns the ref for its
// outermost element. What has a tabindex of -1 in it is read out first, else its first button gets the focus.
export function useModal() {
  const box = useRef(null)
  useLayoutEffect(() => {
    const el = box.current
    const before = document.activeElement
    const inside = () => [...el.querySelectorAll(REACH)].filter((x) => x.getClientRects().length)
    open.push(el)
    ;(el.querySelector('[tabindex="-1"]') ?? inside()[0])?.focus()
    const round = (e) => {
      if (e.key !== 'Tab' || open.at(-1) !== el) return
      const all = inside()
      const now = document.activeElement
      if (all.includes(now) && now !== (e.shiftKey ? all[0] : all.at(-1))) return
      e.preventDefault()
      ;(e.shiftKey ? all.at(-1) : all[0])?.focus()
    }
    document.addEventListener('keydown', round)
    return () => {
      document.removeEventListener('keydown', round)
      open.splice(open.indexOf(el), 1)
      if (before?.isConnected) before.focus()
    }
  }, [])
  return box
}
