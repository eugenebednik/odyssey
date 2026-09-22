<script setup lang="ts">
import { computed } from 'vue'
import { joinClock, splitClock, stepHour, stepMinute, type Period, type TimeFormat } from '~/utils/time'

// A native <input type="time"> follows the OS locale and cannot be told to be 12- or 24-hour, so
// this is our own: hour and minute fields (type a value, or ↑/↓ — minutes in steps of 5) and, in
// 12-hour mode only, an AM · PM switch. Value in and out is always 24-hour "HH:mm".
const props = defineProps<{ modelValue: string; format: TimeFormat }>()
const emit = defineEmits<{ 'update:modelValue': [value: string] }>()

const parts = computed(() => splitClock(props.modelValue, props.format))
const pad = (n: number) => String(n).padStart(2, '0')
const hourText = computed(() => (props.format === '24h' ? pad(parts.value.hour) : String(parts.value.hour)))

function set(next: string) {
  if (next !== props.modelValue) emit('update:modelValue', next)
}

function onHour(event: Event) {
  const field = event.target as HTMLInputElement
  const typed = Number(field.value.replace(/\D/g, ''))
  // In 12-hour mode "0" and "13+" are not hours; leave the field as it was.
  const valid = field.value.trim() !== '' && (props.format === '24h' ? typed <= 23 : typed >= 1 && typed <= 12)
  if (valid) set(joinClock({ ...parts.value, hour: typed }, props.format))
  field.value = hourText.value
}

function onMinute(event: Event) {
  const field = event.target as HTMLInputElement
  const typed = Number(field.value.replace(/\D/g, ''))
  if (field.value.trim() !== '' && typed <= 59) set(joinClock({ ...parts.value, minute: typed }, props.format))
  field.value = pad(parts.value.minute)
}

function onKey(kind: 'hour' | 'minute', event: KeyboardEvent) {
  const direction = event.key === 'ArrowUp' ? 1 : event.key === 'ArrowDown' ? -1 : 0
  if (!direction) return
  event.preventDefault()
  set(kind === 'hour' ? stepHour(props.modelValue, direction) : stepMinute(props.modelValue, direction))
}

function setPeriod(period: Period) {
  set(joinClock({ ...parts.value, period }, props.format))
}

function selectAll(event: FocusEvent) {
  ;(event.target as HTMLInputElement).select()
}
</script>

<template>
  <div class="ody-timefield" role="group" aria-label="Time" data-test="time-field">
    <div class="ody-in-sm ody-timefield-box">
      <input
        class="ody-timefield-part" data-test="hour" type="text" inputmode="numeric" maxlength="2" autocomplete="off" aria-label="Hour"
        role="spinbutton" :aria-valuenow="parts.hour" :aria-valuemin="format === '24h' ? 0 : 1" :aria-valuemax="format === '24h' ? 23 : 12"
        :value="hourText" @change="onHour" @keydown="onKey('hour', $event)" @focus="selectAll"
      >
      <span aria-hidden="true" style="color: #75798c">:</span>
      <input
        class="ody-timefield-part" data-test="minute" type="text" inputmode="numeric" maxlength="2" autocomplete="off" aria-label="Minute"
        role="spinbutton" :aria-valuenow="parts.minute" aria-valuemin="0" aria-valuemax="59" :value="pad(parts.minute)" @change="onMinute"
        @keydown="onKey('minute', $event)" @focus="selectAll"
      >
    </div>
    <div v-if="format === '12h'" class="ody-seg ody-units" role="group" aria-label="AM or PM" data-test="period">
      <button type="button" data-test="am" :aria-pressed="parts.period === 'AM'" @click="setPeriod('AM')">AM</button>
      <button type="button" data-test="pm" :aria-pressed="parts.period === 'PM'" @click="setPeriod('PM')">PM</button>
    </div>
  </div>
</template>
