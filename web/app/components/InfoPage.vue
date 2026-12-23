<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import AppIcon from '~/components/AppIcon.vue'
import { useLegal } from '~/composables/useLegal'
import { useWayOut } from '~/composables/usePages'
import { takeOver } from '~/lib/early'

// How it works, Privacy, Cookies and Terms: four pages, each with the way back, its own table of
// contents and nothing else. All of it is text from the API, and shown as text; the address of the
// contact form is the only thing in it that becomes a link.
const props = defineProps<{ page: 'about' | 'privacy' | 'cookies' | 'terms' }>()
const legal = useLegal()
const way = useWayOut()

const TITLES = { about: 'How it works', privacy: 'Privacy', cookies: 'Cookies', terms: 'Terms' }

interface Part { heading: string | null; text: string[]; items?: { name: string; kind?: string; text: string[] }[] }

const parts = computed<Part[]>(() => {
  const l = legal.value
  // The policy points to it by this name, so it is on that page too.
  const services: Part = { heading: 'Data and services', text: [], items: l.attributions.map(({ name, detail }) => ({ name, text: [detail] })) }
  switch (props.page) {
    case 'about': return [{ heading: null, text: l.about }]
    case 'privacy': return [{ heading: 'In short', text: l.privacy.summary }, ...l.privacy.sections.map(({ heading, body }) => ({ heading, text: [body] })), services]
    case 'cookies': return [
      { heading: 'In short', text: l.cookies.summary },
      { heading: 'What is kept, and for how long', text: [], items: l.cookies.items.map(({ name, kind, purpose, retention }) => ({ name, kind, text: [purpose, retention] })) },
    ]
    case 'terms': return [...l.disclaimer.map(({ heading, body }) => ({ heading, text: [body] })), services]
  }
})

// A screen reader starts with what the page is, not with where the last one was left.
const title = ref<HTMLElement | null>(null)
onMounted(() => {
  takeOver()
  title.value?.focus({ preventScroll: true })
})

const idOf = (text: string) => text.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '')
const contents = computed(() => parts.value.flatMap((part) => (part.heading ? [{ id: idOf(part.heading), name: part.heading }] : [])))

/** The heading takes the focus as well, or the Tab key would go on from the table of contents. */
function jump(event: MouseEvent, id: string) {
  if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return
  event.preventDefault()
  const heading = document.getElementById(id)
  heading?.scrollIntoView({ block: 'start' })
  heading?.focus({ preventScroll: true })
}
function back(event: MouseEvent) {
  if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return
  event.preventDefault()
  way.back()
}
</script>

<template>
  <div class="ody-info">
    <header class="ody-info-top">
      <a href="/" class="ody-link" data-test="info-back" @click="back"><AppIcon name="back" small />Back to Odyssey</a>
    </header>
    <main>
      <h1 ref="title" class="ody-h1" tabindex="-1">{{ TITLES[page] }}</h1>
      <nav v-if="contents.length > 1" aria-label="On this page" data-test="contents">
        <ul><li v-for="entry in contents" :key="entry.id"><a :href="`#${entry.id}`" @click="jump($event, entry.id)">{{ entry.name }}</a></li></ul>
      </nav>
      <section v-for="(part, i) in parts" :key="i" data-test="info-part">
        <h2 v-if="part.heading" :id="idOf(part.heading)" tabindex="-1">{{ part.heading }}</h2>
        <p v-for="(text, j) in part.text" :key="j">
          <template v-for="(piece, k) in text.split(legal.contactUrl)" :key="k"><a v-if="k > 0" class="ody-inline" :href="legal.contactUrl" target="_blank" rel="noopener noreferrer">{{ legal.contactUrl.replace('https://', '') }}</a>{{ piece }}</template>
        </p>
        <ul v-if="part.items" class="ody-info-items">
          <li v-for="item in part.items" :key="item.name">
            <h3>{{ item.name }}</h3>
            <p v-if="item.kind" class="ody-mut">{{ item.kind }}</p>
            <p v-for="(text, j) in item.text" :key="j">{{ text }}</p>
          </li>
        </ul>
      </section>
      <footer class="ody-mut">{{ legal.copyright }}</footer>
    </main>
  </div>
</template>

<style>
.ody-info { max-width: 46rem; margin: 0 auto; padding: 0 1.25rem 3rem; }
.ody-info-top { position: sticky; top: 0; z-index: 1; margin: 0 -1.25rem; padding: max(0.375rem, env(safe-area-inset-top)) 1rem 0.375rem; background: var(--ody-deep); }
/* As large on every screen: the smaller sizes of a heading are for a panel over a map. */
.ody-info h1.ody-h1:not(.is-small) { margin: 0.75rem 0 1rem; font-size: 1.75rem; }
.ody-info nav { padding: 0.375rem 1rem; border-radius: 14px; box-shadow: inset 0 0 0 1px rgba(233, 233, 237, 0.13); }
.ody-info nav ul { columns: 2; column-gap: 1.5rem; }
.ody-info nav li { break-inside: avoid; }
.ody-info nav a { display: flex; align-items: center; min-height: 2.75rem; padding: 0.25rem 0; font-size: 0.875rem; line-height: 1.3; text-decoration: none; }
.ody-info section { margin-top: 1.75rem; }
.ody-info section > h2 { font-size: 1.125rem; font-weight: 500; letter-spacing: -0.01em; scroll-margin-top: 4rem; text-wrap: balance; }
.ody-info section p { margin-top: 0.625rem; line-height: 1.6; color: var(--ody-text-2); overflow-wrap: anywhere; }
.ody-info-items { display: grid; gap: 0.625rem; margin-top: 0.75rem; }
.ody-info-items > li { padding: 0.75rem 1rem; border-radius: 12px; background: rgba(233, 233, 237, 0.03); box-shadow: inset 0 0 0 1px rgba(233, 233, 237, 0.08); }
.ody-info-items h3 { margin: 0; font-size: 0.9375rem; font-weight: 500; }
.ody-info-items p { margin-top: 0.25rem; font-size: 0.875rem; }
.ody-info-items p.ody-mut { margin-top: 0.125rem; font-size: 0.8125rem; color: var(--ody-muted); }
.ody-info footer { margin-top: 2.5rem; padding-top: 1rem; border-top: 1px solid var(--ody-hair); }
@media (max-width: 599px) { .ody-info nav ul { columns: 1; } }
</style>
