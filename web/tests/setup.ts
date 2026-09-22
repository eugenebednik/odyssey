import { config } from '@vue/test-utils'
import AboutPanel from '~/components/AboutPanel.vue'
import AboutRow from '~/components/AboutRow.vue'
import AgentSteps from '~/components/AgentSteps.vue'
import DetailCard from '~/components/DetailCard.vue'
import LocationPill from '~/components/LocationPill.vue'
import PickBox from '~/components/PickBox.vue'
import PlanButton from '~/components/PlanButton.vue'
import PlanView from '~/components/PlanView.vue'
import RadarOverlay from '~/components/RadarOverlay.vue'
import RadiusControl from '~/components/RadiusControl.vue'
import ResultRow from '~/components/ResultRow.vue'
import TimeField from '~/components/TimeField.vue'
import TimeSetter from '~/components/TimeSetter.vue'
import TravelGlyph from '~/components/TravelGlyph.vue'
import TravelToggle from '~/components/TravelToggle.vue'
import UnitToggle from '~/components/UnitToggle.vue'
import UserPin from '~/components/UserPin.vue'
import VenueFacts from '~/components/VenueFacts.vue'

// Teleports render in place so popovers are reachable from the wrapper.
config.global.stubs = { teleport: true }
// Nuxt auto-imports components; plain Vitest needs the nested ones registered.
config.global.components = {
  AboutPanel, AboutRow, AgentSteps, DetailCard, LocationPill, PickBox, PlanButton, PlanView, RadarOverlay, TimeField, RadiusControl, ResultRow, TimeSetter, TravelGlyph, TravelToggle, UnitToggle, UserPin, VenueFacts,
}
