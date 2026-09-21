// SPA: location, time and the map are all device-side, so there is nothing to render on the
// server. The Nitro node server still serves the shell, which keeps NUXT_PUBLIC_* overridable
// at container runtime (they are injected into the page on each request, not baked at build).
export default defineNuxtConfig({
  compatibilityDate: '2026-01-01',
  ssr: false,
  devtools: { enabled: false },
  modules: ['@pinia/nuxt'],
  css: ['~/assets/css/odyssey.css'],
  runtimeConfig: {
    public: {
      // NUXT_PUBLIC_API_BASE
      apiBase: 'http://localhost:8080',
      // NUXT_PUBLIC_GOOGLE_MAPS_KEY — browser key (HTTP-referrer restricted). Empty = placeholder map.
      googleMapsKey: '',
      // NUXT_PUBLIC_GOOGLE_MAPS_MAP_ID — optional cloud-styled map id.
      googleMapsMapId: '',
    },
  },
  app: {
    head: {
      title: 'Odyssey',
      htmlAttrs: { lang: 'en' },
      meta: [
        { name: 'viewport', content: 'width=device-width, initial-scale=1, viewport-fit=cover' },
        { name: 'theme-color', content: '#0f1019' },
        { name: 'description', content: "Tell Odyssey what you feel like — it maps what's open around you right now." },
        { name: 'referrer', content: 'strict-origin-when-cross-origin' },
      ],
      link: [
        { rel: 'icon', type: 'image/svg+xml', href: '/favicon.svg' },
        { rel: 'preconnect', href: 'https://fonts.googleapis.com' },
        { rel: 'preconnect', href: 'https://fonts.gstatic.com', crossorigin: '' },
        { rel: 'stylesheet', href: 'https://fonts.googleapis.com/css2?family=Inter:wght@400;500&display=swap' },
      ],
    },
  },
  typescript: { strict: true },
})
