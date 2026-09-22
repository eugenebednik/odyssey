<script setup lang="ts">
// The quiet way in: two ghost buttons and the copyright, in the mono micro-label style. It must
// never compete with the controls above it.
defineProps<{ copyright: string }>()
defineEmits<{ open: [section: 'about' | 'privacy' | 'cookies' | 'legal'] }>()
</script>

<template>
  <div class="ody-about-row" data-test="about-row">
    <button type="button" class="ody-about-link" data-test="open-about" @click="$emit('open', 'about')">About</button>
    <span aria-hidden="true">·</span>
    <button type="button" class="ody-about-link" data-test="open-privacy" @click="$emit('open', 'privacy')">Privacy</button>
    <span aria-hidden="true">·</span>
    <button type="button" class="ody-about-link" data-test="open-cookies" @click="$emit('open', 'cookies')">Cookies</button>
    <span aria-hidden="true">·</span>
    <button type="button" class="ody-about-link" data-test="open-legal" @click="$emit('open', 'legal')">Legal</button>
    <span v-if="copyright" data-test="row-copyright" style="min-width: 0">{{ copyright }}</span>
  </div>
</template>
