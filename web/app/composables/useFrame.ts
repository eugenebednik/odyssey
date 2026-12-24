import { onBeforeUnmount, onMounted, ref } from 'vue'
import { isTouch } from '~/lib/browserDeps'

/** A column beside the map from here on; below it, a sheet over the map. */
export const WIDE_QUERY = '(min-width: 700px)'
/** A phone held sideways, which is wide as well: a lower step bar, no heading, a wider column. */
export const SIDEWAYS_QUERY = '(min-width: 700px) and (max-height: 520px)'

/** The two frames of the page (spec, section 2). All false until it is mounted: a server knows no screen. */
export function useFrame() {
  const wide = ref(false)
  const sideways = ref(false)
  const touch = ref(false)
  const stops: (() => void)[] = []

  const follow = (query: string, set: (matches: boolean) => void) => {
    const list = window.matchMedia(query)
    const sync = () => set(list.matches)
    sync()
    list.addEventListener('change', sync)
    stops.push(() => list.removeEventListener('change', sync))
  }

  onMounted(() => {
    if (typeof window.matchMedia !== 'function') return
    follow(WIDE_QUERY, (matches) => (wide.value = matches))
    follow(SIDEWAYS_QUERY, (matches) => (sideways.value = matches))
    follow('(pointer: coarse)', () => (touch.value = isTouch()))
  })
  onBeforeUnmount(() => {
    for (const stop of stops) stop()
  })
  return { wide, sideways, touch }
}
