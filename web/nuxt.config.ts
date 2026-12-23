import { EARLY_SCRIPT } from './app/lib/early'

// The first screen is in the HTML the server sends, so that it can be read before any code has
// arrived. That page is the same for everybody: location, time, the map and what this browser keeps
// are all on the device, and the server asks nobody anything. NUXT_PUBLIC_* are put into the page on
// each request, not baked in at build, so they can be set where the container runs.
const TITLE = 'Odyssey | Route efficiency planner for travellers'

const KEYWORDS = [
  'route planner', 'route efficiency planner', 'route optimiser', 'multi-stop route planner',
  'day planner', 'itinerary planner', 'trip planner', 'travel planner',
  'what is open near me', 'opening hours', 'things to do nearby', 'walking and driving times',
].join(', ')

const SITE_URL = (process.env.NUXT_PUBLIC_SITE_URL || 'https://odyssey.eugenebednik.com').replace(/\/$/, '')
const DESCRIPTION =
  'Odyssey finds what is open around you right now and plans the most efficient route between the '
  + 'places you pick — a single loop out and back, ordered to cut travel time and reach each stop '
  + 'while it is still open, with walking or driving times and a printable itinerary.'

export default defineNuxtConfig({
  compatibilityDate: '2026-01-01',
  ssr: true,
  routeRules: {
    // Nothing of these can be known on a server: a shared day is fetched by whoever opens it, and
    // Google's sign-in comes back with its answer behind the '#', which is never sent.
    '/p/**': { ssr: false },
    '/auth/**': { ssr: false },
  },
  // All the styles of a page are in the page: it is drawn with the first answer of the server.
  features: { inlineStyles: true },
  experimental: {
    // Would ask every hour whether there is a newer version. A file that is gone says so itself (lib/lazy.ts).
    appManifest: false,
  },
  nitro: {
    // Compressed once, at build, and much better than on the way out.
    compressPublicAssets: { gzip: true, brotli: true },
  },
  devtools: { enabled: false },
  modules: ['@pinia/nuxt'],
  css: ['~/assets/css/odyssey.css'],
  runtimeConfig: {
    // Server-only: what /.well-known/ tells the phones (server/utils/appLinks.ts). Public facts
    // rather than secrets, but nothing in the page needs them.
    appLinks: {
      // NUXT_APP_LINKS_APPLE_APP_IDS — "TEAMID.bundle.id", comma-separated.
      appleAppIds: '22NA7AQ45D.com.eugenebednik.odyssey',
      // NUXT_APP_LINKS_ANDROID_PACKAGE
      androidPackage: 'com.eugenebednik.odyssey',
      // NUXT_APP_LINKS_ANDROID_CERT_SHA256 — the Play app-signing key's SHA-256 (Play Console →
      // App integrity), comma-separated if there is more than one. Empty = claim no Android app.
      androidCertSha256: '',
    },
    public: {
      // NUXT_PUBLIC_API_BASE
      apiBase: 'http://localhost:8080',
      // NUXT_PUBLIC_GOOGLE_MAPS_KEY — browser key (HTTP-referrer restricted). Empty = placeholder map.
      googleMapsKey: '',
      // NUXT_PUBLIC_GOOGLE_MAPS_MAP_ID — optional cloud-styled map id.
      googleMapsMapId: '',
      // NUXT_PUBLIC_GOOGLE_CLIENT_ID — the Web OAuth client. Public by design: it names the
      // app requesting a sign-in, and the API checks it again as the token's audience. The
      // button is there without it as well, and says that signing in is not set up here.
      googleClientId: '',
      // NUXT_PUBLIC_APPLE_SERVICES_ID — the Sign in with Apple Services ID for the web (see
      // docs/sign-in-setup.md). Public for the same reason, and the same without it.
      appleServicesId: '',
    },
  },
  app: {
    head: {
      // Canonical copy for search results and link previews. NUXT_PUBLIC_SITE_URL sets the
      // absolute origin used by og:url, og:image and the canonical link — relative paths are
      // ignored by most scrapers.
      titleTemplate: '%s',
      title: TITLE,
      htmlAttrs: { lang: 'en' },
      meta: [
        { name: 'viewport', content: 'width=device-width, initial-scale=1, viewport-fit=cover' },
        { name: 'theme-color', content: '#0f1019' },
        { name: 'color-scheme', content: 'dark' },
        { name: 'description', content: DESCRIPTION },
        // Not a ranking factor any more, but some aggregators and social cards still read it.
        { name: 'keywords', content: KEYWORDS },
        { name: 'referrer', content: 'strict-origin-when-cross-origin' },
        { name: 'robots', content: 'index, follow, max-image-preview:large' },
        { name: 'application-name', content: 'Odyssey' },
        { name: 'apple-mobile-web-app-title', content: 'Odyssey' },
        { name: 'apple-mobile-web-app-capable', content: 'yes' },
        { name: 'apple-mobile-web-app-status-bar-style', content: 'black-translucent' },
        { name: 'format-detection', content: 'telephone=no' },

        { property: 'og:type', content: 'website' },
        { property: 'og:site_name', content: 'Odyssey' },
        { property: 'og:title', content: TITLE },
        { property: 'og:description', content: DESCRIPTION },
        { property: 'og:locale', content: 'en' },
        { property: 'og:image', content: `${SITE_URL}/og-image.png` },
        { property: 'og:image:type', content: 'image/png' },
        { property: 'og:image:width', content: '1200' },
        { property: 'og:image:height', content: '630' },
        { property: 'og:image:alt', content: TITLE },
        { property: 'og:url', content: SITE_URL },

        { name: 'twitter:card', content: 'summary_large_image' },
        { name: 'twitter:title', content: TITLE },
        { name: 'twitter:description', content: DESCRIPTION },
        { name: 'twitter:image', content: `${SITE_URL}/og-image.png` },
        { name: 'twitter:image:alt', content: TITLE },
      ],
      link: [
        { rel: 'icon', type: 'image/svg+xml', href: '/favicon.svg' },
        { rel: 'apple-touch-icon', href: '/apple-touch-icon.png' },
        { rel: 'manifest', href: '/site.webmanifest' },
        { rel: 'canonical', href: SITE_URL },
      ],
      script: [
        // Before everything else: it decides what may be seen, and hears what is pressed.
        { innerHTML: EARLY_SCRIPT, tagPriority: 'critical' },
        {
          type: 'application/ld+json',
          innerHTML: JSON.stringify({
            '@context': 'https://schema.org',
            '@type': 'WebApplication',
            name: 'Odyssey',
            url: SITE_URL,
            applicationCategory: ['TravelApplication', 'UtilitiesApplication'],
            operatingSystem: 'Any',
            description: DESCRIPTION,
            keywords: KEYWORDS,
            featureList: [
              'Route efficiency planner — the shortest round trip through the places you pick',
              'Travelling-salesman route optimisation across real driving and walking times',
              'Opening-hours aware scheduling, so no stop is reached after it closes',
              'Finds venues open right now, or at any time you choose',
              'Walking and driving travel times from Google Routes',
              'Printable, shareable day-plan itinerary as a PDF',
            ],
            image: `${SITE_URL}/og-image.png`,
            author: [
              { '@type': 'Person', name: 'Roman Javadyan' },
              { '@type': 'Person', name: 'Eugene Bednik' },
            ],
            offers: { '@type': 'Offer', price: '0', priceCurrency: 'USD' },
          }),
        },
      ],
    },
  },
  typescript: { strict: true },
})
