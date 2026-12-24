import type { MapScene } from '~/lib/mapScene'
import { freeRect, type Padding, type Point, type Size } from '~/lib/mapCamera'
import { NAME_MAX_PX, NAMES_FROM_PX, placePins, type PlacedPin } from '~/lib/pinLabels'

const FONT = '500 12.5px Inter, system-ui, sans-serif'
const widths = new Map<string, number>()
let ruler: CanvasRenderingContext2D | null | undefined

/** How wide a name is on its pin (`.ody-pin-name`), in px. */
export function nameWidth(name: string): number {
  const known = widths.get(name)
  if (known !== undefined) return known
  ruler ??= document.createElement('canvas').getContext('2d')
  if (ruler) ruler.font = FONT
  // Without a canvas: about what a letter takes.
  const width = Math.min(NAME_MAX_PX, Math.ceil(ruler ? ruler.measureText(name).width : name.length * 6.6))
  // Measured with the letters of another font while ours is on its way: good for now, not to be kept.
  if (document.fonts?.check(FONT, name) ?? true) widths.set(name, width)
  return width
}

/**
 * Which pins of a scene show a name and which are dots, for a map that knows where a place is on
 * screen. The live map and the placeholder both ask here, so they draw the same.
 */
export function layoutPins(scene: MapScene, toPixel: (index: number) => Point | null, mark: Point | null, size: Size, free: Padding): Record<string, PlacedPin> {
  return placePins(
    scene.pins.flatMap((pin, index) => {
      const at = toPixel(index)
      return at ? [{ id: pin.id, at, rank: pin.rank, nameWidth: nameWidth(pin.name) }] : []
    }),
    freeRect(size, free),
    { names: size.width >= NAMES_FROM_PX, you: mark },
  )
}

/** Until the map can say where anything is. */
export const UNPLACED: PlacedPin = { dot: false, nameShift: null }

/**
 * What the camera keeps clear around the points it fits: the panels, the pins themselves, which stand
 * 42 px above their place, and "You" under its dot.
 */
export function fitPadding(free: Padding, size: Size): Padding {
  const width = size.width - free.left - free.right
  const height = size.height - free.top - free.bottom
  const side = Math.min(70, Math.max(28, width * 0.08))
  return {
    top: free.top + Math.min(72, 42 + height * 0.05), bottom: free.bottom + Math.min(48, Math.max(36, height * 0.08)),
    // Beside a column there are the zoom buttons, at the lower right.
    left: free.left + side, right: free.right + (free.left > 0 ? Math.max(84, side) : side),
  }
}
