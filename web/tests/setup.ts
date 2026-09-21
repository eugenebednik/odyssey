import { config } from '@vue/test-utils'
import AgentSteps from '~/components/AgentSteps.vue'
import DetailCard from '~/components/DetailCard.vue'
import LocationPill from '~/components/LocationPill.vue'
import RadarOverlay from '~/components/RadarOverlay.vue'
import RadiusControl from '~/components/RadiusControl.vue'
import ResultRow from '~/components/ResultRow.vue'
import TimeSetter from '~/components/TimeSetter.vue'
import TravelGlyph from '~/components/TravelGlyph.vue'
import TravelToggle from '~/components/TravelToggle.vue'
import UnitToggle from '~/components/UnitToggle.vue'
import UserPin from '~/components/UserPin.vue'

// Teleports render in place so popovers are reachable from the wrapper.
config.global.stubs = { teleport: true }
// Nuxt auto-imports components; plain Vitest needs the nested ones registered.
config.global.components = {
  AgentSteps, DetailCard, LocationPill, RadarOverlay, RadiusControl, ResultRow, TimeSetter, TravelGlyph, TravelToggle, UnitToggle, UserPin,
}
