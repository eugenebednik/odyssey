import { mount, RouterLinkStub } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import PlanLinkView from '~/components/PlanLinkView.vue'
import type { PlanLink } from '~/types/api'

const link: PlanLink = {
  id: 'K7M2PQ4TXH',
  title: 'Museums · Sat 19 Dec',
  shareUrl: 'https://odyssey.eugenebednik.com/p/K7M2PQ4TXH',
  sharedAt: '2026-12-20T10:00:00Z',
  expiresAt: '2027-01-19T10:00:00Z',
  plan: {
    date: '2026-12-19',
    mode: 'walk',
    stops: [
      { name: 'Museu do Fado', kind: 'Museum', lat: 38.7118, lng: -9.1264, arrive: '10:00', depart: '11:15' },
      { name: 'Ponto Final', lat: 38.689, lng: -9.172 },
    ],
  },
}

function view(props: Partial<InstanceType<typeof PlanLinkView>['$props']> = {}) {
  return mount(PlanLinkView, {
    props: { state: 'ready', link, timeFormat: '24h', ...props },
    global: { stubs: { NuxtLink: RouterLinkStub } },
  })
}

describe('a plan opened from a link', () => {
  it('shows the stops in order, with their times and a way to get there', () => {
    const wrapper = view()
    const stops = wrapper.findAll('[data-test="plan-link-stop"]')

    expect(wrapper.text()).toContain('Museums · Sat 19 Dec')
    expect(wrapper.find('.ody-link-summary').text()).toBe('Walking · 2 stops')
    expect(stops).toHaveLength(2)
    expect(stops[0]!.text()).toContain('10:00–11:15')
    expect(stops[0]!.text()).toContain('Museum')
    expect(stops[0]!.find('a').attributes('href')).toBe('https://www.google.com/maps/search/?api=1&query=38.7118,-9.1264')
    expect(stops[0]!.find('a').attributes('rel')).toContain('noopener')
  })

  it('gives the date when the title does not', () => {
    const untitled = { ...link, title: 'Lisbon' }
    expect(view({ link: untitled }).find('.ody-link-summary').text()).toBe('Walking · 2 stops · Sat 19 Dec')
  })

  it('reads the times in the visitor\'s clock', () => {
    expect(view({ timeFormat: '12h' }).text()).toContain('10:00 AM–11:15 AM')
  })

  it('says when the link stops working and that it does not show where the plan was made', () => {
    const text = view().text()
    expect(text).toContain('works until Tue 19 Jan')
    expect(text).toContain('not where the plan was made')
  })

  it('tells someone with an expired link what happened and what to do instead', () => {
    const wrapper = view({ state: 'gone', link: null })
    expect(wrapper.find('[data-test="plan-link-gone"]').text()).toContain('Ask whoever sent it for a new one')
    expect(wrapper.text()).toContain('Plan a day of your own')
  })

  it('offers to try again when Odyssey could not be reached', async () => {
    const wrapper = view({ state: 'offline', link: null })
    await wrapper.find('[data-test="plan-link-retry"]').trigger('click')
    expect(wrapper.emitted('retry')).toHaveLength(1)
  })
})
