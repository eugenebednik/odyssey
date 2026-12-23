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
