<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import AppIcon from '~/components/AppIcon.vue'
import ChoiceSheet from '~/components/ChoiceSheet.vue'
import SignInButtons from '~/components/SignInButtons.vue'
import { focusFirst } from '~/composables/useFocus'
import { useLeaveSheet } from '~/composables/usePages'
import { askApple, loadApple } from '~/lib/appleSignIn'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'
import type { AppleConfirmation, Trip } from '~/types/api'
import type { TimeFormat } from '~/utils/time'
import { datePart, monthDay, toLocalTime } from '~/utils/time'
import { plural, type TemperatureUnit, type Units } from '~/utils/format'

// The menu, and "Delete my account" behind it (`planner.sheet` is menu or deleteAccount). Everything
// that is needed once or never is here, so that it is on no other screen.
const planner = usePlannerStore()
const trips = useTripStore()
const config = useRuntimeConfig()
const { follow } = useLeaveSheet()

/** How an app is taken off the list, in Apple's own words. */
const APPLE_LIST = 'https://support.apple.com/en-us/102571'
const PAGES = [['/about', 'How it works'], ['/privacy', 'Privacy'], ['/cookies', 'Cookies'], ['/legal', 'Terms']] as const
const root = ref<HTMLElement | null>(null)

/** Not the one that is on screen under the menu: its line would lead nowhere. */
const others = computed(() => trips.trips.filter((trip) => !(trips.viewing && trip.code === trips.trip?.code)))
const left = computed(() => (trips.left && !trips.trips.some((trip) => trip.code === trips.left!.code) ? trips.left : null))
/** The last day is a date at the place. A trip without one goes on until it is deleted. */
const until = (trip: Trip) => monthDay(trip.lastDay ?? datePart(toLocalTime(new Date(trip.expiresAt))))
const pageOf = (code: string) => `/t/${encodeURIComponent(code)}`

const PROVIDER = { apple: 'Apple', google: 'Google' }

// What a failed sign-in or a trip said earlier is old by now.
onMounted(() => {
  trips.dismissError()
  // The trips as they are now, also when they were asked for before.
  const known = trips.account !== null
  void trips.start().then(() => (known ? trips.loadMyTrips() : undefined))
})
onBeforeUnmount(() => trips.dismissError())
// The buttons are gone, and with them the focus. Whoever was signed in already never saw them.
const wasSignedIn = trips.isSignedIn
watch(() => trips.account, (account) => {
  if (!account || wasSignedIn) return
  planner.announcement = `You are signed in as ${account.displayName}.`
  void focusFirst(() => root.value, '#ody-account')
})

function signOut() {
  const inTrip = trips.trip !== null
  trips.signOut()
  planner.tell({ text: inTrip ? 'You are signed out. Your group trip is closed in this browser.' : 'You are signed out.', seconds: 6 })
}

/** Apple is asked first, where the API can end the sign-in there with the answer. */
const apple = computed(() => (trips.confirmsWithApple && config.public.appleServicesId ? config.public.appleServicesId : null))
/** Its window has to open inside the press itself, so its script is fetched before. */
watch([() => planner.sheet, apple], ([sheet, id]) => {
  if (sheet === 'deleteAccount' && id) loadApple().catch(() => {})
}, { immediate: true })
const asking = ref(false)
const problem = ref<string | null>(null)
async function deleteAccount() {
  if (trips.busy || asking.value) return
  problem.value = null
  let confirmation: AppleConfirmation | undefined
  // Without its script there is nobody to ask, and that must not keep anybody from deleting their account.
  if (apple.value && window.AppleID) {
    asking.value = true
    try {
      const answer = await askApple(apple.value)
      // Apple's window was closed: they have thought better of it.
      if (!answer) return
      if (answer.code) confirmation = { authorizationCode: answer.code, identityToken: answer.idToken }
    } catch (error) {
      problem.value = (error as Error).message
      return
    } finally {
      asking.value = false
    }
  }
  const ended = await trips.deleteAccount(confirmation)
  if (ended === true) planner.tell({ text: 'Your account is deleted.', seconds: 6 })
  // Said until it is dealt with: only they can do it, and nothing here reminds them of it again.
  if (ended === false) {
    planner.tell({
      text: 'Your account is deleted. Apple may still list Odyssey among your apps.', seconds: null,
      action: { label: 'Take it off there', run: () => void window.open(APPLE_LIST, '_blank', 'noopener') },
    })
  }
}

