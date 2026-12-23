import { computed, ref } from 'vue'

/**
 * Sending a trip's invite link, the same way wherever the button is.
 *
 * A phone hands it to the system share sheet (Messages, WhatsApp, Mail). Anything else copies
 * it. When the clipboard refuses, which some browsers do without asking, the link is shown in a
 * field to select instead: a button that silently does nothing leaves no way to invite anyone.
 */
export function useInviteShare() {
  const copied = ref(false)
  /** The clipboard refused: show the link to select by hand. */
  const showLink = ref(false)

  const canShareNatively = computed(() =>
    typeof navigator !== 'undefined' && typeof navigator.share === 'function'
    && typeof window !== 'undefined' && typeof window.matchMedia === 'function'
    && window.matchMedia('(pointer: coarse)').matches,
  )

  async function share(trip: { name: string, shareUrl: string }): Promise<void> {
    if (canShareNatively.value) {
      try {
        await navigator.share({ title: trip.name, text: `Join ${trip.name} on Odyssey`, url: trip.shareUrl })
        return
      } catch (err) {
        // Closing the share sheet is a choice, not a failure.
        if (err instanceof DOMException && err.name === 'AbortError') return
      }
    }
    try {
      await navigator.clipboard.writeText(trip.shareUrl)
      copied.value = true
      showLink.value = false
      setTimeout(() => (copied.value = false), 2000)
    } catch {
      showLink.value = true
    }
  }

  function selectAll(event: Event): void {
    (event.target as HTMLInputElement).select()
  }

  const label = computed(() => (copied.value ? 'Link copied' : canShareNatively.value ? 'Share invite link' : 'Copy invite link'))

  return { copied, showLink, canShareNatively, share, selectAll, label }
}
