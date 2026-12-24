/**
 * Copies a text that may still be on its way. False = the browser refused.
 *
 * Safari only allows it as a direct answer to a press, and a link that has to be made first comes too
 * late for that. It does take a promise at once, and waits for it; so do the others by now.
 */
export async function copyText(text: string | Promise<string>): Promise<boolean> {
  try {
    if (typeof ClipboardItem !== 'undefined' && navigator.clipboard?.write) {
      const blob = Promise.resolve(text).then((words) => new Blob([words], { type: 'text/plain' }))
      // Whether it is waited for is up to the browser; a link that could not be made is told of elsewhere.
      blob.catch(() => {})
      await navigator.clipboard.write([new ClipboardItem({ 'text/plain': blob })])
      return true
    }
  } catch { /* the older way may still work */ }
  try {
    await navigator.clipboard.writeText(await text)
    return true
  } catch {
    return false
  }
}
