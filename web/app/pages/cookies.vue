<script setup lang="ts">
// A page of its own: it can be linked to and indexed, and Google asks for the address of a privacy
// policy before an OAuth app may leave testing mode.
const url = 'https://odyssey.eugenebednik.com/cookies'

useHead({
  title: 'Odyssey | Cookies',
  meta: [
    { name: 'description', content: 'Odyssey sets no cookies of its own. What it keeps on your device, why, and for how long.' },
    { property: 'og:title', content: 'Odyssey | Cookies' },
    { property: 'og:description', content: 'Odyssey sets no cookies of its own. What it keeps on your device, why, and for how long.' },
    { property: 'og:url', content: url },
  ],
  link: [{ rel: 'canonical', href: url }],
})
</script>

<template>
  <InfoPage page="cookies" />
</template>
