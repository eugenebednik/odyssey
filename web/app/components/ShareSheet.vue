<script lang="ts">
/** The link on screen is on the clipboard too. The sheet that says so comes after the one that copied it. */
let copied = false
</script>

<script setup lang="ts">
import { computed, ref } from 'vue'
import AppIcon, { type IconName } from '~/components/AppIcon.vue'
import ChoiceSheet from '~/components/ChoiceSheet.vue'
import { useLeaveSheet } from '~/composables/usePages'
import { isTouch } from '~/lib/browserDeps'
import { copyText } from '~/lib/clipboard'
import { isFarFrom } from '~/lib/dayPlan'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'

// What can become of the day: a link, a group trip, a file. `planner.sheet` is `share`, and `sent` for
// a link that is ready. A phone hands the link to its own menu; a computer copies it. A button that
// has to wait is dimmed rather than disabled: a disabled one would lose the focus.
const planner = usePlannerStore()
const trips = useTripStore()
const { follow } = useLeaveSheet()

/** Messages, WhatsApp, Mail: a phone has a menu for this. */
const phone = isTouch() && typeof navigator.share === 'function'
/** What went wrong here. The message strip would say it under the sheet, where nobody can press "Try again". */
const wrong = ref<string | null>(null)
/** A change made a moment ago is still being worked out: what would be sent is the day before it. */
const waits = computed(() => planner.dayWork !== 'none')

/** Takes over what the planner has just said about a link or a file. False = nothing went wrong. */
function failed(): boolean {
  if (!planner.message?.retry) return false
  wrong.value = planner.message.text
  planner.dismissMessage()
  return true
}

// — a link —
const sendText = computed(() => (waits.value ? 'Working out the new times' : planner.linking ? 'Making the link' : 'Send a link'))

async function send() {
  if (waits.value || planner.linking) return
  wrong.value = null
  const made = planner.makeLink()
  // Asked for at once, while the press still counts: see `copyText`.
  const onClipboard = phone ? null : copyText(made.then((link) => link?.url ?? Promise.reject(new Error('no link'))))
  if (!(await made)) return void failed()
  copied = (await onClipboard) === true
  // Closed while it was being made: they have thought better of it.
  if (planner.sheet !== 'share') return
  if (phone) await handOver()
  else planner.openSheet('sent')
}

/** To the phone's own menu. */
async function handOver() {
  const { url, until } = planner.link!
  try {
    await navigator.share({ title: planner.dayTexts?.title, url })
  } catch (err) {
    // They closed the menu again, which is a choice. Anything else: the press was too long ago for
    // this browser, so the link is shown with a button of its own.
    if ((err as DOMException).name !== 'AbortError' && planner.sheet === 'share') planner.openSheet('sent')
    return
  }
  planner.closeSheet()
  planner.tell({ text: `Anyone with the link can see it until ${until}.`, seconds: 10 })
}

const isCopied = ref(copied)
const refused = ref(false)
const sentText = computed(() => {
  if (isCopied.value) return 'Paste it into a message.'
  if (refused.value) return "Your browser doesn't let me copy it. Copy it from here, then paste it into a message."
  return phone ? 'Now choose who gets it.' : 'Copy it, then paste it into a message.'
})
const field = ref<HTMLInputElement | null>(null)
async function copy() {
  isCopied.value = await copyText(planner.link!.url)
  refused.value = !isCopied.value
  // Selected, so that it takes one press more and no aiming.
  if (refused.value) field.value?.focus()
}
const next = computed<{ text: string; icon?: IconName; run: () => unknown }>(() => {
  if (isCopied.value || refused.value) return { text: 'Done', run: planner.closeSheet }
  return phone ? { text: 'Send it', icon: 'share', run: handOver } : { text: 'Copy the link', icon: 'link', run: copy }
})
const selectAll = (event: Event) => (event.target as HTMLInputElement).select()

// — a file —
async function savePdf() {
  if (waits.value || planner.exporting) return
  wrong.value = null
  await planner.savePdf()
  // Closed meanwhile: then the strip says how it went, and has a way to try again.
  const here = planner.sheet === 'share'
  if (planner.message?.retry) return void (here && failed())
  if (here) planner.closeSheet()
  planner.tell({ text: 'Your day is saved as a PDF.', seconds: 6 })
}

