/** Wall-clock timestamp at the searched location: `YYYY-MM-DDTHH:mm` (no offset). */
export type LocalTime = string

const LOCAL_TIME_RE = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})$/

const pad = (n: number) => String(n).padStart(2, '0')

/** That instant on the wall clock of `timeZone`; without one, on this device's own. */
export function toLocalTime(d: Date, timeZone?: string | null): LocalTime {
  if (!timeZone) return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`
  const parts = new Intl.DateTimeFormat('en-US', {
    // h23, not `hour12: false`: that one calls midnight "24".
    timeZone, hourCycle: 'h23', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit',
  }).formatToParts(d)
  const part = (type: Intl.DateTimeFormatPartTypes) => parts.find((p) => p.type === type)?.value ?? ''
  return `${part('year')}-${part('month')}-${part('day')}T${part('hour')}:${part('minute')}`
}

/** A zone id this browser can tell the time in. An old browser may not know a new id. */
export function isTimeZone(zone: string | null | undefined): zone is string {
  if (!zone) return false
  try {
    new Intl.DateTimeFormat('en-US', { timeZone: zone })
    return true
  } catch {
    return false
  }
}

export function isLocalTime(value: string): value is LocalTime {
  const m = LOCAL_TIME_RE.exec(value)
  if (!m) return false
  const [, y, mo, d, h, mi] = m.map(Number) as [number, number, number, number, number, number]
  if (h > 23 || mi > 59 || mo < 1 || mo > 12) return false
  const probe = new Date(Date.UTC(y, mo - 1, d))
  return probe.getUTCMonth() === mo - 1 && probe.getUTCDate() === d
}

export function datePart(t: LocalTime): string {
  return t.slice(0, 10)
}

export function timePart(t: LocalTime): string {
  return t.slice(11, 16)
}

export function joinLocalTime(date: string, time: string): LocalTime {
  return `${date}T${time}`
}

/** `HH:mm` → minutes since midnight. `24:00` is accepted as 1440. */
export function hhmmToMinutes(hhmm: string): number {
  const [h = '0', m = '0'] = hhmm.split(':')
  return Number(h) * 60 + Number(m)
}

export function minutesToHhmm(minutes: number): string {
  const m = ((Math.round(minutes) % 1440) + 1440) % 1440
  return `${pad(Math.floor(m / 60))}:${pad(m % 60)}`
}

export function minutesOfDay(t: LocalTime): number {
  return hhmmToMinutes(timePart(t))
}

// — 12-hour / 24-hour display. The API and all state stay 24-hour "HH:mm"; only what is shown changes. —

export type TimeFormat = '24h' | '12h'
export type Period = 'AM' | 'PM'

/** "14:05" → "14:05" | "2:05 PM". A midnight close, "24:00", reads "24:00" | "12:00 AM". */
export function formatClock(hhmm: string | null | undefined, format: TimeFormat): string {
  if (!hhmm) return ''
  if (format === '24h') return hhmm
  const [h = 0, m = 0] = hhmm.split(':').map(Number)
  if (!Number.isFinite(h) || !Number.isFinite(m)) return hhmm
  const hour = h % 24
  return `${hour % 12 === 0 ? 12 : hour % 12}:${pad(m)} ${hour < 12 ? 'AM' : 'PM'}`
}

/** "10:00–18:00" → "10:00 AM–6:00 PM". */
export function formatClockRange(open: string, close: string, format: TimeFormat): string {
  return `${formatClock(open, format)}–${formatClock(close, format)}`
}

/**
 * The clock times inside a sentence the API wrote, in the chosen format: the sentence keeps the
 * format that was chosen when it was written. Only the times change, never the words around them.
 */
export function reclock(sentence: string, format: TimeFormat): string {
  return sentence.replace(/\b(\d{1,2}):(\d{2})(?: ([AP])M)?\b/g, (_, h: string, m: string, half: string | undefined, at: number) => {
    const hour = half === undefined ? Number(h) : (Number(h) % 12) + (half === 'P' ? 12 : 0)
    // A place that closes at midnight closes at 24:00, as its card says; 00:00 is this morning.
    const midnightClose = hour === 0 && m === '00' && sentence.slice(0, at).endsWith('Closes at ')
    return formatClock(midnightClose ? '24:00' : `${pad(hour)}:${m}`, format)
  })
}

/** First-run default: locales whose hour cycle is h11 / h12 read 12-hour clocks. */
export function defaultTimeFormat(locale: string | undefined | null): TimeFormat {
  if (!locale) return '24h'
  try {
    const cycle = new Intl.DateTimeFormat(locale, { hour: 'numeric' }).resolvedOptions().hourCycle
    return cycle === 'h11' || cycle === 'h12' ? '12h' : '24h'
  } catch {
    return '24h'
  }
}

export interface ClockParts {
  /** 0–23 in 24h, 1–12 in 12h. */
  hour: number
  minute: number
  period: Period
}

/** A 24-hour "HH:mm" as the fields of the time control in the given format. */
export function splitClock(hhmm: string, format: TimeFormat): ClockParts {
  const [h = 0, m = 0] = hhmm.split(':').map(Number)
  const hour24 = ((Number.isFinite(h) ? h : 0) % 24 + 24) % 24
  const minute = Math.min(59, Math.max(0, Number.isFinite(m) ? m : 0))
  const period: Period = hour24 < 12 ? 'AM' : 'PM'
  return { hour: format === '24h' ? hour24 : hour24 % 12 === 0 ? 12 : hour24 % 12, minute, period }
}

/** The control's fields back to 24-hour "HH:mm". 12 AM → 00, 12 PM → 12. Out-of-range input is clamped. */
export function joinClock(parts: ClockParts, format: TimeFormat): string {
  const minute = Math.min(59, Math.max(0, Math.round(parts.minute) || 0))
  let hour: number
  if (format === '24h') hour = Math.min(23, Math.max(0, Math.round(parts.hour) || 0))
  else {
    const h12 = Math.min(12, Math.max(1, Math.round(parts.hour) || 12))
    hour = (h12 % 12) + (parts.period === 'PM' ? 12 : 0)
  }
  return `${pad(hour)}:${pad(minute)}`
}

/** Arrow keys on the hour: ±1, wrapping round the clock (11 PM + 1 → 12 AM). */
export function stepHour(hhmm: string, direction: 1 | -1): string {
  const [h = 0, m = 0] = hhmm.split(':').map(Number)
  return `${pad((h + direction + 24) % 24)}:${pad(m)}`
}

/** Arrow keys on the minute: to the next multiple of `step`, wrapping within the hour (55 + 5 → 00). */
export function stepMinute(hhmm: string, direction: 1 | -1, step = 5): string {
  const [h = 0, m = 0] = hhmm.split(':').map(Number)
  const next = direction > 0 ? Math.floor(m / step) * step + step : Math.ceil(m / step) * step - step
  return `${pad(h)}:${pad(((next % 60) + 60) % 60)}`
}
