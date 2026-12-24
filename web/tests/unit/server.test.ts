// @vitest-environment node
import { readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { createPinia, setActivePinia } from 'pinia'
import ts from 'typescript'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createSSRApp, type Component } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import { renderToString } from 'vue/server-renderer'
import InfoPage from '~/components/InfoPage.vue'
import PlannerScreen from '~/components/PlannerScreen.vue'
import TripScreen from '~/components/TripScreen.vue'

// One process of the server answers everybody. Two things keep one visitor out of the page of another:
// the server makes the same page for all of them, and nothing is written down where it outlives a request.
// The built server is asked the same questions by tests/built.mjs.

const touched: string[] = []
/** Node has storage of its own: one for all visitors. */
const sharedStorage = new Proxy({}, { get: (_, key) => { touched.push(`localStorage.${String(key)}`); return () => null } })

beforeEach(() => {
  touched.length = 0
  vi.stubGlobal('useRuntimeConfig', () => ({ public: { apiBase: 'http://api.test', googleMapsKey: 'key', googleMapsMapId: '', googleClientId: '', appleServicesId: '' } }))
  vi.stubGlobal('useHead', () => {})
  vi.stubGlobal('localStorage', sharedStorage)
  vi.stubGlobal('sessionStorage', sharedStorage)
  vi.stubGlobal('fetch', (url: string) => { touched.push(`fetch ${url}`); return new Promise(() => {}) })
})
afterEach(() => vi.unstubAllGlobals())

async function visit(page: Component, address: string, props: Record<string, unknown> = {}) {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/:all(.*)*', component: { render: () => null } }] })
  await router.push(address)
  const pinia = createPinia()
  const app = createSSRApp(page, props).use(pinia).use(router)
  setActivePinia(pinia)
  return renderToString(app)
}

describe('the pages the server makes', () => {
  it('the first question is in it, and it is the same for everybody', async () => {
    const pages = await Promise.all(['/', '/?q=ana-at-the-clinic', '/#bo', '/'].map((address) => visit(PlannerScreen, address)))
    expect(pages[0]).toContain('What do you feel like doing?')
    expect(pages[0]).toContain('name="q"')
    expect(new Set(pages).size).toBe(1)
  })

  it('a trip names neither its code nor anybody in it', async () => {
    const [ana, bo] = await Promise.all([visit(TripScreen, '/t/ANAANAAN', { code: 'ANAANAAN' }), visit(TripScreen, '/t/BOBOBOBO', { code: 'BOBOBOBO' })])
    expect(ana).toContain('Opening the trip')
    expect(ana).not.toContain('ANAANAAN')
    expect(bo).toBe(ana)
  })

  it('the texts are the same for everybody', async () => {
    const [first, second] = [await visit(InfoPage, '/privacy', { page: 'privacy' }), await visit(InfoPage, '/privacy?from=ana', { page: 'privacy' })]
    expect(first).toContain('Privacy')
    expect(second).toBe(first)
  })

  it('asks nobody and reads no storage: the one it has would be shared by all', async () => {
    await visit(PlannerScreen, '/')
    await visit(TripScreen, '/t/ANAANAAN', { code: 'ANAANAAN' })
    await visit(InfoPage, '/privacy', { page: 'privacy' })
    expect(touched).toEqual([])
  })
})

/**
 * What stands outside of every component and store, can change, and is there for a reason. Somebody who
 * adds a line answers this first: what would the next visitor see of it, if a server ran that code?
 */
const KNOWN: Record<string, string> = {
  'app/components/AppFrame.vue visited': 'set once mounted, which is in a browser only',
  'app/components/BottomBar.vue shown': 'set once mounted, which is in a browser only',
  'app/components/ShareSheet.vue copied': 'set by a press',
  'app/composables/useFocus.ts pressed': 'set by a press',
  'app/lib/browserDeps.ts clients': 'not on a server: there everybody gets a client of his own',
  'app/lib/browserDeps.ts deviceWatch': 'the location, asked for by a press or a mounted page',
  'app/lib/browserDeps.ts justFound': 'the location, asked for by a press or a mounted page',
  'app/lib/lazy.ts loaders': 'which files there are, the same for everybody',
  'app/utils/pin.ts widths': 'how wide a name is on a map, which only a browser draws',
  'app/utils/pin.ts ruler': 'how wide a name is on a map, which only a browser draws',
}

function outliving(file: string): string[] {
  const text = readFileSync(file, 'utf8')
  // What stands in <script setup> is made anew for each component.
  const code = file.endsWith('.vue') ? /<script lang="ts">([\s\S]*?)<\/script>/.exec(text)?.[1] ?? '' : text
  const found: string[] = []
  for (const statement of ts.createSourceFile(file, code, ts.ScriptTarget.Latest).statements) {
    if (!ts.isVariableStatement(statement)) continue
    const fixed = statement.declarationList.flags & ts.NodeFlags.Const
    for (const { name, initializer: value } of statement.declarationList.declarations) {
      const holds = !fixed || (value !== undefined && (
        ts.isNewExpression(value)
        || (ts.isCallExpression(value) && ts.isIdentifier(value.expression) && /^(ref|shallowRef|reactive|shallowReactive|useState|createPinia)$/.test(value.expression.text))
        || (ts.isArrayLiteralExpression(value) && value.elements.length === 0)
        || (ts.isObjectLiteralExpression(value) && value.properties.length === 0)))
      if (holds && ts.isIdentifier(name)) found.push(`${file} ${name.text}`)
    }
  }
  return found
}

it('nothing outlives a request without a reason', () => {
  const files = ['app', 'server'].flatMap((folder) => (readdirSync(folder, { recursive: true }) as string[]).map((file) => join(folder, file)))
    .filter((file) => /\.(vue|ts)$/.test(file) && !file.endsWith('.d.ts'))
  expect(files.length).toBeGreaterThan(50)
  expect(files.flatMap(outliving).sort()).toEqual(Object.keys(KNOWN).sort())
})
