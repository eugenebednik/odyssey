<script setup lang="ts">
import { computed } from 'vue'
import type { PlanLink } from '~/types/api'
import { formatPlanDate } from '~/utils/format'
import { formatClock, type TimeFormat } from '~/utils/time'

/**
 * A day plan someone sent as a link, read-only. This is what a person without the app sees;
 * with the app installed the same link opens there instead.
 *
 * One thing to do here: go. Each stop opens in a maps app, and the one button below makes a plan
 * of your own. Nothing on this page can change the plan, because nobody owns it.
 */
const props = defineProps<{
  state: 'loading' | 'ready' | 'gone' | 'offline'
  link: PlanLink | null
  timeFormat: TimeFormat
}>()

const emit = defineEmits<{ retry: [] }>()

const stops = computed(() => props.link?.plan.stops ?? [])

const summary = computed(() => {
  const plan = props.link?.plan
  if (!plan) return ''
  const parts: string[] = []
  if (plan.mode) parts.push(plan.mode === 'drive' ? 'Driving' : 'Walking')
  parts.push(`${stops.value.length} ${stops.value.length === 1 ? 'stop' : 'stops'}`)
  // The apps name a plan "Museums · Sat 19 Dec", so the date is usually in the title already.
  const day = plan.date ? formatPlanDate(plan.date) : ''
  if (day && !props.link!.title.includes(day)) parts.push(day)
  return parts.join(' · ')
})

const expires = computed(() => {
  const at = props.link?.expiresAt
  return at ? formatPlanDate(at.slice(0, 10)) : ''
})

function times(stop: { arrive?: string, depart?: string }): string {
  if (!stop.arrive) return ''
  const arrive = formatClock(stop.arrive, props.timeFormat)
  return stop.depart ? `${arrive}–${formatClock(stop.depart, props.timeFormat)}` : arrive
}

/** The venue's own coordinates, never the sharer's: this page has no idea where they were. */
function mapsUrl(stop: { lat: number, lng: number }): string {
  return `https://www.google.com/maps/search/?api=1&query=${stop.lat},${stop.lng}`
}
</script>

<template>
  <main class="ody-link">
    <NuxtLink to="/" class="ody-link-brand" aria-label="Odyssey home">
      <span class="ody-logo is-sm" aria-hidden="true" />
      <span>Odyssey</span>
    </NuxtLink>

    <section v-if="state === 'loading'" class="ody-link-card ody-glass" aria-busy="true">
      <p class="ody-link-status" role="status">Opening the plan…</p>
      <div class="ody-shimmer" />
    </section>

    <section v-else-if="state === 'gone'" class="ody-link-card ody-glass" data-test="plan-link-gone">
      <h1 class="ody-link-title">This plan link has stopped working</h1>
      <p class="ody-link-text">Plan links last 30 days, so this one has expired or was copied wrong. Ask whoever sent it for a new one.</p>
      <NuxtLink to="/" class="ody-glowbtn ody-link-cta">Plan a day of your own</NuxtLink>
    </section>

    <section v-else-if="state === 'offline'" class="ody-link-card ody-glass" data-test="plan-link-offline">
      <h1 class="ody-link-title">Couldn't open the plan</h1>
      <p class="ody-link-text">Odyssey didn't answer. Check your connection, then try again.</p>
      <button type="button" class="ody-glowbtn ody-link-cta" data-test="plan-link-retry" @click="emit('retry')">Try again</button>
    </section>

    <section v-else-if="link" class="ody-link-card ody-glass" data-test="plan-link">
      <header class="ody-link-head">
        <h1 class="ody-link-title">{{ link.title }}</h1>
        <p class="ody-link-summary">{{ summary }}</p>
      </header>
      <div class="ody-hair" aria-hidden="true" />

      <ol class="ody-link-stops">
        <li v-for="(stop, i) in stops" :key="`${stop.name}-${i}`" data-test="plan-link-stop">
          <a :href="mapsUrl(stop)" target="_blank" rel="noopener noreferrer" class="ody-link-stop"
             :aria-label="`${stop.name}, open in Google Maps`">
            <span class="ody-link-num" aria-hidden="true">{{ i + 1 }}</span>
            <span class="ody-link-stop-body">
              <span class="ody-link-stop-name">{{ stop.name }}</span>
              <span v-if="stop.kind || stop.arrive" class="ody-link-stop-meta">
                <span v-if="stop.arrive">{{ times(stop) }}</span>
                <span v-if="stop.kind">{{ stop.kind }}</span>
              </span>
            </span>
            <span class="ody-link-open" aria-hidden="true">Map</span>
          </a>
        </li>
      </ol>

      <NuxtLink to="/" class="ody-glowbtn ody-link-cta">Plan a day of your own</NuxtLink>
      <p class="ody-link-note">This link works until {{ expires }}. It shows the stops only, not where the plan was made.</p>
    </section>
  </main>
</template>
