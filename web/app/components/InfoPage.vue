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

<style src="~/assets/css/info.css" />
