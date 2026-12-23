import { androidAssetLinks } from '../../utils/appLinks'

export default defineEventHandler((event) => {
  const { androidPackage, androidCertSha256 } = useRuntimeConfig(event).appLinks
  setResponseHeader(event, 'Content-Type', 'application/json')
  setResponseHeader(event, 'Cache-Control', 'public, max-age=3600')
  return androidAssetLinks(androidPackage, androidCertSha256)
})
