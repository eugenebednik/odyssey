<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ApiError } from '~/lib/apiClient'
import { browserApi } from '~/lib/browserDeps'
import type { PlanLink } from '~/types/api'
import { defaultTimeFormat, type TimeFormat } from '~/utils/time'

// A plan sent as a link. Phones with the app never reach this page (the link opens the app);
// everyone else gets the plan read-only here. The website keeps its PDF for making one.
const route = useRoute()
const config = useRuntimeConfig()
const api = browserApi(config.public.apiBase)

const state = ref<'loading' | 'ready' | 'gone' | 'offline'>('loading')
const link = ref<PlanLink | null>(null)
const timeFormat = ref<TimeFormat>('24h')

async function load(): Promise<void> {
  state.value = 'loading'
  try {
    link.value = (await api.planLink(String(route.params.id ?? ''))).sharedPlan
    state.value = 'ready'
  } catch (err) {
    state.value = err instanceof ApiError && err.status === 404 ? 'gone' : 'offline'
  }
}

/** The clock the visitor already chose in Odyssey, or their locale's. */
function preferredTimeFormat(): TimeFormat {
  try {
    const saved = JSON.parse(localStorage.getItem('odyssey.prefs') ?? 'null')?.timeFormat
    if (saved === '12h' || saved === '24h') return saved
  } catch { /* fall through to the locale */ }
  return defaultTimeFormat(navigator.language)
}

onMounted(() => {
  timeFormat.value = preferredTimeFormat()
  void load()
})

useHead({
  title: computed(() => (link.value ? `${link.value.title} | Odyssey` : 'Odyssey | A day plan')),
  // A link to someone's plan is theirs to pass on, not ours to have indexed.
  meta: [{ name: 'robots', content: 'noindex' }],
})
</script>

<template>
  <PlanLinkView :state="state" :link="link" :time-format="timeFormat" @retry="load" />
</template>
