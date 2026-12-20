import { onBeforeUnmount, onMounted, ref } from 'vue'

/**
 * Design 2b (pills, prompt and a sheet over the map) below 1024px wide, and on anything under
 * 500px tall.
 *
 * The desktop layout needs a 430px console on the left and a 360px trip panel on the right with
 * room for the map between them. Below about 1024px the two overlapped, the centred location pill
 * landed on the console's controls, and a phone held sideways got a first-visit dialog taller
 * than its screen.
 */
export const MOBILE_QUERY = '(max-width: 1023px), (max-height: 500px)'

export function useIsMobile() {
  const isMobile = ref(false)
  let mql: MediaQueryList | null = null
  const sync = () => {
    isMobile.value = !!mql?.matches
  }
  onMounted(() => {
    if (typeof window.matchMedia !== 'function') return
    mql = window.matchMedia(MOBILE_QUERY)
    sync()
    mql.addEventListener('change', sync)
  })
  onBeforeUnmount(() => mql?.removeEventListener('change', sync))
  return isMobile
}
