import type { ReportReason } from '~/types/api'

// What somebody can say is wrong, in the words of the buttons. No words of their own: nobody has to
// read them, and nothing is kept that somebody wrote in anger.

const REASONS: Record<ReportReason, string> = {
  unkind: 'Unkind or threatening', offensive: 'Offensive name or words', stranger: 'Nobody knows this person', other: 'Something else',
}
/** Of a day nobody is a stranger. */
export const reasonsFor = (day: boolean) => (Object.keys(REASONS) as ReportReason[]).filter((reason) => !day || reason !== 'stranger').map((reason) => ({ reason, label: REASONS[reason] }))

/** "offensive name or words, something else": for the host, in a sentence. One that is not known yet is something else. */
export function reported(reasons: string[] | undefined): string | null {
  if (!reasons?.length) return null
  const words = reasons.map((reason) => REASONS[reason as ReportReason] ?? REASONS.other)
  return [...new Set(words)].map((text) => text[0]!.toLowerCase() + text.slice(1)).join(', ')
}
