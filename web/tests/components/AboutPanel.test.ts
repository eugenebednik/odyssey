import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import AboutPanel from '~/components/AboutPanel.vue'
import AboutRow from '~/components/AboutRow.vue'
import LocationGate from '~/components/LocationGate.vue'
import type { LegalContent } from '~/lib/legal'

const CONTENT: LegalContent = {
  app: 'Odyssey',
  tagline: 'What is open around you, right now.',
  authors: ['Roman Javadyan', 'Eugene Bednik'],
  year: 2026,
  copyright: '© 2026 Roman Javadyan and Eugene Bednik. All rights reserved.',
  cookies: {
    summary: ['Odyssey sets no cookies.', 'Two things are kept in local storage.'],
    items: [{ name: 'odyssey.prefs', kind: 'Local storage · first-party', purpose: 'Your display choices.', retention: 'Until you clear your browser data.' }],
  },
  about: ['Odyssey is a travel companion.', 'Pick a few and it plans the day.'],
  contactUrl: 'https://example.com/contact',
  privacy: { summary: ['No accounts.'], sections: [{ heading: 'Your rights', body: 'Nothing identifies you.' }] },
  disclaimer: [
    { heading: 'No warranty', body: 'Provided as is.' },
    { heading: 'Information can be wrong', body: 'Confirm hours with the venue.' },
  ],
  attributions: [
    { name: 'Google Maps Platform', detail: 'Maps, places and travel times.' },
    { name: 'Large language models', detail: 'Descriptions are generated.' },
  ],
}

const mountPanel = (props: Record<string, unknown> = {}) => mount(AboutPanel, { props: { content: CONTENT, ...props }, attachTo: document.body })

describe('AboutRow', () => {
  it('is a quiet mono row: two links, a separator and the copyright', () => {
    const w = mount(AboutRow, { props: { copyright: CONTENT.copyright } })
    expect(w.get('[data-test=open-about]').text()).toBe('About')
    expect(w.get('[data-test=open-legal]').text()).toBe('Legal')
    expect(w.text()).toContain('·')
    expect(w.get('[data-test=row-copyright]').text()).toBe(CONTENT.copyright)
    expect(w.classes()).toContain('ody-about-row')
  })

  it('each button asks for its own section', async () => {
    const w = mount(AboutRow, { props: { copyright: '©' } })
    await w.get('[data-test=open-about]').trigger('click')
    await w.get('[data-test=open-legal]').trigger('click')
    expect(w.emitted('open')).toEqual([['about'], ['legal']])
  })
})

describe('AboutPanel', () => {
  it('renders every section from the payload, as text', () => {
    const w = mountPanel()
    expect(w.get('#about-title').text()).toBe('Odyssey')
    expect(w.text()).toContain('What is open around you, right now.')
    expect(w.findAll('[data-test=about-para]').map((p) => p.text())).toEqual(CONTENT.about)
    expect(w.findAll('[data-test=privacy-para]').map((p) => p.text())).toEqual(CONTENT.privacy.summary)
    expect(w.findAll('[data-test=privacy-section]')).toHaveLength(CONTENT.privacy.sections.length)
    expect(w.findAll('[data-test=disclaimer-heading]').map((h) => h.text())).toEqual(['No warranty', 'Information can be wrong'])
    expect(w.findAll('[data-test=disclaimer-body]').map((b) => b.text())).toEqual(['Provided as is.', 'Confirm hours with the venue.'])
    expect(w.findAll('[data-test=attribution]').map((a) => a.text())).toEqual([
      'Google Maps Platform — Maps, places and travel times.',
      'Large language models — Descriptions are generated.',
    ])
    expect(w.get('[data-test=copyright]').text()).toBe(CONTENT.copyright)
    expect(w.get('[role=dialog]').attributes('aria-modal')).toBe('true')
    w.unmount()
  })

  it('never renders the payload as markup', () => {
    const w = mountPanel({ content: { ...CONTENT, about: ['<img src=x onerror=alert(1)>'], disclaimer: [{ heading: '<b>h</b>', body: '<i>b</i>' }] } })
    expect(w.find('img').exists()).toBe(false)
    expect(w.find('b').exists()).toBe(false)
    expect(w.get('[data-test=about-para]').text()).toContain('<img src=x')
    w.unmount()
  })

  it('opens on the section it was asked for, and moves when that changes', async () => {
    const w = mountPanel({ section: 'legal' })
    await w.vm.$nextTick()
    await w.vm.$nextTick()
    expect(w.get('[role=dialog]').attributes('data-section')).toBe('legal')
    // Both headings exist; the body is scrolled to the legal one.
    expect(w.get('[data-test=about-heading]').text()).toBe('About')
    expect(w.get('[data-test=legal-heading]').text()).toBe('Legal')

    await w.setProps({ section: 'about' })
    expect(w.get('[role=dialog]').attributes('data-section')).toBe('about')
    expect(w.get('.ody-scroll').element.scrollTop).toBe(0)
    w.unmount()
  })

  it('closes on the Close button, Esc and a backdrop click', async () => {
    const w = mountPanel()
    await w.get('[data-test=about-close]').trigger('click')
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    await w.get('[data-test=about-scrim]').trigger('click')
    expect(w.emitted('close')).toHaveLength(3)
    w.unmount()
  })

  it('focuses the close button and keeps Tab inside', async () => {
    const outside = document.createElement('button')
    document.body.append(outside)
    const w = mountPanel()
    await w.vm.$nextTick()
    await w.vm.$nextTick()
    expect(document.activeElement).toBe(w.get('[data-test=about-close]').element)

    outside.focus()
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', bubbles: true, cancelable: true }))
    expect(w.element.contains(document.activeElement)).toBe(true)
    w.unmount()
    outside.remove()
  })

  it('the body scrolls while the close button stays pinned outside it', () => {
    const w = mountPanel()
    const scroller = w.get('.ody-scroll')
    expect(scroller.text()).toContain('No warranty')
    expect(scroller.find('[data-test=about-close]').exists()).toBe(false)
    w.unmount()
  })
})

