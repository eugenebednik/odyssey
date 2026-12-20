<script setup lang="ts">
import { useInviteShare } from '~/composables/useInviteShare'
import type { Trip } from '~/types/api'

/**
 * The invite, where a trip was just started or a plan just handed over: under the plan, on a
 * phone. Before this, "Start a group trip" there changed its own label and nothing else. The code
 * and the link lived in a panel two screens back, and so did any error.
 */
defineProps<{ trip: Trip | null, error: string | null }>()
const invite = useInviteShare()
</script>

<template>
  <div v-if="error || trip" class="ody-invite-strip" data-test="invite-strip">
    <p v-if="error" class="ody-trip-error" role="alert">{{ error }}</p>
    <template v-if="trip">
      <div class="ody-trip-invite">
        <div class="ody-trip-invite-code">
          <div class="ody-mono ody-trip-invite-label">Invite to {{ trip.name }}</div>
          <div class="ody-trip-code">{{ trip.code }}</div>
        </div>
        <button type="button" class="ody-glowbtn ody-trip-copybtn" data-test="strip-share" @click="invite.share(trip)">
          {{ invite.label.value }}
        </button>
      </div>
      <input
        v-if="invite.showLink.value" class="ody-in-sm ody-trip-linkfield" readonly :value="trip.shareUrl" aria-label="Invite link"
        @focus="invite.selectAll" @click="invite.selectAll"
      >
    </template>
  </div>
</template>
