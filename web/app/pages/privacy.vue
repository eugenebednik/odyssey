<script setup lang="ts">
import { onMounted } from 'vue'
import { usePlannerStore } from '~/stores/planner'

// A real address for the privacy section, so it can be linked to, shared and indexed — and
// given to Google, which requires a privacy policy URL before an OAuth app may leave testing
// mode. The panel opens over the app rather than replacing it, so the link lands somewhere
// alive rather than on a bare page of text.
const planner = usePlannerStore()

onMounted(() => planner.openAbout('privacy'))

const url = 'https://odyssey.eugenebednik.com/privacy'

useHead({
  title: 'Odyssey | Privacy policy',
  meta: [
    { name: 'description', content: 'What Odyssey stores and what it does not: planning is anonymous, group trips keep only where each member is right now, and nothing keeps a history of your movements.' },
    { property: 'og:title', content: 'Odyssey | Privacy policy' },
    { property: 'og:description', content: 'What Odyssey stores and what it does not: planning is anonymous, group trips keep only where each member is right now, and nothing keeps a history of your movements.' },
    { property: 'og:url', content: url },
  ],
  link: [{ rel: 'canonical', href: url }],
})
</script>

<template>
  <PlannerScreen />
</template>
