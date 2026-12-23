<script setup lang="ts">
// What stands in place of the first screen while a kept day is on its way, or when the code of the
// page did not arrive (lib/early.ts). Both are in the page from the start and hidden until then:
// there is no code yet that could put them there.
</script>

<template>
  <div class="ody-note is-kept">
    <div class="ody-brand"><span class="ody-logo" aria-hidden="true" />Odyssey</div>
    <p>Opening your day</p>
    <div class="ody-busy" />
  </div>
  <div class="ody-note is-dead">
    <div class="ody-brand"><span class="ody-logo" aria-hidden="true" />Odyssey</div>
    <p>Odyssey didn't load</p>
    <p class="ody-sub">Check your connection, then load the page again.</p>
    <a href="" class="btn glow">Load it again</a>
  </div>
</template>

<style>
.ody-note { display: none; position: absolute; left: 50%; top: 50%; transform: translate(-50%, -50%); width: min(20rem, calc(100% - 2rem)); font-size: 1.125rem; font-weight: 500; }
.ody-note .ody-sub { margin: 0.25rem 0 1rem; font-weight: 400; }
.ody-kept:not(.ody-dead) .ody-note.is-kept, .ody-dead .ody-note.is-dead { display: block; }
:is(.ody-kept, .ody-dead) .ody-frame > .ody-column { visibility: hidden; }
/* Pressed before its code was there: it shows that it was heard. */
[data-early]:not(.btn) { box-shadow: inset 0 0 0 1.5px var(--ody-accent); color: #fff; }
.btn[data-early] { background: rgba(145, 132, 217, 0.3); color: #fff; }
.ody-frame:has([data-early]) .ody-panel > .ody-hairline { height: 2px; background-size: 200% 100%; animation: ody-shimmer 1.3s linear infinite; }
</style>