interface Setting { name: string; value: string; choices: [value: string, label: string, spoken: string][]; set: (value: string) => void }
const settings = computed<Setting[]>(() => [
  { name: 'Distance', value: planner.units, choices: [['imperial', 'Miles', 'Miles'], ['metric', 'Km', 'Kilometres']], set: (v) => planner.setUnits(v as Units) },
  { name: 'Temperature', value: planner.temperatureUnit, choices: [['f', '°F', 'Fahrenheit'], ['c', '°C', 'Celsius']], set: (v) => planner.setTemperatureUnit(v as TemperatureUnit) },
  { name: 'Clock', value: planner.timeFormat, choices: [['12h', '1:30 PM', '12 hours, 1:30 PM'], ['24h', '13:30', '24 hours, 13:30']], set: (v) => planner.setTimeFormat(v as TimeFormat) },
])
</script>

<template>
  <ChoiceSheet v-if="planner.sheet !== 'deleteAccount'" title="Menu">
    <div ref="root" class="ody-menu-groups">
      <section v-if="others.length > 0 || trips.alsoIn.length > 0 || left" class="ody-group" data-test="menu-trips">
        <h3 class="ody-h3">Your group trips</h3>
        <ul class="ody-list">
          <li v-for="trip in others" :key="trip.code">
            <a :href="pageOf(trip.code)" class="ody-list-row" data-test="menu-trip" @click="follow($event, pageOf(trip.code))">
              <AppIcon name="group" /><span>{{ trip.name }}<small>{{ trips.isOver(trip) ? 'Over' : `${plural(trip.members.length, 'person', 'people')}, until ${until(trip)}` }}</small></span><AppIcon name="forward" small />
            </a>
          </li>
          <li v-for="trip in trips.alsoIn" :key="trip.code">
            <a :href="pageOf(trip.code)" class="ody-list-row" data-test="menu-also-in" @click="follow($event, pageOf(trip.code))">
              <AppIcon name="group" /><span>{{ trip.name }}<small>You're in this trip.</small></span><AppIcon name="forward" small />
            </a>
          </li>
          <li v-if="left">
            <a :href="pageOf(left.code)" class="ody-list-row" data-test="menu-left" @click="follow($event, pageOf(left.code))">
              <AppIcon name="group" /><span>{{ left.name }}<small>You left this trip. You can join again.</small></span><AppIcon name="forward" small />
            </a>
          </li>
        </ul>
      </section>

      <section v-if="planner.keptUntil" class="ody-group" data-test="menu-day">
        <h3 class="ody-h3">Your day</h3>
        <p class="ody-sub">
          Kept in this browser until {{ planner.keptUntil }}. <button type="button" class="ody-inline" data-test="menu-clear-day" @click="planner.clearDay()">Clear my day</button>
        </p>
      </section>

      <section v-if="trips.isSignedIn" class="ody-group" data-test="menu-account">
        <h3 id="ody-account" class="ody-h3" tabindex="-1">Your account</h3>
        <p class="ody-sub">{{ trips.account ? `${trips.account.displayName}, signed in with ${PROVIDER[trips.account.provider]}` : 'You are signed in.' }}</p>
        <div class="ody-account">
          <button type="button" class="ody-link" data-test="sign-out" @click="signOut">Sign out</button>
          <p v-if="planner.keptUntil" class="ody-mut">This also clears the day kept in this browser.</p>
          <button v-if="trips.account" type="button" class="ody-link" data-test="delete-account" @click="planner.openSheet('deleteAccount')">Delete my account</button>
        </div>
      </section>
      <section v-else class="ody-group" data-test="menu-sign-in">
        <h3 class="ody-h3">Sign in</h3>
        <p class="ody-sub ody-menu-why">Only needed to start a group trip.</p>
        <SignInButtons />
      </section>

      <section class="ody-group">
        <h3 class="ody-h3">Units and clock</h3>
        <div v-for="setting in settings" :key="setting.name" class="ody-setting" role="group" :aria-label="setting.name" :data-test="`setting-${setting.name.toLowerCase()}`">
          <span aria-hidden="true">{{ setting.name }}</span>
          <span class="ody-either">
            <button
              v-for="[value, label, spoken] in setting.choices" :key="value" type="button" :aria-pressed="setting.value === value" :aria-label="spoken" @click="setting.set(value)"
            >{{ label }}</button>
          </span>
        </div>
      </section>

      <section class="ody-group">
        <h3 class="ody-h3">About Odyssey</h3>
        <ul class="ody-list ody-menu-pages">
          <li v-for="[to, name] in PAGES" :key="to"><a :href="to" class="ody-list-row" data-test="menu-page" @click="follow($event, to)"><span>{{ name }}</span><AppIcon name="forward" small /></a></li>
        </ul>
      </section>
    </div>
  </ChoiceSheet>

  <ChoiceSheet v-else title="Delete your account?">
    <p class="ody-sub">Your account and the trips you started are deleted at once, and you leave the trips you joined. This can't be undone.</p>
    <p v-if="planner.keptUntil" class="ody-sub ody-menu-also">This also clears the day kept in this browser.</p>
    <p v-if="apple" class="ody-sub ody-menu-also" data-test="apple-asks">Apple asks you first whether it's you.</p>
    <p v-if="trips.error || problem" class="ody-wrong" role="alert" data-test="delete-wrong">Your account is still there. {{ trips.error ?? problem }}</p>
    <template #foot>
      <button type="button" class="btn" data-test="keep-account" @click="planner.closeSheet()">Keep my account</button>
      <button type="button" class="btn is-danger" :aria-disabled="trips.busy || asking || undefined" data-test="delete-it" @click="deleteAccount">{{ asking ? 'Waiting for Apple…' : 'Delete it' }}</button>
    </template>
  </ChoiceSheet>
