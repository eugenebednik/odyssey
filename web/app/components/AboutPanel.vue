<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import type { LegalContent } from '~/lib/legal'

// About and Legal in one modal, in the change-location dialog's language. Everything is rendered as
// text — the payload comes off the network.
const props = defineProps<{ content: LegalContent; section?: 'about' | 'legal' }>()
const emit = defineEmits<{ close: [] }>()

const dialog = ref<HTMLElement | null>(null)
const body = ref<HTMLElement | null>(null)
const legal = ref<HTMLElement | null>(null)
const closeButton = ref<HTMLElement | null>(null)

const focusable = () =>
  Array.from(dialog.value?.querySelectorAll<HTMLElement>('a[href], button, [tabindex]:not([tabindex="-1"])') ?? []).filter(
    (el) => !el.hasAttribute('disabled'),
  )

function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape') {
    event.preventDefault()
    event.stopPropagation()
    emit('close')
    return
  }
  if (event.key !== 'Tab') return
  const items = focusable()
  if (items.length === 0) return
  const first = items[0]!
  const last = items[items.length - 1]!
  const active = document.activeElement
  if (event.shiftKey && (active === first || !dialog.value?.contains(active))) {
    event.preventDefault()
    last.focus()
  } else if (!event.shiftKey && (active === last || !dialog.value?.contains(active))) {
    event.preventDefault()
    first.focus()
  }
}

/** "Legal" opens on the legal section; "About" at the top. */
function showSection(section: 'about' | 'legal') {
  const target = section === 'legal' ? legal.value : null
  if (!body.value) return
  body.value.scrollTop = target ? target.offsetTop - body.value.offsetTop : 0
}

watch(() => props.section, (section) => void nextTick(() => showSection(section ?? 'about')))

onMounted(() => {
  document.addEventListener('keydown', onKeydown, true)
  void nextTick(() => {
    showSection(props.section ?? 'about')
    closeButton.value?.focus()
  })
})
onBeforeUnmount(() => document.removeEventListener('keydown', onKeydown, true))
</script>

<template>
  <div class="ody-gate" data-test="about-panel">
    <div class="ody-scrim" data-test="about-scrim" @click="$emit('close')" />
    <section
      ref="dialog" class="ody-glass ody-fx ody-about" role="dialog" aria-modal="true" aria-labelledby="about-title"
      :data-section="section ?? 'about'"
    >
      <div class="ody-hair" style="position: absolute; left: 0; right: 0; top: 0" />
      <header style="display: flex; align-items: center; gap: 10px; padding: 24px 26px 14px">
        <div class="ody-logo" />
        <div style="min-width: 0">
          <div id="about-title" style="font-weight: 500; font-size: 17px">{{ content.app }}</div>
          <div style="font-size: 12.5px; color: #9397ab; margin-top: 1px">{{ content.tagline }}</div>
        </div>
      </header>

      <div ref="body" class="ody-scroll" style="flex: 1; min-height: 0; padding: 0 26px">
        <h2 class="ody-mono ody-about-h" data-test="about-heading">About</h2>
        <p v-for="(para, i) in content.about" :key="`a${i}`" class="ody-about-p" data-test="about-para">{{ para }}</p>

        <h3 class="ody-about-sub">Privacy</h3>
        <p v-for="(para, i) in content.privacy" :key="`p${i}`" class="ody-about-p" data-test="privacy-para">{{ para }}</p>

        <h2 ref="legal" class="ody-mono ody-about-h" data-test="legal-heading">Legal</h2>
        <div v-for="(block, i) in content.disclaimer" :key="`d${i}`" data-test="disclaimer">
          <h3 class="ody-about-sub" data-test="disclaimer-heading">{{ block.heading }}</h3>
          <p class="ody-about-p" data-test="disclaimer-body">{{ block.body }}</p>
        </div>

        <h3 class="ody-about-sub">Data and services</h3>
        <ul class="ody-about-list" data-test="attributions">
          <li v-for="item in content.attributions" :key="item.name" data-test="attribution">
            <span style="color: #cfd3e5">{{ item.name }}</span> — {{ item.detail }}
          </li>
        </ul>

        <p class="ody-mono ody-about-copy" data-test="copyright">{{ content.copyright }}</p>
      </div>

      <div style="display: flex; padding: 12px 26px 22px; flex: none">
        <button ref="closeButton" type="button" class="btn btn-secondary" data-test="about-close" style="margin-left: auto; min-height: 40px; padding-inline: 18px" @click="$emit('close')">
          Close
        </button>
      </div>
    </section>
  </div>
</template>
