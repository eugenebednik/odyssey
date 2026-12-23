// The first screen comes from the server and can be used before its code is there. Until then a few
// lines in the page itself (`EARLY_SCRIPT`, put into the head by nuxt.config) see to three things:
//
//  - what somebody presses is remembered, looks pressed, and is pressed for them once it can do
//    something, and not before that: once. Words that were typed stay in their field; Vue takes them from there.
//  - the server cannot know that this browser keeps a day. The question it sent is covered before it
//    is drawn, until that day is on screen. The code of the other steps, which the page lists as
//    something for later, is then fetched along with the rest instead of after it.
//  - when the code does not arrive, the page says so instead of standing there dead.

interface Early {
  /** The last button that was pressed. Typing after it takes it back. */
  press: HTMLElement | null
  stop: () => void
}
declare global {
  interface Window { __odyssey?: Early }
}

/** On <html> while a kept day is on its way, and once the code is known not to come. */
export const KEPT_CLASS = 'ody-kept'
export const DEAD_CLASS = 'ody-dead'

// Plain old JavaScript, on purpose: nothing compiles it, and it has to run where the rest does not.
// `picks` is all it reads of the day. Whether the day is still to be kept is decided by the app
// (lib/dayStore.ts); one that is over is covered for a moment once, and then gone.
export const EARLY_SCRIPT = `(function (w, d) {
  var root = d.documentElement, off = []
  function on(target, type, run) {
    target.addEventListener(type, run, true)
    off.push(function () { target.removeEventListener(type, run, true) })
  }
  var early = w.__odyssey = { press: null, stop: function () { off.forEach(function (end) { end() }) } }
  function press(button) {
    if (early.press) early.press.removeAttribute('data-early')
    early.press = button
    if (button) button.setAttribute('data-early', '')
  }
  on(d, 'click', function (event) {
    var button = event.target.closest && event.target.closest('button')
    if (!button) return
    event.preventDefault()
    event.stopPropagation()
    press(button)
  })
  on(d, 'submit', function (event) { event.preventDefault() })
  on(d, 'input', function () { press(null) })
  on(w, 'error', function (event) {
    var from = event.target
    if (from && from.tagName === 'SCRIPT' && /\\/_nuxt\\//.test(from.src)) root.classList.add('${DEAD_CLASS}')
  })
  try {
    if (location.pathname === '/' && JSON.parse(localStorage.getItem('odyssey.day')).picks.length > 0) {
      root.classList.add('${KEPT_CLASS}')
      on(d, 'readystatechange', function () {
        var list = d.querySelector('template[data-nuxt-prefetch]')
        if (list) list.content.querySelectorAll('link').forEach(function (link) {
          link.rel = link.as === 'script' ? 'modulepreload' : 'preload'
          d.head.appendChild(link)
        })
      })
    }
  } catch (nothingKept) {}
})(window, document)`

/** The app is there and its first screen drawn: from here on it hears everything itself. */
export function takeOver(): void {
  const early = window.__odyssey
  if (!early) return
  delete window.__odyssey
  early.stop()
  document.documentElement.classList.remove(KEPT_CLASS)
  early.press?.removeAttribute('data-early')
  if (early.press?.isConnected) early.press.click()
}