</template>

<style>
.ody-menu-groups .ody-h3 { margin-top: 0; }
.ody-menu-groups > .ody-group + .ody-group { margin-top: 1.375rem; }
.ody-menu-groups > .ody-group:first-child { margin-top: 0.25rem; }
#ody-account:focus { outline: none; }
.ody-menu-why { margin-bottom: 0.625rem; }
.ody-menu-also { margin-top: 0.5rem; }
.ody-account .ody-link { padding: 0; }
.ody-account > .ody-link { display: flex; }
.ody-account > .ody-mut { margin-top: -0.375rem; padding-bottom: 0.25rem; }
.ody-setting { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 0.25rem 0.75rem; min-height: 3.125rem; padding: 0.1875rem 0; }
.ody-setting + .ody-setting { border-top: 1px solid var(--ody-hair); }
.ody-either { display: flex; padding: 2px; border-radius: 12px; box-shadow: inset 0 0 0 1px rgba(233, 233, 237, 0.14); }
.ody-either > button { min-width: 3.75rem; min-height: 2.75rem; padding: 0 0.6875rem; border-radius: 10px; font-size: 0.875rem; color: var(--ody-text-3); text-align: center; }
.ody-either > button:hover { color: var(--ody-text); }
.ody-either > button[aria-pressed="true"] { background: rgba(145, 132, 217, 0.18); color: var(--ody-accent-300); box-shadow: inset 0 0 0 1px var(--ody-accent); }
.ody-menu-pages .ody-list-row { min-height: 2.9375rem; }
</style>
