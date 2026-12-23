import type { Point, Rect } from './mapCamera'

// Which pins show their name, and which shrink to a dot. A name that covers another pin, or runs
// under the panel, is worse than none: the list says it too. Pure, so that the live map, the
// placeholder and the apps draw the same.

/** From this width of the window on there is room for names at all. */
export const NAMES_FROM_PX = 1000
/** A longer name ends in "…". */
export const NAME_MAX_PX = 210

/** More important ones get their place first. */
export type PinRank = 'open' | 'picked' | 'other' | 'closed'
const ORDER: Record<PinRank, number> = { open: 0, picked: 1, other: 2, closed: 3 }

export interface PinToPlace {
  id: string
  /** Where its foot stands, in px of the map. */
  at: Point
  rank: PinRank
  /** Width of its name as drawn, in px. */
  nameWidth: number
}

export interface PlacedPin {
  /** A small dot that still opens its row. */
  dot: boolean
  /** Null = only its number. Else how far the box is shifted sideways, so that it fits. */
  nameShift: number | null
}

/** The box with the number stands on a 12 px stem and is 30 px high (see `.ody-pin`). */
const HEAD = { half: 15, top: 42, bottom: 12 }
/** Number, gap and padding beside the name. */
const NAME_EXTRA = 42
const EDGE = 6

const box = (at: Point, half: number, pad: number, shift = 0): Rect => ({
  left: at.x + shift - half - pad, right: at.x + shift + half + pad, top: at.y - HEAD.top - pad, bottom: at.y - HEAD.bottom + pad,
})
const touches = (a: Rect, b: Rect) => a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top

/**
 * `free` is the part of the map nothing lies over, `you` the person's own mark, which no pin may
 * cover either.
 */
export function placePins(pins: readonly PinToPlace[], free: Rect, options: { names: boolean; you?: Point | null }): Record<string, PlacedPin> {
  const byRank = pins.map((pin, i) => ({ pin, i })).sort((a, b) => ORDER[a.pin.rank] - ORDER[b.pin.rank] || a.i - b.i).map((entry) => entry.pin)
  const placed: Record<string, PlacedPin> = {}
  const { you } = options

  // A pin that would hide a more important one shrinks, so that no number is ever covered. Those
  // that are open or picked never do.
  const heads: Rect[] = you ? [{ left: you.x - 9, right: you.x + 9, top: you.y - 9, bottom: you.y + 9 }] : []
  for (const pin of byRank) {
    const head = box(pin.at, HEAD.half - 2, 0)
    const dot = ORDER[pin.rank] > ORDER.picked && heads.some((other) => touches(head, other))
    if (!dot) heads.push(head)
    placed[pin.id] = { dot, nameShift: null }
  }
  if (!options.names) return placed

  const taken = new Map<string, Rect>(pins.map((pin) => [
    pin.id,
    placed[pin.id]!.dot ? { left: pin.at.x - 7, right: pin.at.x + 7, top: pin.at.y - 7, bottom: pin.at.y + 7 } : box(pin.at, HEAD.half, 2),
  ]))
  // With its label under it.
  if (you) taken.set('', { left: you.x - 22, right: you.x + 22, top: you.y - 8, bottom: you.y + 32 })

  for (const pin of byRank) {
    const place = placed[pin.id]!
    if (place.dot) continue
    const half = (Math.min(NAME_MAX_PX, pin.nameWidth) + NAME_EXTRA) / 2
    // Over its stem, or out to one side as far as the stem still meets it.
    const reach = half - HEAD.half
    for (const shift of [0, reach, -reach]) {
      const spot = box(pin.at, half, 3, shift)
      if (spot.left <= free.left + EDGE || spot.right >= free.right - EDGE) continue
      if ([...taken].some(([id, other]) => id !== pin.id && touches(spot, other))) continue
      place.nameShift = shift
      taken.set(pin.id, spot)
      break
    }
  }
  return placed
}
