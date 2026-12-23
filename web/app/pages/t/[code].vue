<script setup lang="ts">
// The address of a group trip, and of the invitation to it: which of the two it is, the page finds out.
const route = useRoute()
const code = String(route.params.code ?? '')

useHead({ title: 'Odyssey | Group trip', meta: [{ name: 'robots', content: 'noindex' }] })
</script>

<template>
  <TripScreen :code="code" />
</template>
