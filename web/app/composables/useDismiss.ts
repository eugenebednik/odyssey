import { onBeforeUnmount, onMounted, type Ref } from 'vue'

/** Closes a popover on Escape or a pointer press outside every one of `roots`. */
export function useDismiss(roots: Ref<HTMLElement | null> | Ref<HTMLElement | null>[], isOpen: Ref<boolean>, close: () => void) {
  const list = Array.isArray(roots) ? roots : [roots]
  const onPointer = (event: Event) => {
    if (!isOpen.value) return
    const target = event.target
    if (!(target instanceof Node)) return
    if (!list.some((root) => root.value?.contains(target))) close()
  }
  const onKey = (event: KeyboardEvent) => {
    if (!isOpen.value || event.key !== 'Escape') return
    // Taken: whatever sits underneath (the venue card, say) does not close on the same key.
    event.preventDefault()
    close()
  }
  onMounted(() => {
    document.addEventListener('pointerdown', onPointer, true)
    document.addEventListener('keydown', onKey)
  })
  onBeforeUnmount(() => {
    document.removeEventListener('pointerdown', onPointer, true)
    document.removeEventListener('keydown', onKey)
  })
}
