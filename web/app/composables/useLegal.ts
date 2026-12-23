import { onMounted, shallowRef } from 'vue'
import { createLegalLoader } from '~/lib/legal'
import { BUNDLED_LEGAL } from '~/lib/legalBundle'

/** The texts of How it works, Privacy, Cookies and Terms: the copy at hand at once, the current one when it has come. */
export function useLegal() {
  const legal = shallowRef(BUNDLED_LEGAL)
  const config = useRuntimeConfig()
  onMounted(async () => {
    const loader = createLegalLoader({ baseUrl: config.public.apiBase })
    legal.value = loader.cached().content
    legal.value = (await loader.refresh()).content
  })
  return legal
}
