<script setup lang="ts">
import { onMounted } from 'vue'
import { usePlannerStore } from '~/stores/planner'

// A real address for the about section, so it can be linked to, shared and indexed — and
// given to Google, which requires a privacy policy URL before an OAuth app may leave testing
// mode. The panel opens over the app rather than replacing it, so the link lands somewhere
// alive rather than on a bare page of text.
const planner = usePlannerStore()

onMounted(() => planner.openAbout('about'))

const url = 'https://odyssey.eugenebednik.com/about'

useHead({
  title: 'Odyssey | About',
  meta: [
    { name: 'description', content: 'What Odyssey is, who built it, and how it plans a day around what is actually open.' },
    { property: 'og:title', content: 'Odyssey | About' },
    { property: 'og:description', content: 'What Odyssey is, who built it, and how it plans a day around what is actually open.' },
    { property: 'og:url', content: url },
  ],
  link: [{ rel: 'canonical', href: url }],
})
</script>

<template>
  <PlannerScreen />
</template>