// — a trip —
/** The day belongs to the time of the trip that is open. */
const near = computed(() => !!trips.trip && !(planner.day && isFarFrom(planner.day.response.date, { plan: trips.plan, lastDay: trips.trip.lastDay })))
/** Whoever has started a trip goes together already: a second one would leave the others in the first. */
const hosted = computed(() => (near.value && trips.trip!.youAreHost && trips.running?.code === trips.trip!.code ? `/t/${encodeURIComponent(trips.running.code)}` : null))
/** Their trip is over, and with this day it goes on. */
const goesOn = computed(() => near.value && trips.canGoOn && !!planner.day && planner.day.response.date > trips.trip!.lastDay!)
async function sendOn() {
  if (waits.value || trips.busy || trips.sendingDay) return
  wrong.value = null
  const sent = await trips.sendDay()
  // Closed meanwhile: then the strip says how it went.
  if (planner.sheet !== 'share') return
  if (sent) return planner.closeSheet()
  if (trips.error) wrong.value = `That didn't work. ${trips.error}`
  trips.dismissError()
}
function goTogether() {
  if (!waits.value) planner.openSheet(trips.isSignedIn ? 'tripName' : 'signIn')
}
</script>

<template>
  <ChoiceSheet v-if="planner.sheet === 'share'" title="Share this day">
    <p class="ody-sub">A link shows the stops and times for 30 days. It never shows where you start.</p>
    <p v-if="wrong" class="ody-wrong" data-test="share-wrong">{{ wrong }}</p>
    <button type="button" class="btn glow ody-send" :aria-disabled="waits || planner.linking" data-test="send-link" @click="send"><AppIcon name="link" />{{ sendText }}</button>
    <ul class="ody-list">
      <li v-if="hosted">
        <a :href="hosted" class="ody-list-row" data-test="open-trip" @click="follow($event, hosted)">
          <AppIcon name="group" /><span>Open your group trip<small>{{ trips.running!.name }}</small></span><AppIcon name="forward" small />
        </a>
      </li>
      <li v-if="goesOn">
        <button type="button" class="ody-list-row" :aria-disabled="waits || trips.busy || trips.sendingDay" data-test="send-on" @click="sendOn">
          <AppIcon name="group" />
          <span>Send it to {{ trips.trip!.name }}<small>{{ trips.sendingDay ? 'Sending the new day.' : 'The trip goes on with the same people.' }}</small></span>
          <AppIcon name="forward" small />
        </button>
      </li>
      <li v-if="!hosted">
        <button type="button" class="ody-list-row" :aria-disabled="waits" data-test="go-together" @click="goTogether">
          <AppIcon name="group" />
          <span>Go together as a group<small v-if="goesOn">Starts a new trip with a new link.</small><small v-else>Everyone sees this day and, if they want, each other on the map.{{ trips.isSignedIn ? '' : " You sign in, they don't." }}</small></span>
          <AppIcon name="forward" small />
        </button>
      </li>
      <li>
        <button type="button" class="ody-list-row" :aria-disabled="waits || planner.exporting" data-test="save-pdf" @click="savePdf">
          <AppIcon name="file" />
          <span>Save as PDF<small>{{ planner.exporting ? 'Making it. This takes a few seconds.' : 'To print, or to read without a signal.' }}</small></span>
          <AppIcon name="forward" small />
        </button>
      </li>
    </ul>
  </ChoiceSheet>

  <ChoiceSheet v-else :title="isCopied ? 'The link is copied' : 'Your link is ready'">
    <p class="ody-sub" data-test="sent-text">{{ sentText }} It works until {{ planner.link?.until }}.</p>
    <input ref="field" class="ody-input ody-sent" readonly :value="planner.link?.url" aria-label="Link to your day" data-test="link" @focus="selectAll" @click="selectAll">
    <template #foot>
      <button type="button" class="btn glow" data-test="sent-next" @click="next.run()"><AppIcon v-if="next.icon" :name="next.icon" />{{ next.text }}</button>
    </template>
  </ChoiceSheet>
</template>

<style>
.ody-send { margin: 0.875rem 0 0.75rem; }
.ody-list-row[aria-disabled="true"] { opacity: 0.6; cursor: default; }
.ody-sent { margin: 0.75rem 0 0.25rem; }
</style>
