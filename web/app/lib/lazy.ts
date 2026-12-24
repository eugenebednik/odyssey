import { defineAsyncComponent, h, type Component } from 'vue'

// Parts of the page that the first question does not need. Their code is fetched after it, before
// they are wanted (`fetchAhead`); if it is wanted sooner, a line says that something is on its way.

type Loader = () => Promise<{ default: Component }>

const Waiting = { render: () => h('div', { class: 'ody-busy', role: 'status', 'aria-label': 'Loading' }) }

/** Also after a new version of the site went live: the files of the old one are gone. */
const NotLoaded = {
  render: () => h('div', { class: 'ody-problem', role: 'alert' }, [
    h('h1', { class: 'ody-h2', tabindex: -1 }, "This part of Odyssey didn't load"),
    h('p', 'Check your connection, then load the page again. Your day is still here afterwards.'),
    h('button', { type: 'button', class: 'btn', onClick: () => window.location.reload() }, 'Load it again'),
  ]),
}

const Nothing = { render: () => null }

/** Which files there are, not who has fetched them: the same for every visitor. */
const loaders: Loader[] = []

/** `quiet`: nothing is said about it, neither that it is on its way nor that it did not come. */
export function lazy<T extends Component>(loader: () => Promise<{ default: T }>, { quiet = false } = {}): T {
  loaders.push(loader)
  return defineAsyncComponent({
    loader,
    delay: 150,
    ...(quiet ? { errorComponent: Nothing } : { loadingComponent: Waiting, errorComponent: NotLoaded }),
    onError: (_error, retry, fail, attempts) => {
      if (attempts > 3) fail()
      else setTimeout(retry, 400 * attempts)
    },
  }) as T
}

/** Called when somebody starts to type or the page has nothing else to do. It fails in silence: `lazy` asks again. */
export function fetchAhead(): void {
  for (const load of loaders) void load().catch(() => {})
}
