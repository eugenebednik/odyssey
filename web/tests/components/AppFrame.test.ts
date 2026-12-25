import { mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import { defineComponent, h, ref } from 'vue'
import AppFrame from '~/components/AppFrame.vue'
import PlannerScreen from '~/components/PlannerScreen.vue'
import MapCanvas from '~/components/MapCanvas.vue'
import SheetHandle from '~/components/SheetHandle.vue'
import TripScreen from '~/components/TripScreen.vue'
import { makeResponse, makeTrip, MARKET, SOHO } from '../fixtures'
import { focused, openPage, say, withList, words } from './page'

/** Two places picked, and the day of them on screen. */
async function withDay(options = {}) {
  const page = await withList(await openPage(PlannerScreen, options))
  await page.press('add', 0)
  await page.press('add', 1)
  await page.press('main')
  return page
}

describe('the three steps', () => {
  it('are words until they can be opened', async () => {
    const page = await openPage(PlannerScreen)
    expect([1, 2, 3].map((n) => page.find(`step-${n}`).element.nodeName)).toEqual(['SPAN', 'SPAN', 'SPAN'])
    expect(page.find('step-1').attributes('aria-current')).toBe('step')
    await withList(page)
    expect(page.find('step-1').element.nodeName).toBe('BUTTON')
    expect(words(page.find('step-1'))).toBe('Step 1, done: Say it')
    expect(page.find('step-3').element.nodeName).toBe('SPAN')
  })

  it('lead there and back, and nothing is asked again', async () => {
    const page = await withDay()
    const asked = page.asked.length
    await page.press('step-2')
    expect(page.planner.screen).toBe('pick')
    expect(page.find('main').text()).toBe('Back to my day')
    await page.press('step-3')
    await focused('Your day')
    await page.press('step-1')
    expect(page.view.get('h1').text()).toBe('What else do you feel like?')
    expect(page.asked).toHaveLength(asked)
  })
})

describe('Back', () => {
  it('goes through all that was on screen, one step at a time, and then leaves', async () => {
    const page = await withList(await openPage(PlannerScreen))
    await page.press('add', 0)
    await page.press('add', 1)
    page.answers['/v1/venues/search'] = makeResponse([MARKET])
    await say(page, 'lunch')
    await page.press('main')
    await page.press('cell-when')
    const seen: string[] = []
    do seen.push(`${page.find('sheet').exists() ? 'sheet over ' : ''}${page.view.get('h1').text()}`)
    while (await page.back())
    expect(seen).toEqual(['sheet over Your day', 'Your day', '1 place near SoHo', '3 places near SoHo', 'What else do you feel like?'])
    expect(page.planner.picks).toHaveLength(2)
  })

  it('closes an open row before it leaves the list', async () => {
    const page = await withList(await openPage(PlannerScreen))
    await page.press('row-open', 1)
    await page.back()
    expect(page.find('row-more').exists()).toBe(false)
    expect(page.planner.screen).toBe('pick')
  })

  it('never writes where somebody is into an entry or an address', async () => {
    const pushed = vi.spyOn(History.prototype, 'pushState')
    const page = await withDay()
    await page.press('cell-when')
    const trail = JSON.stringify((window.history as unknown as { entries: unknown }).entries)
    expect(trail).not.toContain(String(SOHO.lat))
    expect(trail).not.toMatch(/-?\d+\.\d{3,}/)
    expect(trail).not.toContain('museums')
    expect(pushed).not.toHaveBeenCalled()
  })
})

describe('Escape', () => {
  it('is for what lies over the screen, and for nothing else', async () => {
    const page = await withList(await openPage(PlannerScreen))
    const escape = async () => {
      window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', cancelable: true }))
      await page.settle()
    }
    await page.press('row-open', 0)
    await escape()
    expect(page.find('row-more').exists()).toBe(false)
    expect(document.activeElement?.closest('[data-row]')?.getAttribute('data-row')).toBe(page.planner.rows[0]!.venue.id)
    await escape()
    expect(page.planner.screen).toBe('pick')
  })
})

describe('the message', () => {
  it('has the way back, which puts the focus on what is back', async () => {
    const page = await withDay()
    const { id, name } = page.planner.stopRows[0]!.stop
    page.planner.removeStop(id)
    await page.settle()
    expect(page.find('message').text()).toContain(`${name} removed.`)
    await page.press('undo')
    expect(page.planner.stopRows.map((row) => row.stop.id)).toContain(id)
    // On its button: a browser gives a list item no focus, though happy-dom does.
    expect(document.activeElement?.nodeName).toBe('BUTTON')
    expect(document.activeElement?.closest('[data-stop]')?.getAttribute('data-stop')).toBe(id)
    expect(page.find('message').exists()).toBe(false)
  })

  it('aMessageAboutTheDayStaysOnTheSteps', async () => {
    const page = await openPage(TripScreen, { stored: { 'odyssey.trip.K7M2PQ4T': 'pass' }, answers: { '/v1/trips/K7M2PQ4T': { trip: makeTrip({ youAreHost: false }) } } }, { code: 'K7M2PQ4T' })
    page.planner.tell({ text: "That change didn't work.", seconds: null, own: true })
    await page.settle()
    expect(page.find('message').exists()).toBe(false)
    // What is about the trip, or about anything else, is said there.
    page.planner.tell({ text: 'Ben joined the trip.', seconds: null })
    await page.settle()
    expect(words(page.find('message'))).toBe('Ben joined the trip.')
  })

  it('is read out once, by the page', async () => {
    const page = await withList(await openPage(PlannerScreen))
    page.planner.tell({ text: 'Link copied.', seconds: 5 })
    await page.settle()
    expect(page.find('message').text()).toBe('Link copied.')
    expect(page.find('announcement').text()).toBe('Link copied.')
    expect(page.find('message').attributes('role')).toBeUndefined()
    expect(page.view.findAll('[aria-live]')).toHaveLength(1)
  })
})

describe('opening the site again', () => {
  it('with a day: the day at once, and no question before it', async () => {
    const page = await withDay()
    const kept = localStorage.getItem('odyssey.day')!
    page.view.unmount()
    localStorage.setItem('odyssey.day', kept)
    const again = await openPage(PlannerScreen)
    expect(again.view.get('h1').text()).toBe('Your day')
    expect(again.asked.map((a) => a.what)).not.toContain('POST /v1/plans')
    expect(again.asked.map((a) => a.what)).not.toContain('POST /v1/venues/search')
  })
})

it('a computer has the field ready for typing, a phone does not open its keyboard', async () => {
  const desk = await openPage(PlannerScreen, { wide: true })
  await focused('words')
  desk.view.unmount()
  // It is not the first page since the site was opened, so the focus is on what it says.
  await openPage(PlannerScreen)
  await focused('What do you feel like doing?')
})

it('a page that was closed leaves the focus alone, whatever it was still waiting for', async () => {
  const step = ref('one')
  const Slow = defineComponent(() => () => h(AppFrame, { shape: 'sheet', step: step.value }, () => (step.value === 'one' ? h('h1', 'One') : h('p', 'On its way'))))
  const page = await openPage(Slow)
  step.value = 'two'
  await page.settle()
  page.view.unmount()
  const looked = vi.spyOn(document, 'activeElement', 'get')
  await new Promise((resolve) => setTimeout(resolve, 120))
  expect(looked).not.toHaveBeenCalled()
})

describe('the handle of the sheet', () => {
  const heights = () => ({ map: 230, half: 560, full: 770 })
  const handle = (size: 'map' | 'half' | 'full') => mount({ render: () => h(SheetHandle, { size, heights }) }).getComponent(SheetHandle)
  const drag = async (el: ReturnType<typeof handle>, ys: number[], ms = 200) => {
    const at = (type: string, y: number, i: number) => {
      const event = new MouseEvent(type, { clientY: y, button: 0, bubbles: true })
      Object.defineProperty(event, 'timeStamp', { value: i * ms })
      el.element.dispatchEvent(event)
    }
    ys.forEach((y, i) => at(i === 0 ? 'pointerdown' : 'pointermove', y, i))
    at('pointerup', ys.at(-1)!, ys.length)
  }

  it('a tap goes between half and all of it, and says so', async () => {
    const half = handle('half')
    expect(half.attributes()).toMatchObject({ 'aria-label': 'Show more of the list', 'aria-expanded': 'false' })
    await half.trigger('click')
    expect(half.emitted('size')).toEqual([['full']])
    const full = handle('full')
    expect(full.attributes('aria-label')).toBe('Show the map')
    await full.trigger('click')
    expect(full.emitted('size')).toEqual([['half']])
  })

  it('follows the finger, and stays at the nearest height', async () => {
    const el = handle('half')
    await drag(el, [300, 400, 560])
    expect(el.emitted('drag')).toEqual([[460], [300], [null]])
    expect(el.emitted('size')).toEqual([['map']])
  })

  it('never gets higher or lower than it can stand', async () => {
    const el = handle('half')
    await drag(el, [300, -900, 2000])
    expect(el.emitted('drag')).toEqual([[770], [230], [null]])
  })

  it('goes on when it is thrown', async () => {
    const el = handle('half')
    await drag(el, [300, 290, 260], 20)
    expect(el.emitted('size')).toEqual([['full']])
  })

  it('an unsteady finger is still a tap', async () => {
    const el = handle('half')
    await drag(el, [300, 303])
    await el.trigger('click')
    expect(el.emitted('drag')).toBeUndefined()
    expect(el.emitted('size')).toEqual([['full']])
  })
})

describe('where a step begins', () => {
  const steps = async (scrolls: 'panel' | 'column') => {
    const page = await withDay()
    const body = page.view.get('.ody-body').element as HTMLElement
    const column = page.view.get('.ody-column').element as HTMLElement
    // As the style sheet has it: in a window up to 400 px high all of the column scrolls.
    body.style.overflowY = scrolls === 'column' ? 'visible' : 'auto'
    return { page, box: scrolls === 'column' ? column : body }
  }

  it.each(['panel', 'column'] as const)('at its top, and where it was when it is on screen again, when the %s scrolls', async (scrolls) => {
    const { page, box } = await steps(scrolls)
    box.scrollTop = 470
    await page.press('add-place')
    expect([page.planner.screen, box.scrollTop]).toEqual(['pick', 0])
    box.scrollTop = 120
    await page.press('main')
    expect([page.planner.screen, box.scrollTop]).toEqual(['day', 470])
    await page.press('add-place')
    expect(box.scrollTop).toBe(120)
    await say(page, 'lunch')
    expect(box.scrollTop).toBe(0)
  })
})

describe('the free part of the map', () => {
  it('is measured again when the finger lets go of a sheet that is already as low as it gets', async () => {
    let panel = 565
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (this: HTMLElement) {
      const [top, bottom] = this.classList.contains('ody-panel') ? [844 - panel, 844] : this.classList.contains('ody-top') ? [10, 62] : [0, 844]
      return new DOMRect(0, top, 390, bottom! - top!)
    })
    const page = await withList(await openPage(PlannerScreen))
    const map = await vi.waitFor(() => page.view.getComponent(MapCanvas))
    const handle = page.view.getComponent(SheetHandle)
    // The finger is still down, and the sheet has its last height: what is measured now does not count.
    handle.vm.$emit('drag', 230)
    panel = 230
    await new Promise((resolve) => setTimeout(resolve, 120))
    expect(map.props('free').bottom).not.toBe(230)
    handle.vm.$emit('size', 'map')
    handle.vm.$emit('drag', null)
    await vi.waitFor(() => expect(map.props('free').bottom).toBe(230))
  })

  it('goes on under a sheet that is being pulled down, until it is let go', async () => {
    let panel = 565
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (this: HTMLElement) {
      const [top, bottom] = this.classList.contains('ody-panel') ? [844 - panel, 844] : this.classList.contains('ody-top') ? [10, 62] : [0, 844]
      return new DOMRect(0, top, 390, bottom! - top!)
    })
    vi.spyOn(HTMLElement.prototype, 'clientHeight', 'get').mockReturnValue(844)
    const page = await withList(await openPage(PlannerScreen))
    const map = await vi.waitFor(() => page.view.getComponent(MapCanvas))
    await vi.waitFor(() => expect(map.props('free').bottom).toBe(565))
    const handle = page.view.getComponent(SheetHandle)
    const drag = async (height: number | null) => {
      handle.vm.$emit('drag', height)
      if (height !== null) panel = height
      await page.settle()
      return map.props('uncovered')
    }
    // Pulled up it covers more, and nothing is needed.
    expect(await drag(600)).toBeNull()
    // Down: all of it at once, not a little more with each step.
    expect(await drag(560)).toBe(230)
    expect(await drag(300)).toBe(230)
    expect(map.props('free').bottom).toBe(565)
    // Let go, it is still on its way to where it will stand.
    expect(await drag(null)).toBe(230)
    await vi.waitFor(() => expect([map.props('free').bottom, map.props('uncovered')]).toEqual([300, null]))
  })
})
