/**
 * What the server renders is the same for everybody, so it has nothing to hand over: in the browser the
 * stores begin just as they began here. It also means that a store cannot carry anything of one
 * visitor into the page of another, whatever is ever added to it.
 */
export default defineNuxtPlugin((nuxtApp) => {
  nuxtApp.hook('app:rendered', () => {
    delete nuxtApp.payload.pinia
  })
})
