import { computed } from 'vue'
import { usePlannerStore } from '~/stores/planner'

/** The heading of the question where to look: on its page, and in the sheet. */
export function useWhere() {
  const planner = usePlannerStore()
  const blocked = computed(() => planner.locationBlocked || planner.permission === 'denied')
  const title = computed(() => {
    if (planner.choices) return `Which "${planner.typed}"?`
    return blocked.value && planner.place === null ? 'Type a place to look around' : 'Where should I look?'
  })
  return { blocked, title }
}
