import type { HoursStatus, HoursWindow, VenueHours } from '~/types/api'
import { formatClock, formatClockRange, hhmmToMinutes, minutesToHhmm, type TimeFormat } from './time'

/** Closes within this many minutes → "closing soon" (design README, State). */
export const CLOSING_SOON_MINUTES = 90

/** The hours bar runs 08:00–24:00. */
export const BAR_START = 8 * 60
export const BAR_END = 24 * 60

export interface DerivedStatus {
  status: HoursStatus
  statusText: string
  /** Status text colour. */
  color: string
  /** Status dot colour. */
  dot: string
  isClosed: boolean
}

const TONES: Record<HoursStatus, { color: string; dot: string }> = {
  open: { color: '#b5abfc', dot: '#9184d9' },
  closing_soon: { color: '#e4c78a', dot: '#e4c78a' },
  closed: { color: '#9397ab', dot: '#595d6c' },
  unknown: { color: '#9397ab', dot: '#595d6c' },
}

function make(status: HoursStatus, statusText: string): DerivedStatus {
  return { status, statusText, ...TONES[status], isClosed: status === 'closed' || status === 'unknown' }
}

interface Span {
  open: number
  close: number
}

/** Windows as minute spans; a close at or before the open rolls past midnight. */
export function toSpans(today: HoursWindow[]): Span[] {
  return today
    .map((w) => {
      const open = hhmmToMinutes(w.open)
      const rawClose = hhmmToMinutes(w.close)
      return { open, close: rawClose <= open ? rawClose + 1440 : rawClose }
    })
    .sort((a, b) => a.open - b.open)
}

/**
 * Re-derives a venue's status for the time the user is planning for, from today's windows.
 * Mirrors the API's rules so moving the time setter never needs a round-trip.
 */
export function deriveStatus(hours: VenueHours, nowMinutes: number, format: TimeFormat = '24h'): DerivedStatus {
  if (hours.alwaysOpen) return make('open', 'Always open')
  if (hours.today.length === 0) {
    return hours.status === 'unknown' ? make('unknown', 'Hours unavailable') : make('closed', 'Closed for today')
  }

  const spans = toSpans(hours.today)
  const current = spans.find((s) => nowMinutes >= s.open && nowMinutes < s.close)
  if (current) {
    // A midnight close reads "24:00" (as the API and the design do), not "00:00".
    const closes = formatClock(current.close === 1440 ? '24:00' : minutesToHhmm(current.close), format)
    return current.close - nowMinutes <= CLOSING_SOON_MINUTES
      ? make('closing_soon', `Closing soon · ${closes}`)
      : make('open', `Open until ${closes}`)
  }

  const next = spans.find((s) => s.open > nowMinutes)
  return next ? make('closed', `Opens ${formatClock(minutesToHhmm(next.open), format)}`) : make('closed', 'Closed for today')
}

/** "10:00–18:00", "Open 24h", "12:00–15:00 · 19:00–23:00", or "—" when unknown. */
export function hoursText(hours: VenueHours, format: TimeFormat = '24h'): string {
  if (hours.alwaysOpen) return 'Open 24h'
  if (hours.today.length === 0) return hours.status === 'unknown' ? '—' : 'Closed'
  return hours.today.map((w) => formatClockRange(w.open, w.close, format)).join(' · ')
}

export interface BarSegment {
  /** Percent from the left edge of the track. */
  left: number
  /** Percent width. */
  width: number
}

const clampPct = (n: number) => Math.min(100, Math.max(0, n))

/** Open windows as segments on the 08:00–24:00 track (clipped to it). */
export function barSegments(hours: VenueHours): BarSegment[] {
  const spans: Span[] = hours.alwaysOpen ? [{ open: 0, close: 1440 }] : toSpans(hours.today)
  const range = BAR_END - BAR_START
  return spans
    .map((s) => {
      const from = Math.max(s.open, BAR_START)
      const to = Math.min(s.close, BAR_END)
      return { left: clampPct(((from - BAR_START) / range) * 100), width: clampPct(((to - from) / range) * 100) }
    })
    .filter((seg) => seg.width > 0)
}

/** Position of the white "now" marker on the track, in percent. */
export function nowMarkerX(nowMinutes: number): number {
  return clampPct(((nowMinutes - BAR_START) / (BAR_END - BAR_START)) * 100)
}
