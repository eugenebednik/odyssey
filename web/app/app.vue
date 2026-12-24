<script setup lang="ts">
import inter from '~/assets/fonts/inter-latin.woff2?url'

useHead({ link: [{ rel: 'preload', as: 'font', type: 'font/woff2', href: inter, crossorigin: '' }] })
</script>

<template>
  <!-- "/" is the planner, "/t/…" a group trip and "/p/…" a day sent as a link; the rest is text. -->
  <NuxtPage />
</template>
