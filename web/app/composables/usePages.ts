import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import type { When } from '~/lib/planner'
import { parseEntry } from '~/lib/trail'
import { usePlannerStore } from '~/stores/planner'

// Between the pages of Odyssey, so that Back never comes twice to the same thing, and never to one
// that is gone.

/**
 * From a sheet to another page. The page takes the place of the sheet: Back then leads to what was
 * under it. The step of the sheet is taken out of the browser's entry, or Back would open it there.
 */
export function useLeaveSheet() {
  const planner = usePlannerStore()
  const router = useRouter()

  async function leaveTo(path: string): Promise<void> {
    await router.replace({ path, state: { odyssey: null } })
    planner.sheet = null
  }

  /** On a link: with a key held down it opens in a tab of its own, as any other. */
  function follow(event: MouseEvent, path: string): void {
    if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return
    event.preventDefault()
    void leaveTo(path)
  }

  return { leaveTo, follow }
}

/** A sheet that closes itself takes its step back, and the browser needs a moment for that. */
async function sheetIsGone(): Promise<void> {
  for (let i = 0; i < 40 && parseEntry((window.history.state as { odyssey?: unknown } | null)?.odyssey)?.sheet; i++) {
    await new Promise((resolve) => setTimeout(resolve, 15))
  }
}

/** The way out of a page that is not one of the three steps: back to where it was opened, or to "/". */
export function useWayOut() {
  const planner = usePlannerStore()
  const router = useRouter()
  /** The address before this one, when it was open since the site was loaded: an older one has nothing to show. */
  const before = ref<string | null>(null)
  const known = planner.ready

  onMounted(() => {
    const back = (window.history.state as { back?: unknown } | null)?.back
    if (known && typeof back === 'string') before.value = back
  })

  /** To the page this one was opened on. */
  function back(): void {
    if (before.value !== null) router.back()
    else void router.push('/')
  }

  /** To the three steps, as they were left. */
  function toPlanner(): void {
    if (before.value === '/') router.back()
    else void router.push('/')
  }

  /** To plan something new, for `next` if that is known. When an old day made room for it, the steps it was planned in have nothing to show. */
  function toNewDay(next: When | null = null): void {
    if (planner.makeRoom(next)) void router.push('/')
    else toPlanner()
  }

  /** This page has nothing to show any more, so it goes: Back does not lead to it again. */
  async function out(): Promise<void> {
    if (planner.sheet !== null) planner.closeSheet()
    await sheetIsGone()
    if (before.value === '/') router.back()
    else await router.replace({ path: '/', state: { odyssey: null } })
  }

  return { back, toPlanner, toNewDay, out }
}
