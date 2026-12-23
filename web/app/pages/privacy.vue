<script setup lang="ts">
// A page of its own: it can be linked to and indexed, and Google asks for the address of a privacy
// policy before an OAuth app may leave testing mode.
const url = 'https://odyssey.eugenebednik.com/privacy'

useHead({
  title: 'Odyssey | Privacy',
  meta: [
    { name: 'description', content: 'What Odyssey stores and what it does not: planning is anonymous, group trips keep only where each member is right now, and nothing keeps a history of your movements.' },
    { property: 'og:title', content: 'Odyssey | Privacy' },
    { property: 'og:description', content: 'What Odyssey stores and what it does not: planning is anonymous, group trips keep only where each member is right now, and nothing keeps a history of your movements.' },
    { property: 'og:url', content: url },
  ],
  link: [{ rel: 'canonical', href: url }],
})
</script>

<template>
  <InfoPage page="privacy" />
</template>
