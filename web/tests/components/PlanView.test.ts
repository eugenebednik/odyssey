import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import PlanButton from '~/components/PlanButton.vue'
import PlanView from '~/components/PlanView.vue'
import { makePlan } from '../fixtures'

const text = (w: { text: () => string }) => w.text().replace(/\s+/g, ' ')

describe('PlanButton', () => {
  // The reason used to be a tooltip, which no phone shows: a dim button that did nothing, with
  // no word why. The label itself now says what is missing.
  it('0–1 picked: dimmed, aria-disabled, says what is missing, and does nothing', async () => {
    const labels: string[] = []
    for (const count of [0, 1]) {
      const w = mount(PlanButton, { props: { count, ready: false } })
      expect(w.attributes('aria-disabled')).toBe('true')
      labels.push(text(w))
      await w.trigger('click')
      expect(w.emitted('plan')).toBeUndefined()
    }
    expect(labels).toEqual(['Plan my day · pick 2 places', 'Plan my day · pick 1 more'])
    expect(mount(PlanButton, { props: { count: 0, ready: false } }).find('[data-test=plan-count]').exists()).toBe(false)
  })

  it('≥2: enabled, with a mono count', async () => {
    const w = mount(PlanButton, { props: { count: 3, ready: true } })
    expect(w.attributes('aria-disabled')).toBe('false')
    expect(text(w)).toBe('Plan my day· 3')
    expect(w.get('[data-test=plan-count]').classes()).toContain('ody-mono')
    await w.trigger('click')
    expect(w.emitted('plan')).toHaveLength(1)
  })
})

