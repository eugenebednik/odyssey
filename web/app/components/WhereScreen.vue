<script setup lang="ts">
import { onMounted } from 'vue'
import { useRouter } from 'vue-router'
import AppIcon from '~/components/AppIcon.vue'
import WhereForm from '~/components/WhereForm.vue'
import { useWhere } from '~/composables/useWhere'
import { usePlannerStore } from '~/stores/planner'

// Only when somebody has asked for something and no place is known yet. Once one is, the search
// starts by itself and Back never comes here again.
const planner = usePlannerStore()
const router = useRouter()
const { blocked, title } = useWhere()

// The map comes next, and shaking hands with its server takes a phone half a second.
const { googleMapsKey } = useRuntimeConfig().public
onMounted(() => {
  if (!googleMapsKey || document.head.querySelector('[data-ody-maps]')) return
  const link = document.createElement('link')
  Object.assign(link, { rel: 'preconnect', href: 'https://maps.googleapis.com' })
  link.dataset.odyMaps = ''
  document.head.append(link)
})
</script>

<template>
  <div data-test="where">
    <button type="button" class="ody-link ody-where-back" data-test="back" @click="router.back()"><AppIcon name="back" small />Back</button>
    <h1 class="ody-h1" tabindex="-1">{{ title }}</h1>
    <p class="ody-sub ody-where-line">
      <template v-if="planner.choices">There is more than one.</template>
      <template v-else-if="blocked">
        Your browser isn't sharing your location. That's fine: a place works just as well. I'll look for "{{ planner.pendingWords }}" there.
      </template>
      <template v-else>I'll look for "{{ planner.pendingWords }}" around there.</template>
    </p>
    <WhereForm />
  </div>
</template>

<style>
.ody-where-back { margin: -0.375rem 0 0.25rem -0.375rem; }
.ody-where-line { margin: 0.25rem 0 1rem; overflow-wrap: anywhere; }
</style>
