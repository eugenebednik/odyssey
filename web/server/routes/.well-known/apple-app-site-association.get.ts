import { appleAppSiteAssociation } from '../../utils/appLinks'

// Served as JSON with no redirect and no file extension, which is what iOS asks for.
export default defineEventHandler((event) => {
  setResponseHeader(event, 'Content-Type', 'application/json')
  setResponseHeader(event, 'Cache-Control', 'public, max-age=3600')
  return appleAppSiteAssociation(useRuntimeConfig(event).appLinks.appleAppIds)
})