describe('PlanView', () => {
  const mountPlan = (props: Record<string, unknown> = {}) => mount(PlanView, { props: { plan: makePlan(), unit: 'km', ...props } })

  it('header, headline and the four summary tiles — orderedBy is not shown', () => {
    const w = mountPlan()
    expect(w.get('[data-test=plan-title]').text()).toBe('Your day · Sun 20 Sep')
    expect(w.get('[data-test=plan-headline]').text()).toContain('Museums first')
    const tiles = w.get('[data-test=plan-tiles]').findAll('.ody-tile').map((t) => text(t))
    expect(tiles).toEqual(['Start → back14:20–18:05', 'Total3h 45m', 'Walking45m', 'Distance3.4 km'])
    expect(w.text()).not.toContain('optimizer')
    expect(w.text()).not.toContain('orderedBy')
  })

  it('timeline: legs between numbered stops, ending with the return leg home', () => {
    const w = mountPlan()
    expect(w.findAll('[data-test=plan-leg]').map((l) => l.text())).toEqual(['Walk 12 min · 950 m', 'Walk 19 min · 1.4 km'])
    const stops = w.findAll('[data-test=plan-stop]')
    expect(stops.map((s) => s.get('.ody-num').text())).toEqual(['01', '02'])
    expect(text(stops[0]!)).toContain('Museum of Design')
    expect(text(stops[0]!)).toContain('Design & architecture')
    expect(stops[0]!.get('[data-test=plan-times]').text()).toBe('14:32–16:02')
    expect(text(stops[0]!)).toContain('1h 30m here')
    expect(text(stops[0]!)).toContain('Start here while it is quiet.')
    expect(stops[0]!.find('[data-test=plan-warning]').exists()).toBe(false)
    expect(stops[1]!.get('[data-test=plan-warning]').text()).toBe('▲ Likely closed when you get there.')
    expect(w.get('[data-test=plan-return]').text()).toBe('Walk 14 min · 1.1 km · home by 18:05')
  })

  it('stop cards carry the address and, compactly, what the place is known for and what to try', () => {
    const w = mountPlan()
    const [first, second] = w.findAll('[data-test=plan-stop]')
    expect(first!.get('[data-test=plan-address]').text()).toBe('R. Example 1, Lisboa')
    expect(text(first!.get('[data-test=plan-known-for]'))).toBe('Known for Portuguese pavement show')
    expect(text(first!.get('[data-test=plan-try]'))).toBe('Try Tile gallery')
    expect(first!.find('.ody-chip2').exists()).toBe(false) // compact: no chips in the timeline
    // The second stop has none of the three — each line simply does not appear.
    for (const sel of ['[data-test=plan-address]', '[data-test=plan-known-for]', '[data-test=plan-try]']) {
      expect(second!.find(sel).exists()).toBe(false)
    }
  })

  it('several "try" items read as one line', () => {
    const plan = makePlan()
    plan.stops[1] = { ...plan.stops[1]!, tryThis: [{ name: 'The dome', source: 'well_known' }, { name: 'Rooftop', source: 'reviews' }] }
    const w = mountPlan({ plan })
    expect(text(w.findAll('[data-test=plan-try]')[1]!)).toContain('The dome · Rooftop') // the second stop's line
  })

  it('follows units, travel mode and the 12-hour clock', () => {
    const w = mountPlan({ plan: makePlan({ mode: 'drive', endsNextDay: true }), unit: 'mi', timeFormat: '12h' })
    const tiles = w.get('[data-test=plan-tiles]').findAll('.ody-tile').map((t) => text(t))
    expect(tiles[0]).toBe('Start → back2:20 PM–6:05 PM+1')
    expect(tiles[2]).toBe('Driving45m')
    expect(tiles[3]).toBe('Distance2.1 mi')
    expect(w.findAll('[data-test=plan-leg]')[0]!.text()).toBe('Drive 12 min · 0.6 mi')
    expect(w.findAll('[data-test=plan-times]')[0]!.text()).toBe('2:32 PM–4:02 PM')
    expect(w.get('[data-test=plan-return]').text()).toBe('Drive 14 min · 0.7 mi · home by 6:05 PM')
  })

  // From the API's own answer to a plan at 16:30. `arrive` is when the visit starts, so it is
  // already the opening time: adding the wait to it made this "Opens at 7:53 PM", and replacing
  // the sentence lost the second one.
  it('a warning is shown whole and as sent, in the current clock', async () => {
    const plan = makePlan()
    plan.stops[1] = {
      ...plan.stops[1]!, name: 'Old Town Grill', arrive: '19:00', depart: '20:00', waitMinutes: 53, dwellMinutes: 60,
      warning: 'Opens at 7:00 PM — you will wait about 53 min. Closes at 8:00 PM, so this visit is cut to 60 min.',
    }
    const w = mountPlan({ plan, timeFormat: '12h' })
    expect(w.get('[data-test=plan-warning]').text())
      .toBe('▲ Opens at 7:00 PM — you will wait about 53 min. Closes at 8:00 PM, so this visit is cut to 60 min.')
    expect(w.findAll('[data-test=plan-times]')[1]!.text()).toBe('7:00 PM–8:00 PM')

    await w.setProps({ timeFormat: '24h' })
    expect(w.get('[data-test=plan-warning]').text())
      .toBe('▲ Opens at 19:00 — you will wait about 53 min. Closes at 20:00, so this visit is cut to 60 min.')
  })

  it('clicking a stop card asks to focus that venue; the focused one is highlighted', async () => {
    const w = mountPlan({ focusedId: 'v1' })
    const stops = w.findAll('[data-test=plan-stop]')
    await stops[0]!.trigger('click')
    expect(w.emitted('focus')).toEqual([['v2']])
    expect(stops[1]!.classes()).toContain('is-selected')
    expect(stops[0]!.classes()).not.toContain('is-selected')
  })

  // One primary action in the footer; back is at the top, where back is looked for, and starting
  // over is on the results, one step back.
  it('footer: Export PDF (with a busy state); "‹ Results" at the top; no "New request" here', async () => {
    const w = mountPlan()
    await w.get('[data-test=export]').trigger('click')
    await w.get('[data-test=back]').trigger('click')
    expect([w.emitted('export'), w.emitted('back')].map((e) => e?.length)).toEqual([1, 1])
    expect(w.get('[data-test=back]').text()).toContain('Results')
    expect(w.find('[data-test=plan-reset]').exists()).toBe(false)
    // Back comes before the plan it leaves, not after it.
    const html = w.html()
    expect(html.indexOf('data-test="back"')).toBeLessThan(html.indexOf('data-test="plan-title"'))

    await w.setProps({ exporting: true })
    const button = w.get('[data-test=export]')
    expect(button.attributes()).toMatchObject({ disabled: '', 'aria-busy': 'true' })
    expect(button.text()).toBe('Preparing PDF…')
    expect(button.find('.ody-spinner').exists()).toBe(true)
  })

  it('out of date: an amber chip with Re-plan — shown only when stale', async () => {
    const w = mountPlan()
    expect(w.find('[data-test=plan-stale]').exists()).toBe(false)
    await w.setProps({ stale: true })
    expect(w.get('[data-test=plan-stale]').text()).toContain('Plan is out of date')
    await w.get('[data-test=replan]').trigger('click')
    expect(w.emitted('replan')).toHaveLength(1)
  })

  it('renders API text as text', () => {
    const plan = makePlan({ headline: '<img src=x onerror=alert(1)>' })
    expect(mountPlan({ plan }).find('img').exists()).toBe(false)
  })
})

describe('handing the plan to a group trip', () => {
  const mountPlan = (props: Record<string, unknown> = {}) => mount(PlanView, { props: { plan: makePlan(), unit: 'km', ...props } })

  // Nothing to hand it to: the button would be a dead end rather than a hint.
  it('offers nothing when no trip is open', () => {
    expect(mountPlan().find('[data-test=plan-share-trip]').exists()).toBe(false)
  })

  it('offers it by name once a trip is open', async () => {
    const w = mountPlan({ tripName: 'Montreal run 3' })

    expect(w.get('[data-test=plan-share-trip]').text()).toBe('Add to group trip')
    await w.get('[data-test=plan-share-trip]').trigger('click')
    expect(w.emitted('share')).toHaveLength(1)
  })

  // Pressing it twice would simply replace the plan with itself, so it says what it did instead.
  it('says so, and stops asking, once this plan is the one being shared', () => {
    const w = mountPlan({ tripName: 'Montreal run 3', sharedWithTrip: true })

    const button = w.get('[data-test=plan-share-trip]')
    expect(button.text()).toBe('Shared with Montreal run 3')
    expect(button.attributes('disabled')).toBeDefined()
  })
})
