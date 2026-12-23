<script setup lang="ts">
// A page of its own: it can be linked to and indexed, and Google asks for the address of a privacy
// policy before an OAuth app may leave testing mode.
const url = 'https://odyssey.eugenebednik.com/legal'

useHead({
  title: 'Odyssey | Terms',
  meta: [
    { name: 'description', content: 'Terms, disclaimers and attributions for Odyssey.' },
    { property: 'og:title', content: 'Odyssey | Terms' },
    { property: 'og:description', content: 'Terms, disclaimers and attributions for Odyssey.' },
    { property: 'og:url', content: url },
  ],
  link: [{ rel: 'canonical', href: url }],
})
</script>

<template>
  <InfoPage page="terms" />
</template>
