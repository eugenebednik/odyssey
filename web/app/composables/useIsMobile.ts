import { onBeforeUnmount, onMounted, ref } from 'vue'

/** Design 2b takes over below 768px. */
export const MOBILE_QUERY = '(max-width: 767px)'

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
