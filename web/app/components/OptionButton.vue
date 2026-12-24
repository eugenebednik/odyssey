<script setup lang="ts">
import AppIcon, { type IconName } from '~/components/AppIcon.vue'

// One of a few choices in a sheet. One tap answers and closes it.
defineProps<{ label: string; detail?: string; chosen?: boolean; icon?: IconName }>()
</script>

<template>
  <button type="button" class="ody-option" :aria-pressed="chosen === true">
    <AppIcon v-if="icon" :name="icon" />
    <span>{{ label }}<small v-if="detail">{{ detail }}</small></span>
    <AppIcon v-if="chosen" name="check" small />
  </button>
</template>
