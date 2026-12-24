<script setup lang="ts">
import { nextTick, ref, watch } from 'vue'

// "What do you feel like doing?", with its button inside. The words of last time are selected when
// the field gets the focus, so that typing replaces them and a small change is still possible.
const props = defineProps<{ words: string; glow?: boolean }>()
const emit = defineEmits<{ search: [words: string]; begin: []; type: [text: string] }>()

const text = ref(props.words)
const blank = ref(false)
const input = ref<HTMLInputElement | null>(null)
watch(() => props.words, (words) => {
  text.value = words
  blank.value = false
})

function submit() {
  const words = text.value.trim()
  blank.value = words === ''
  if (words) emit('search', words)
  else void nextTick(() => input.value?.focus())
}
</script>

<template>
  <form class="ody-ask" role="search" @submit.prevent="submit">
    <div class="ody-field">
      <input
        ref="input" v-model="text" class="ody-input" type="text" name="q" placeholder="Museums, lunch, a park" autocomplete="off" enterkeyhint="search" maxlength="200"
        aria-label="What do you feel like doing?" :aria-invalid="blank || undefined" :aria-describedby="blank ? 'ody-ask-wrong' : undefined" data-test="words"
        @focus="input?.select(); $emit('begin')" @input="blank = false; $emit('type', text)"
      >
      <button type="submit" class="btn" :class="{ glow }" data-test="search">Search</button>
    </div>
    <p v-if="blank" id="ody-ask-wrong" class="ody-wrong" role="alert" data-test="words-wrong">Type a few words, or tap one of the ideas.</p>
  </form>
</template>

<style>
.ody-ask { --ody-field-button: 6.25rem; container-type: inline-size; }
</style>
