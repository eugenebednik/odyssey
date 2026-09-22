<script setup lang="ts">
// The "add to my day" checkbox: a 16px rounded square with an accent hairline; ticked = accent fill,
// dark tick, soft glow. Its own control — it never opens the detail card.
defineProps<{ checked: boolean; disabled?: boolean; label: string }>()
defineEmits<{ toggle: [] }>()
</script>

<template>
  <button
    type="button" role="checkbox" class="ody-pick" data-test="pick" :aria-checked="checked" :aria-label="label" :disabled="disabled"
    :title="disabled ? '8 stops max' : checked ? 'Remove from your day' : 'Add to your day'" @click.stop="$emit('toggle')"
  >
    <span class="ody-pick-box">
      <svg v-if="checked" width="10" height="10" viewBox="0 0 10 10" fill="none" stroke="#161826" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M2 5.2 4.2 7.4 8 3" />
      </svg>
    </span>
  </button>
</template>
