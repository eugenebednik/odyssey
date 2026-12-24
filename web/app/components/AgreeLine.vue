<script setup lang="ts">
// Under the button that is the yes to it. Not a box to tick: one thing less to miss, and it cannot be
// passed over. The privacy policy is nothing anybody has to agree to, so it is not in here.
defineProps<{ by: string }>()
</script>

<template>
  <p class="ody-mut ody-agree" data-test="agree">
    By {{ by }} you agree to the <a href="/legal" class="ody-inline" target="_blank">Terms</a>: be kind, and use a name the others know.
  </p>
</template>

<style>
.ody-agree { margin-top: 0.5rem; font-size: 0.8125rem; line-height: 1.4; text-align: center; }
</style>
