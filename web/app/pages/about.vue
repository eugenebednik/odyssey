<script setup lang="ts">
// A page of its own: it can be linked to and indexed, and Google asks for the address of a privacy
// policy before an OAuth app may leave testing mode.
const url = 'https://odyssey.eugenebednik.com/about'

useHead({
  title: 'Odyssey | How it works',
  meta: [
    { name: 'description', content: 'What Odyssey is, who built it, and how it plans a day around what is actually open.' },
    { property: 'og:title', content: 'Odyssey | How it works' },
    { property: 'og:description', content: 'What Odyssey is, who built it, and how it plans a day around what is actually open.' },
    { property: 'og:url', content: url },
  ],
  link: [{ rel: 'canonical', href: url }],
})
</script>

<template>
  <InfoPage page="about" />
</template>
