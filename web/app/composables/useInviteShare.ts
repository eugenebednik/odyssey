import { ref } from 'vue'
import { isTouch } from '~/lib/browserDeps'
import { copyText } from '~/lib/clipboard'
import { usePlannerStore } from '~/stores/planner'

/**
 * Sending a trip's invite link, the same way wherever the button is.
 *
 * A phone hands it to the system share menu (Messages, WhatsApp, Mail). Anything else copies it and
 * says so. When the clipboard refuses, which some browsers do without asking, the link is there to
 * select by hand instead: a button that silently does nothing leaves no way to invite anyone.
 */
export function useInviteShare() {
  const planner = usePlannerStore()
  /** Neither shared nor copied: to be shown in a field. */
  const link = ref<string | null>(null)

  async function share(trip: { name: string, shareUrl: string }): Promise<void> {
    link.value = null
    if (isTouch() && typeof navigator.share === 'function') {
      try {
        await navigator.share({ title: trip.name, text: `Join ${trip.name} on Odyssey`, url: trip.shareUrl })
        return
      } catch (err) {
        // Closing the share menu is a choice, not a failure.
        if (err instanceof DOMException && err.name === 'AbortError') return
      }
    }
    if (await copyText(trip.shareUrl)) planner.tell({ text: 'The invite is copied. Paste it into a message.', seconds: 6 })
    else link.value = trip.shareUrl
  }

  return { share, link }
}
