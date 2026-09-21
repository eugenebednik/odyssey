/** Wall-clock timestamp at the searched location: `YYYY-MM-DDTHH:mm` (no offset). */
export type LocalTime = string

const LOCAL_TIME_RE = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})$/

const pad = (n: number) => String(n).padStart(2, '0')

export function toLocalTime(d: Date): LocalTime {
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`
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
