import type { VenueView } from '~/lib/planner'

/**
 * Pin DOM for Google's AdvancedMarkerElement, which takes a real element rather than a Vue
 * component. Same classes as the placeholder map's pins. Text goes in via textContent only —
 * venue names come from the network.
 */
export function buildPinElement(view: VenueView, mobile: boolean): HTMLElement {
  const pin = document.createElement('div')
  pin.className = 'ody-pin is-marker'
  pin.setAttribute('role', 'button')

  const head = document.createElement('div')
  if (mobile) {
    head.className = 'ody-pin-badge'
    head.textContent = view.n2
  } else {
    head.className = 'ody-pin-label'
    const n = document.createElement('span')
    n.className = 'ody-pin-n'
    n.textContent = view.n2
    const name = document.createElement('span')
    name.textContent = view.venue.name
    const dot = document.createElement('span')
    dot.className = 'ody-pin-dot'
    head.append(n, name, dot)
  }

  // Desktop only: hover / focus explains what the place is known for, without crowding the pin.
  if (!mobile && view.venue.knownFor) {
    const tip = document.createElement('span')
    tip.className = 'ody-glass ody-pin-tip'
    tip.textContent = `${view.venue.name} · ${view.venue.knownFor}`
    pin.append(tip)
    pin.tabIndex = 0
  }

  const stem = document.createElement('div')
  stem.className = 'ody-pin-stem'
  pin.append(head, stem)
  updatePinElement(pin, view)
  return pin
}

export function updatePinElement(pin: HTMLElement, view: VenueView): void {
  pin.classList.toggle('is-selected', view.selected)
  pin.classList.toggle('is-closed', view.status.isClosed && !view.selected && view.planOrder === null)
  // Ticked for the day: a small accent tick. In a plan: the badge becomes the visiting order and
  // everything outside the plan dims.
  pin.classList.toggle('is-picked', view.picked)
  pin.classList.toggle('is-planned', view.planOrder !== null)
  pin.classList.toggle('is-dimmed', view.dimmed)
  const n = pin.querySelector<HTMLElement>('.ody-pin-n') ?? pin.querySelector<HTMLElement>('.ody-pin-badge')
  if (n) n.textContent = view.planOrder !== null ? String(view.planOrder).padStart(2, '0') : view.n2
  pin.setAttribute('aria-label', `${view.planOrder !== null ? `Stop ${view.planOrder}: ` : ''}${view.venue.name} — ${view.status.statusText}`)
  pin.setAttribute('aria-pressed', String(view.selected))
  const dot = pin.querySelector<HTMLElement>('.ody-pin-dot')
  if (dot) {
    const color = view.selected ? '#161826' : view.status.dot
    dot.style.background = color
    dot.style.boxShadow = `0 0 6px ${color}`
  }
}
