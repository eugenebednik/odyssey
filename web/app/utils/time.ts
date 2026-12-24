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

/** The zone this device is in. */
export const deviceZone = () => new Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC'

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

// — Dates are counted as calendar days, never as 24 hours of a clock: on the two nights a year
//   the clocks change, a day is 23 or 25 hours long. —

/** Days since 1970-01-01, so that dates can be counted on from. */
export function dayNumber(date: string): number {
  const [y = 1970, m = 1, d = 1] = date.split('-').map(Number)
  return Math.round(Date.UTC(y, m - 1, d) / 86_400_000)
}

export function addDays(date: string, days: number): string {
  return new Date((dayNumber(date) + days) * 86_400_000).toISOString().slice(0, 10)
}

/** 1 = Monday to 7 = Sunday, as in the API's `usual` hours. */
export function weekdayOf(date: string): number {
  return ((dayNumber(date) + 3) % 7 + 7) % 7 + 1 // 1970-01-01 was a Thursday
}

const WEEKDAYS = ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday']
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']

export function weekdayName(date: string): string {
  return WEEKDAYS[weekdayOf(date) - 1]!
}

/** "Dec 23" */
export function monthDay(date: string): string {
  const [, m = 1, d = 1] = date.split('-').map(Number)
  return `${MONTHS[m - 1]} ${d}`
}

/** "Wed, Dec 23" */
export function formatDate(date: string): string {
  return `${weekdayName(date).slice(0, 3)}, ${monthDay(date)}`
}

// — The choices behind "When", all by the clock at the place. —

/** "This evening": 6 PM; from 5 PM on it means 8:30 PM; from 8 PM on there is none left. */
export function thisEvening(now: LocalTime): LocalTime | null {
  const at = minutesOfDay(now)
  if (at >= 20 * 60) return null
  return joinLocalTime(datePart(now), at < 17 * 60 ? '18:00' : '20:30')
}

export function tomorrowMorning(now: LocalTime): LocalTime {
  return joinLocalTime(addDays(datePart(now), 1), '10:00')
}

/** Where the fields of "Another day or time" start. */
export function anotherTime(now: LocalTime): LocalTime {
  return joinLocalTime(addDays(datePart(now), 1), '11:00')
}

/** Over already, so there is nothing to look for then. This very minute is not. */
export function hasPassed(time: LocalTime, now: LocalTime): boolean {
  return time < now
}

// — 12-hour / 24-hour display. The API and all state stay 24-hour "HH:mm"; only what is shown changes. —

export type TimeFormat = '24h' | '12h'

/** Between the number and AM / PM: the two never end up on different lines. */
const NBSP = '\u00a0'

/** "14:05" → "14:05" | "2:05 PM", "18:00" → "18:00" | "6 PM". A midnight close, "24:00", reads "24:00" | "12 AM". */
export function formatClock(hhmm: string | null | undefined, format: TimeFormat): string {
  if (!hhmm) return ''
  if (format === '24h') return hhmm
  const [h = 0, m = 0] = hhmm.split(':').map(Number)
  if (!Number.isFinite(h) || !Number.isFinite(m)) return hhmm
  const hour = h % 24
  return `${hour % 12 === 0 ? 12 : hour % 12}${m === 0 ? '' : `:${pad(m)}`}${NBSP}${hour < 12 ? 'AM' : 'PM'}`
}

/** "12:51 – 1:36 PM"; "11 AM – 1 PM" when the halves of the day differ; "12:51 – 13:36". */
export function formatClockRange(from: string, to: string, format: TimeFormat): string {
  const start = formatClock(from, format)
  const end = formatClock(to, format)
  const shared = format === '12h' && start.slice(-3) === end.slice(-3)
  return `${shared ? start.slice(0, -3) : start} – ${end}`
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
