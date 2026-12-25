<script setup lang="ts">
// Google Play asks for an address that says how an account is deleted, what goes with it and what
// stays, and shows it in the store. Whoever comes from there may not have the app any more, so
// this page names the steps for the website as well, which can be done from here.
import { onMounted, ref } from 'vue'
import { useLegal } from '~/composables/useLegal'
import { takeOver } from '~/lib/early'

const url = 'https://odyssey.eugenebednik.com/delete-account'
const description = 'How to delete your Odyssey account and everything kept with it, in the app or on the website.'
const legal = useLegal()

useHead({
  title: 'Odyssey | Delete your account',
  meta: [
    { name: 'description', content: description },
    { property: 'og:title', content: 'Odyssey | Delete your account' },
    { property: 'og:description', content: description },
    { property: 'og:url', content: url },
  ],
  link: [{ rel: 'canonical', href: url }],
})

const title = ref<HTMLElement | null>(null)
onMounted(() => {
  takeOver()
  title.value?.focus({ preventScroll: true })
})
</script>

<template>
  <div class="ody-info">
    <main>
      <h1 ref="title" class="ody-h1" tabindex="-1">Delete your Odyssey account</h1>
      <section>
        <p>You can do this yourself, in the Odyssey app or on this website. It happens at once and can't be undone.</p>
        <ol class="ody-info-steps">
          <li>Open Odyssey, in the app or with the button below.</li>
          <li>Open the Menu.</li>
          <li>Under "Your account", choose "Delete my account". If the Menu shows "Sign in" instead, sign in first, the same way as when you made the account.</li>
          <li>Choose "Delete it". If you signed in with Apple, Apple may ask you first whether it's you.</li>
        </ol>
        <a href="/" class="btn glow ody-info-go" data-test="open-odyssey">Open Odyssey</a>
      </section>
      <section>
        <h2>What is deleted at once</h2>
        <ul class="ody-info-points">
          <li>Your account: your name, your email address, and what Apple or Google calls you.</li>
          <li>Every trip you started, for everyone in it, with its day plan and all positions.</li>
          <li>Your name and your position in the trips you joined with that account, or on that device.</li>
          <li>The day kept on the device you delete the account on.</li>
          <li>If you signed in with Apple: Odyssey's place in the list of apps at Apple. If that doesn't work, Odyssey says so and shows you where to do it.</li>
        </ul>
      </section>
      <section>
        <h2>What stays a little longer</h2>
        <ul class="ody-info-points">
          <li>Once a day we make a safety copy of our database, to repair it after a failure. What you deleted stays in the copies made before, until they are deleted after 30 days.</li>
          <li>A day you sent as a link is deleted 30 days after you sent it. Nothing in it says whose it is, so we can't find yours sooner.</li>
          <li>A day kept on another phone or browser of yours stays there until the end of the day after the one it is for. To remove it sooner, choose "Clear my day" there.</li>
        </ul>
      </section>
      <section>
        <h2>Delete something and keep your account</h2>
        <ul class="ody-info-points">
          <li>Your position: open the trip and switch off "Show me on the map".</li>
          <li>Your name in a trip: open the trip and choose "Leave the trip".</li>
          <li>A trip you started: open it and choose "End the trip for everyone".</li>
          <li>The day on your device: open the Menu and choose "Clear my day".</li>
        </ul>
      </section>
      <section>
        <h2>If you can't sign in any more</h2>
        <p>Write to us through the contact form at <a class="ody-inline" :href="legal.contactUrl" target="_blank" rel="noopener noreferrer">{{ legal.contactUrl.replace('https://', '') }}</a> and we delete the account for you, within one month.</p>
      </section>
      <footer class="ody-mut"><a class="ody-inline" href="/privacy">Privacy</a></footer>
    </main>
  </div>
</template>

<style src="~/assets/css/info.css" />
