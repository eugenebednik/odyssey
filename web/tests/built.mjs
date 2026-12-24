// npm run build && npm run test:built
//
// The server as it runs on the internet: one process, many visitors at the same moment. Whatever one of
// them sends must not be in the page of another. (The rules behind it: tests/unit/server.test.ts.)
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import http from 'node:http'
import { createServer } from 'node:net'
import { after, before, test } from 'node:test'

const freePort = async () => {
  const server = createServer().listen(0, '127.0.0.1')
  await once(server, 'listening')
  const { port } = server.address()
  server.close()
  await once(server, 'close')
  return port
}

const asked = []
const api = http.createServer((request, response) => { asked.push(request.url); response.end('{}') })
let site
let origin

before(async () => {
  api.listen(0, '127.0.0.1')
  await once(api, 'listening')
  const port = await freePort()
  origin = `http://127.0.0.1:${port}`
  site = spawn(process.execPath, ['.output/server/index.mjs'], {
    env: { PATH: process.env.PATH, HOST: '127.0.0.1', PORT: String(port), NODE_ENV: 'production', NUXT_PUBLIC_API_BASE: `http://127.0.0.1:${api.address().port}`, NUXT_PUBLIC_GOOGLE_MAPS_KEY: 'a-key' },
    stdio: 'ignore',
  })
  for (let i = 0; i < 100; i++) {
    if (await fetch(origin).then((response) => response.ok, () => false)) return
    await new Promise((resolve) => setTimeout(resolve, 100))
  }
  throw new Error('The server did not start. Is there a build?')
})
after(() => {
  site?.kill()
  api.close()
})

const page = async (path, headers) => (await fetch(origin + path, { headers })).text()

test('nothing of one visitor is in the page of another', async () => {
  const plain = await page('/')
  const visitors = Array.from({ length: 200 }, (_, i) => {
    const mark = `visitor${String(i).padStart(3, '0')}x`
    const path = [`/?q=${mark}`, `/t/${mark}`, `/p/${mark}`, `/privacy?from=${mark}`, `/${mark}`][i % 5]
    return { mark, path, headers: { cookie: `a=${mark}`, 'user-agent': mark, authorization: `Bearer ${mark}`, referer: `https://example.com/${mark}`, 'accept-language': mark, 'x-forwarded-for': mark, 'x-trip-token': mark } }
  })
  // 50 at a time: 200 connections at once are sometimes reset on a Mac (ECONNRESET), which says nothing about the site.
  const pages = []
  for (let i = 0; i < visitors.length; i += 50) {
    pages.push(...await Promise.all(visitors.slice(i, i + 50).map(({ path, headers }) => page(path, headers))))
  }
  pages.forEach((html, i) => {
    const strangers = (html.match(/visitor\d{3}x/g) ?? []).filter((mark) => mark !== visitors[i].mark)
    assert.deepEqual(strangers, [], `in the page of ${visitors[i].path}`)
  })
  // And what somebody gets who sends nothing is what they got before all of them came.
  assert.equal(await page('/'), plain)
})

test('what a visitor sends along makes no difference to the first page', async () => {
  const headers = { cookie: 'a=ana', 'user-agent': 'ana', authorization: 'Bearer ana', 'accept-language': 'de', 'x-forwarded-for': '203.0.113.7' }
  assert.equal(await page('/', headers), await page('/'))
})

test('the first question is in the page, and nothing of Google', async () => {
  const html = await page('/')
  assert.match(html, /What do you feel like doing\?/)
  assert.match(html, /<input[^>]*name="q"/)
  assert.doesNotMatch(html, /googleapis|gstatic|accounts\.google/)
  // Drawn with the first answer: no style sheet that has to be fetched before.
  assert.deepEqual((html.match(/<link rel="stylesheet"[^>]*>/g) ?? []).filter((link) => !link.includes('disabled')), [])
  // lib/early.ts takes the code of the other steps from here when a day is kept.
  assert.match(html, /<template data-nuxt-prefetch>/)
})

test('no cookies, and the server asks nobody anything', async () => {
  for (const path of ['/', '/t/ANAANAAN', '/p/0123456789', '/privacy']) {
    const response = await fetch(origin + path)
    assert.deepEqual(response.headers.getSetCookie(), [], path)
    await response.text()
  }
  assert.deepEqual(asked, [])
})

test('files come compressed and are kept for a year', async () => {
  const [file] = /\/_nuxt\/[^"]+\.js/.exec(await page('/'))
  const response = await fetch(origin + file, { headers: { 'accept-encoding': 'br' } })
  assert.equal(response.headers.get('content-encoding'), 'br')
  assert.match(response.headers.get('cache-control'), /max-age=31536000, immutable/)
  await response.arrayBuffer()
})

test('every page of text brings its own style along, whichever is opened first', async () => {
  for (const path of ['/privacy', '/delete-account']) {
    const html = await page(path)
    const links = (html.match(/<link rel="stylesheet"[^>]*>/g) ?? []).map((link) => link.match(/href="([^"]+)"/)[1])
    const css = [...html.matchAll(/<style[^>]*>([^]*?)<\/style>/g)].map(([, text]) => text).concat(await Promise.all(links.map((href) => page(href)))).join('')
    assert.match(css, /\.ody-info\s*\{[^}]*max-width/, path)
  }
})
