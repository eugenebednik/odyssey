/**
 * Somebody may come back to read the privacy page and nothing else. What it says is removed "the next
 * time you open Odyssey" is removed then, too. After the page, for which none of it is needed.
 */
export default defineNuxtPlugin(() => {
  setTimeout(() => void import('~/lib/browserDeps').then(({ tidyUp }) => tidyUp(new Date()), () => {}), 1500)
})
