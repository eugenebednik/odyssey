<script setup lang="ts">
import type { NuxtError } from '#app'
import { computed } from 'vue'

// An address that leads nowhere, or a page that broke. It stands on its own: nothing it needs can be
// what has just failed, and its links load the site anew.
const props = defineProps<{ error: NuxtError }>()
const missing = computed(() => props.error.statusCode === 404)

useHead({ title: () => (missing.value ? "Odyssey | This page doesn't exist" : 'Odyssey | Something went wrong'), meta: [{ name: 'robots', content: 'noindex' }] })
</script>

<template>
  <main class="ody-lost">
    <section class="ody-glass" data-test="lost">
      <div class="ody-hairline" aria-hidden="true" />
      <div class="ody-brand"><span class="ody-logo" aria-hidden="true" />Odyssey</div>
      <template v-if="missing">
        <h1 class="ody-h1">This page doesn't exist</h1>
        <p class="ody-sub">The address may be mistyped.</p>
        <a href="/" class="btn glow">Plan a day</a>
      </template>
      <template v-else>
        <h1 class="ody-h1">Something went wrong on our side</h1>
        <p class="ody-sub">Load the page again. What you picked is still here afterwards.</p>
        <!-- Nothing in it is this address again. -->
        <a href="" class="btn glow">Load it again</a>
      </template>
    </section>
  </main>
</template>
