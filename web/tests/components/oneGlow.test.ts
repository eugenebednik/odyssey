import { readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'
import { componentOf, SCREENS } from './everyScreen'
import { glowing, openPage } from './page'

// One clear next action at a time: on no screen do two things ask to be pressed. Add a screen to
// `everyScreen.ts`, and it is checked here.
describe('every screen', () => {
  it.each(SCREENS.map((screen) => [screen.name, screen] as const))('%s: one thing to do next', async (_, screen) => {
    const page = await openPage(componentOf(screen), screen.options, screen.props)
    await screen.open(page)
    await page.settle()

    const glows = glowing(page)
    expect(glows.length, `glowing: ${glows.join(' | ')}`).toBeLessThanOrEqual(1)
    if (screen.glow === null) expect(glows).toEqual([])
    else expect(glows[0]).toMatch(new RegExp(`^${screen.glow}`))
    // It says what it is, once, and it can be read out from there.
    expect(page.view.findAll('h1')).toHaveLength(1)
    expect(page.view.findAll('[role="dialog"]').length).toBeLessThanOrEqual(1)
  })
})

/** Every rule of the site's styles: [file, selector, what it says]. */
function rules(): [string, string, string][] {
  const files = (readdirSync('app', { recursive: true }) as string[]).filter((file) => /\.(vue|css)$/.test(file)).map((file) => join('app', file))
  return files.flatMap((file) => {
    const text = readFileSync(file, 'utf8')
    const css = (file.endsWith('.css') ? text : [...text.matchAll(/<style>([\s\S]*?)<\/style>/g)].map((m) => m[1]).join('\n')).replace(/\/\*[\s\S]*?\*\//g, '')
    return [...css.matchAll(/([^{}]+)\{([^{}]*)\}/g)].map((m): [string, string, string] => [file, m[1]!.trim(), m[2]!])
  })
}

// A halo looks like something to press. The step on screen, the numbers of the stops and the mark of
// Odyssey have the colour as a line.
it('nothing but the next thing to press has a halo', () => {
  // A blur of the accent colour outside of its box: "0 0 22px rgba(145, 132, 217, ...)", not "inset 0 0 ..." or "0 0 0 1px ...".
  const halo = /(?:^|,)\s*0 0 [1-9]\d*px (?:-?\d+px )?(?:rgba\(145, 132, 217|var\(--ody-accent)/
  const shining = rules().filter(([, , says]) => halo.test(/box-shadow:([^;]*)/.exec(says)?.[1] ?? ''))
  expect(shining.map(([file, selector]) => `${file} ${selector}`)).toEqual(['app/components/PlaceRow.vue .ody-add.glow', 'app/assets/css/odyssey.css .btn.glow'])
})
