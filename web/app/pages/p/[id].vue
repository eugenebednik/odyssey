<script setup lang="ts">
import { ref } from 'vue'

// The address of a day sent as a link. A phone with the app never gets here: the link opens the app.
const route = useRoute()
const id = String(route.params.id ?? '')

const title = ref<string | null>(null)
useHead({
  title: () => (title.value ? `${title.value} | Odyssey` : 'Odyssey | A shared day'),
  // It is for whoever was sent it, not for a search engine.
  meta: [{ name: 'robots', content: 'noindex' }],
})
</script>

<template>
  <PlanLinkView :id="id" @title="title = $event" />
</template>
