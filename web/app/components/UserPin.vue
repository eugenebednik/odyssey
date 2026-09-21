<script setup lang="ts">
// "You are here", in the venue pins' language: a mono label pill on a hairline stem, ending in the
// white dot with the accent pulse. Mobile swaps the text for a badge with the ring-dot glyph.
// The host anchors this element's origin on the user's position; it never takes pointer events.
defineProps<{ mobile?: boolean }>()
</script>

<template>
  <div class="ody-youpin" data-test="user-pin" role="img" aria-label="You are here">
    <span v-if="mobile" class="ody-youpin-badge"><span class="ody-youpin-glyph" /></span>
    <span v-else class="ody-youpin-label">You</span>
    <span class="ody-youpin-stem" />
    <span class="ody-youpin-dot" />
  </div>
</template>
