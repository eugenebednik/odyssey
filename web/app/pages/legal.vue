<script setup lang="ts">
import { onMounted } from 'vue'
import { usePlannerStore } from '~/stores/planner'

// A real address for the legal section, so it can be linked to, shared and indexed — and
// given to Google, which requires a privacy policy URL before an OAuth app may leave testing
// mode. The panel opens over the app rather than replacing it, so the link lands somewhere
// alive rather than on a bare page of text.
const planner = usePlannerStore()

onMounted(() => planner.openAbout('legal'))

const url = 'https://odyssey.eugenebednik.com/legal'

useHead({
  title: 'Odyssey | Legal',
  meta: [
    { name: 'description', content: 'Terms, disclaimers and attributions for Odyssey.' },
    { property: 'og:title', content: 'Odyssey | Legal' },
    { property: 'og:description', content: 'Terms, disclaimers and attributions for Odyssey.' },
    { property: 'og:url', content: url },
  ],
  link: [{ rel: 'canonical', href: url }],
})
</script>

<template>
  <PlannerScreen />
</template>
