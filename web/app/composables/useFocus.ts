import { nextTick, onBeforeUnmount, onMounted } from 'vue'

// Where the keyboard and a screen reader are, after something on the page has changed. Three rules
// (spec, section 6): a new step puts them on its heading, something that opens puts them on it, and
// something that closes puts them back on the button that opened it.

/** Where the last press was. Safari gives a pressed button no focus, so `activeElement` cannot tell. */
let pressed: HTMLElement | null = null

/** Once per page (AppFrame): remembers which button was pressed last. */
export function usePressed() {
  const remember = (event: Event) => {
    pressed = (event.target as Element | null)?.closest?.<HTMLElement>('button, a, summary') ?? null
  }
  onMounted(() => document.addEventListener('click', remember, true))
  onBeforeUnmount(() => {
    document.removeEventListener('click', remember, true)
    pressed = null
  })
}

/** The button that has just opened something. */
export function openerNow(): HTMLElement | null {
  const focused = document.activeElement
  if (focused instanceof HTMLElement && focused !== document.body && focused.matches('button, a, summary')) return focused
  return pressed
}

/** Moves the focus without moving the page. False = it cannot be there (gone, hidden, under a sheet). */
export function focusOn(el: HTMLElement | null | undefined): boolean {
  if (!el?.isConnected || el.closest('[inert]')) return false
  el.focus({ preventScroll: true })
  return document.activeElement === el
}

/**
 * Focus on the first of these that is there, once what has changed is drawn. Selectors are looked up
 * then, inside `root`.
 */
export async function focusFirst(root: () => HTMLElement | null, ...wanted: (HTMLElement | string | null | undefined)[]): Promise<void> {
  await nextTick()
  for (const one of wanted) {
    if (focusOn(typeof one === 'string' ? root()?.querySelector<HTMLElement>(one) : one)) return
  }
}

/** The box that moves when `part` is scrolled: in a very low window all of the column scrolls instead of the panel in it. */
export function scrollBox(part: HTMLElement | null | undefined): HTMLElement | null {
  return (part && window.getComputedStyle(part).overflowY === 'visible' ? part.closest<HTMLElement>('.ody-column') : part) ?? null
}

/**
 * Brings all of it into view inside the part that scrolls, or its beginning when it is higher than that.
 * `spare`: so much is to stay free under it.
 */
export function reveal(el: HTMLElement | null, smooth = true, spare = 10): void {
  const box = scrollBox(el?.closest<HTMLElement>('[data-scroll]'))
  if (!el || !box) return
  const row = el.getBoundingClientRect()
  const view = box.getBoundingClientRect()
  const above = row.top - view.top - 10
  const below = row.bottom - view.bottom + spare
  if (above >= 0 && below <= 0) return
  const by = above < 0 ? above : Math.min(above, below)
  const still = !smooth || window.matchMedia?.('(prefers-reduced-motion: reduce)').matches
  box.scrollBy?.({ top: by, behavior: still ? 'auto' : 'smooth' })
}