describe('reachable before a location exists', () => {
  it('shows the About and Legal row on the first-run gate', async () => {
    const gate = mount(LocationGate, {
      props: { modelValue: '', copyright: CONTENT.copyright },
    })

    expect(gate.find('[data-test="about-row"]').exists()).toBe(true)
    expect(gate.find('[data-test="row-copyright"]').text()).toContain('Roman Javadyan')

    await gate.find('[data-test="open-legal"]').trigger('click')
    await gate.find('[data-test="open-about"]').trigger('click')

    expect(gate.emitted('about')).toEqual([['legal'], ['about']])
  })
})

describe('footer links', () => {
  it('offers About, Privacy, Cookies and Legal, and each opens its own section', async () => {
    const row = mount(AboutRow, { props: { copyright: CONTENT.copyright } })

    expect(row.text()).toContain('About')
    expect(row.text()).toContain('Privacy')
    expect(row.text()).toContain('Cookies')
    expect(row.text()).toContain('Legal')

    for (const section of ['about', 'privacy', 'cookies', 'legal'] as const) {
      await row.find(`[data-test=open-${section}]`).trigger('click')
    }
    expect(row.emitted('open')).toEqual([['about'], ['privacy'], ['cookies'], ['legal']])
  })

  it('renders the cookie policy as a table of what is stored', () => {
    const w = mount(AboutPanel, { props: { content: CONTENT, section: 'cookies' } })

    expect(w.findAll('[data-test=cookies-para]').map((p) => p.text())).toEqual(CONTENT.cookies.summary)
    expect(w.findAll('[data-test=cookies-item]')).toHaveLength(CONTENT.cookies.items.length)
    expect(w.get('[data-test=cookies-item]').text()).toContain('odyssey.prefs')
  })
})

it('links the contact form so a rights request is one tap away', () => {
  const content = {
    ...CONTENT,
    privacy: { summary: ['x'], sections: [{ heading: 'Your rights', body: `Write through ${CONTENT.contactUrl} about it.` }] },
  }
  const w = mount(AboutPanel, { props: { content, section: 'privacy' } })
  const link = w.get('.ody-about-contact')

  // The form is on another site: it opens in a new tab and is told nothing about this one.
  expect(link.attributes('href')).toBe(CONTENT.contactUrl)
  expect(link.attributes('target')).toBe('_blank')
  expect(link.attributes('rel')).toBe('noopener noreferrer')
  // The heading shares the block, so check the paragraph: the address must read once, intact.
  expect(w.get('[data-test=privacy-section] p').text()).toBe(`Write through ${CONTENT.contactUrl} about it.`)
  // No mail link is left anywhere in the panel.
  expect(w.html()).not.toContain('mailto:')
})
