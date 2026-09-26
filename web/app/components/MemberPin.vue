<script setup lang="ts">
// Another person in a group trip, in the same language as "You are here" but quieter: their
// name on a hairline stem over an accent dot. The host reads these at a glance to see where
// everyone has got to, so the name is always on — an anonymous dot would be useless.
defineProps<{ name: string, host?: boolean }>()
</script>

<template>
  <div class="ody-memberpin" data-test="member-pin" role="img" :aria-label="`${name}${host ? ', host' : ''}`">
    <span class="ody-memberpin-label">
      {{ name }}<span v-if="host" class="ody-memberpin-host">·</span>
    </span>
    <span class="ody-memberpin-stem" />
    <span class="ody-memberpin-dot" />
  </div>
</template>
