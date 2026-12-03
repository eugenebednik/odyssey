<script setup lang="ts">
import { onMounted } from 'vue'
import { usePlannerStore } from '~/stores/planner'

// A real address for the cookies section, so it can be linked to, shared and indexed — and
// given to Google, which requires a privacy policy URL before an OAuth app may leave testing
// mode. The panel opens over the app rather than replacing it, so the link lands somewhere
// alive rather than on a bare page of text.
const planner = usePlannerStore()

onMounted(() => planner.openAbout('cookies'))

const url = 'https://odyssey.eugenebednik.com/cookies'

useHead({
  title: 'Odyssey | Cookies and storage',
  meta: [
    { name: 'description', content: 'Odyssey sets no cookies. What it keeps on your device, why, and for how long.' },
    { property: 'og:title', content: 'Odyssey | Cookies and storage' },
    { property: 'og:description', content: 'Odyssey sets no cookies. What it keeps on your device, why, and for how long.' },
    { property: 'og:url', content: url },
  ],
  link: [{ rel: 'canonical', href: url }],
})
</script>

<template>
  <PlannerScreen />
</template>
