<script setup lang="ts">
import { computed, ref } from 'vue'
import AgreeLine from '~/components/AgreeLine.vue'
import { focusFirst } from '~/composables/useFocus'
import { useTripStore } from '~/stores/trip'

// The invitation. It asks for the one thing that is needed, a name, and says before the button what
// joining means. It is shown only when the link leads somewhere.
const props = defineProps<{ code: string }>()
const trips = useTripStore()

const root = ref<HTMLElement | null>(null)
const name = ref(trips.inviteName)
/** Of a trip that is full, or of a line that is down, no name is to blame. */
const nameless = computed(() => trips.error !== null && !name.value.trim())

async function join() {
  if (trips.busy) return
  await trips.join(props.code, name.value)
  if (trips.error) void focusFirst(() => root.value, '#ody-name')
}
</script>

<template>
  <div ref="root" data-test="invite">
    <h1 class="ody-h1" tabindex="-1">A friend invited you to a group trip</h1>
    <p class="ody-sub ody-invite-line">You'll see the plan for the day and where to meet the others. No account needed.</p>
    <form novalidate @submit.prevent="join">
      <label class="ody-label" for="ody-name">Your name, so the others know who joined</label>
      <input
        id="ody-name" v-model="name" class="ody-input" maxlength="40" autocomplete="given-name" enterkeyhint="go" placeholder="For example: Sam" :aria-invalid="nameless || undefined"
        :aria-describedby="trips.error ? 'ody-name-wrong' : undefined" data-test="invite-name" @input="trips.dismissError()"
      >
      <p v-if="trips.error" id="ody-name-wrong" class="ody-wrong" role="alert" data-test="invite-wrong">{{ trips.error }}</p>
      <button type="submit" class="btn glow" :disabled="trips.busy" data-test="join">{{ trips.busy ? 'Joining…' : 'Agree and join' }}</button>
      <AgreeLine by="joining" />
    </form>
    <p class="ody-mut ody-invite-foot">Nobody sees where you are unless you turn that on inside.</p>
  </div>
</template>

<style>
.ody-invite-line { margin: 0.25rem 0 1rem; }
.ody-invite-foot { margin-top: 0.8125rem; }
.ody-label + .ody-input ~ .btn { margin-top: 0.75rem; }
@media (min-width: 700px) and (max-height: 520px) { .ody-invite-line { margin-bottom: 0.625rem; } .ody-invite-foot { margin-top: 0.5rem; } }
</style>
