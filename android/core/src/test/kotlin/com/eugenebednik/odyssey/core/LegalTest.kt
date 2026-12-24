package com.eugenebednik.odyssey.core

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

private val payload = """
{
  "app": "Odyssey",
  "updated": "2099-01-01",
  "tagline": "What is open around you, right now.",
  "authors": ["Roman Javadyan", "Eugene Bednik"],
  "year": 2026,
  "copyright": "© 2026 Roman Javadyan and Eugene Bednik. All rights reserved.",
  "about": ["Odyssey is a travel companion.", "Pick a few and it plans the day."],
  "privacy": ["Planning keeps nothing on our servers."],
  "disclaimer": [ { "heading": "No warranty", "body": "Provided as is." } ],
  "attributions": [ { "name": "Google Maps Platform", "detail": "Maps, places, hours." } ]
}
"""

private val nestedPayload = """
{"app":"Odyssey","tagline":"t","year":2026,"copyright":"c","contactUrl":"https://a.example/contact",
 "privacy":{"summary":["No accounts."],"sections":[{"heading":"Your rights","body":"Write through https://a.example/contact."}]},
 "cookies":{"summary":["No cookies."],"items":[{"name":"odyssey.prefs","kind":"Local storage","purpose":"Choices.","retention":"Until cleared."}]}}
"""

/** The shape OdysseyKit's synthesised encoder once wrote into storage. */
private val legacyStoredPayload = """
{"app":"Odyssey","tagline":"t","year":2026,"copyright":"c",
 "cookies":{"summary":["No cookies."],"detail":[{"name":"odyssey.prefs","kind":"Local storage","purpose":"Choices.","retention":"Until cleared."}]}}
"""

private fun legal(text: String): LegalContent = ApiClient.decode(LegalContent.serializer(), text)

// Twin of LegalTests.swift: legal content decoding and the bundled copy.
class LegalContentTest {
    @Test
    fun `decodes the contract payload`() {
        val content = legal(payload)
        assertEquals("Odyssey", content.app)
        assertEquals("What is open around you, right now.", content.tagline)
        assertEquals(listOf("Roman Javadyan", "Eugene Bednik"), content.authors)
        assertEquals(2026, content.year)
        assertEquals("© 2026 Roman Javadyan and Eugene Bednik. All rights reserved.", content.copyright)
        assertEquals(2, content.about.size)
        assertEquals(listOf("Planning keeps nothing on our servers."), content.privacy.summary)
        assertEquals(listOf(LegalSection("No warranty", "Provided as is.")), content.disclaimer)
        assertEquals(listOf(LegalAttribution("Google Maps Platform", "Maps, places, hours.")), content.attributions)
    }

    @Test
    fun `nested policies decode`() {
        val content = legal(nestedPayload)

        assertEquals("https://a.example/contact", content.contactUrl)
        assertEquals(listOf("No accounts."), content.privacy.summary)
        assertEquals("Your rights", content.privacy.detail.first().heading)
        assertEquals("odyssey.prefs", content.cookies.detail.first().name)
        assertEquals("Until cleared.", content.cookies.detail.first().retention)
    }

    @Test
    fun `a bare policy array still reads as a summary`() {
        // Tolerates the shape the API used before the policies gained their own sections.
        val content = legal("""{"app":"Odyssey","tagline":"t","year":2026,"copyright":"c","privacy":["Old flat text."]}""")

        assertEquals(listOf("Old flat text."), content.privacy.summary)
        assertTrue(content.privacy.detail.isEmpty())
    }

    // The app keeps the fetched copy by re-encoding it, so anything the encoder drops is gone from
    // the second launch onwards: how the cookies table and the privacy sections once went missing
    // on an iPhone while the first run looked correct.
    @Test
    fun `a stored copy survives the round trip`() {
        val original = legal(nestedPayload)

        val encoded = OdysseyJson.encodeToString(LegalContent.serializer(), original)
        val reloaded = OdysseyJson.decodeFromString(LegalContent.serializer(), encoded)

        // Stored under the API's own key names, so the cached copy and a fresh response are the
        // same shape.
        assertTrue(encoded.contains("\"items\""))
        assertTrue(encoded.contains("\"sections\""))
        assertFalse(encoded.contains("\"detail\""))
        assertEquals(original, reloaded)
        assertEquals("Your rights", reloaded.privacy.detail.first().heading)
        assertEquals("odyssey.prefs", reloaded.cookies.detail.first().name)
    }

    // A copy already stored in the shape the old encoder wrote still reads, so a bad cache heals on
    // the next launch rather than showing prose with no table.
    @Test
    fun `a copy stored under the old key still reads`() {
        val content = OdysseyJson.decodeFromString(LegalContent.serializer(), legacyStoredPayload)
        assertEquals("odyssey.prefs", content.cookies.detail.first().name)
    }

    // The compiled-in copy is what the panel shows before the first fetch, so it has to carry the
    // cookies table too, not just the prose.
    @Test
    fun `the bundled copy carries the cookies table`() {
        val names = LegalContent.bundled.cookies.detail.map { it.name }

        // Every durable thing Odyssey puts on a device. Named rather than counted, so adding one is
        // a deliberate act.
        assertTrue("odyssey.prefs" in names)
        assertTrue("odyssey.day" in names)
        assertTrue("odyssey.legal" in names)
        assertTrue("Sign-in token" in names)
        assertTrue("Trip pass" in names)
    }

    // The day is kept on the phone since December 2026: the texts have to say so, and no longer the opposite.
    @Test
    fun `the bundled copy says that the day stays on this phone`() {
        val day = LegalContent.bundled.cookies.detail.first { it.name == "odyssey.day" }
        assertTrue(day.kind.startsWith("On your device"), day.kind)
        assertTrue("closing the app does not lose them" in day.purpose, day.purpose)
        assertTrue("30 days" in day.retention, day.retention)
        // Saved plans were an older idea of the same, and are gone.
        assertFalse(LegalContent.bundled.cookies.detail.any { "saved plan" in it.name.lowercase() || "plans" in it.name.lowercase() })
    }

    @Test
    fun `missing lists decode as empty`() {
        val sparse = legal("""{"app":"Odyssey","tagline":"t","year":2026,"copyright":"c"}""")
        assertTrue(sparse.about.isEmpty())
        assertTrue(sparse.privacy.isEmpty)
        assertTrue(sparse.disclaimer.isEmpty())
        assertTrue(sparse.attributions.isEmpty())
        assertTrue(sparse.authors.isEmpty())
    }

    @Test
    fun `the bundled copy is usable`() {
        val bundled = LegalContent.bundled
        assertEquals("Odyssey", bundled.app)
        assertTrue(bundled.tagline.isNotEmpty())
        assertTrue(bundled.copyright.isNotEmpty())
        assertTrue(bundled.about.size >= 2)
        assertFalse(bundled.privacy.isEmpty)
        assertTrue(bundled.privacy.detail.size >= 5)
        assertTrue(bundled.privacy.detail.all { it.heading.isNotEmpty() && it.body.isNotEmpty() })
        assertFalse(bundled.cookies.isEmpty)
        assertTrue(bundled.cookies.detail.any { it.name == "odyssey.prefs" })
        assertTrue(bundled.contactUrl.startsWith("https://"))
        // The policy has to say where a rights request goes.
        assertTrue(bundled.privacy.detail.any { it.body.contains(bundled.contactUrl) })
        // That route is a contact form: the compiled-in copy carries no email address.
        assertFalse(LegalContent.bundledJson.contains("@"))
        assertTrue(bundled.disclaimer.size >= 4)
        assertTrue(bundled.disclaimer.all { it.heading.isNotEmpty() && it.body.isNotEmpty() })
        assertTrue(bundled.attributions.any { it.name == "Google Maps Platform" })
        // It really is the compiled-in JSON, not the emergency stub.
        assertTrue(LegalContent.bundledJson.contains("\"disclaimer\""))
    }
}

// Twin of LegalClientTests in LegalTests.swift: the legal endpoint is unauthenticated and conditional.
class LegalClientTest {
    private fun client(transport: FakeTransport) = ApiClient("https://api.example.test", transport, { Instant.EPOCH })

    @Test
    fun `sends no token and no session request`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(200, payload, mapOf("ETag" to "W/\"abc\""))

        val fetch = assertIs<LegalFetch.Modified>(client(transport).legal(null))

        assertEquals("Odyssey", fetch.content.app)
        assertEquals("W/\"abc\"", fetch.etag)
        // No /v1/session, and nothing that could identify the caller.
        assertEquals(listOf("/v1/legal"), transport.paths)
        val request = transport.requests[0]
        assertEquals("GET", request.method)
        assertNull(request.header("Authorization"))
        assertNull(request.header("If-None-Match"))
        assertNull(request.body)
    }

    @Test
    fun `revalidates with if none match`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(304, "")

        assertEquals(LegalFetch.NotModified, client(transport).legal("W/\"abc\""))
        assertEquals("W/\"abc\"", transport.requests[0].header("If-None-Match"))
        assertNull(transport.requests[0].header("Authorization"))
    }

    @Test
    fun `an empty stored etag is not sent`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(200, payload)

        client(transport).legal("")
        assertNull(transport.requests[0].header("If-None-Match"))
    }

    @Test
    fun `a response without an etag is still usable`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(200, payload)

        assertNull(assertIs<LegalFetch.Modified>(client(transport).legal(null)).etag)
    }

    @Test
    fun `errors are mapped as usual`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(503, """{"error":{"code":"upstream_failed","message":"down"}}""")
        val api = client(transport)

        val thrown = errorOf { api.legal(null) }
        assertEquals("upstream_failed" to 503, thrown?.code to thrown?.status)
    }
}

/** In-memory [LegalStoring] that counts what the model asked of it. */
class MemoryLegalStore(content: LegalContent? = null, etag: String? = null) : LegalStoring {
    private var content: LegalContent? = content
    private var etag: String? = etag
    private val touches = mutableListOf<String>()

    var saveCount = 0
        private set

    val saved: StoredLegal? @Synchronized get() = content?.let { StoredLegal(it, etag) }
    val touched: List<String> @Synchronized get() = touches.toList()

    override fun load(): StoredLegal? = saved

    @Synchronized
    override fun save(content: LegalContent, etag: String?) {
        this.content = content
        this.etag = etag
        saveCount += 1
    }

    @Synchronized
    override fun touch(etag: String?) {
        if (etag != null) touches += etag
        this.etag = etag ?: this.etag
    }
}

/** Answers what the test says, and keeps which copy was asked about. */
private class FakeLegal : LegalFetching {
    var result: Result<LegalFetch> = Result.success(LegalFetch.NotModified)
    val etags = mutableListOf<String?>()

    override suspend fun legal(ifNoneMatch: String?): LegalFetch {
        etags += ifNoneMatch
        return result.getOrThrow()
    }
}

// Twin of LegalModelTests in LegalTests.swift: cache first, revalidate once.
class LegalModelTest {
    private fun makeModel(api: FakeLegal, store: MemoryLegalStore = MemoryLegalStore()) = LegalModel(api, store) to store

    @Test
    fun `renders the bundled copy before anything is fetched`() {
        val (model, _) = makeModel(FakeLegal())
        assertEquals(LegalContent.bundled, model.content)
        assertEquals(LegalContent.bundled.copyright, model.copyright)
        assertFalse(model.hasRefreshed)
    }

    @Test
    fun `renders the stored copy instantly and stores a fresh one`() = runTest {
        val api = FakeLegal()
        val stored = legal(payload)
        val store = MemoryLegalStore(stored, "W/\"old\"")
        val (model, _) = makeModel(api, store)

        // Instantly: nothing awaited yet.
        assertEquals(stored, model.content)

        val fresh = stored.copy(copyright = "© 2027 …")
        api.result = Result.success(LegalFetch.Modified(fresh, "W/\"new\""))
        model.refreshOnce()

        assertEquals("© 2027 …", model.content.copyright)
        assertEquals(fresh, store.saved?.content)
        assertEquals("W/\"new\"", store.saved?.etag)
        assertEquals(listOf<String?>("W/\"old\""), api.etags)
        assertTrue(model.hasRefreshed)
    }

    @Test
    fun `a 304 keeps what is already there`() = runTest {
        val api = FakeLegal()
        val stored = legal(payload)
        val store = MemoryLegalStore(stored, "W/\"abc\"")
        api.result = Result.success(LegalFetch.NotModified)
        val (model, _) = makeModel(api, store)

        model.refreshOnce()

        assertEquals(stored, model.content)
        assertEquals(0, store.saveCount) // nothing rewritten
        assertEquals(listOf("W/\"abc\""), store.touched)
        assertTrue(model.hasRefreshed)
    }

    @Test
    fun anOlderCopyOfTheTextsIsNotUsed() = runTest {
        val bundled = LegalContent.bundled
        assertTrue(bundled.updated.isNotEmpty())
        // Up to December 2026 they said nothing about when they were written.
        for (updated in listOf("", "2026-01-01")) {
            val old = legal(payload).copy(updated = updated)
            val api = FakeLegal()
            val (model, _) = makeModel(api, MemoryLegalStore(old, "W/\"old\""))
            assertEquals(bundled, model.content, updated)
            // Not asked "is it still that one", for the answer would be yes.
            api.result = Result.success(LegalFetch.Modified(old, "W/\"old\""))
            model.refreshOnce()
            assertEquals(bundled, model.content, updated)
        }
        val newer = legal(payload)
        assertEquals(newer, makeModel(FakeLegal(), MemoryLegalStore(newer, null)).first.content)
    }

    @Test
    fun `at most one fetch per launch`() = runTest {
        val api = FakeLegal()
        val (model, _) = makeModel(api)

        model.refreshOnce()
        model.refreshOnce()
        model.refreshOnce()

        assertEquals(1, api.etags.size)
    }

    @Test
    fun `failure falls back to the stored copy`() = runTest {
        val api = FakeLegal()
        api.result = Result.failure(offline())
        val stored = legal(payload)
        val (model, store) = makeModel(api, MemoryLegalStore(stored, null))

        model.refreshOnce()

        assertEquals(stored, model.content)
        assertEquals(0, store.saveCount)
        assertFalse(model.hasRefreshed) // a failed attempt may be retried later
    }

    @Test
    fun `failure with nothing stored falls back to the bundled copy`() = runTest {
        val api = FakeLegal()
        api.result = Result.failure(offline())
        val (model, _) = makeModel(api)

        model.refreshOnce()

        assertEquals(LegalContent.bundled, model.content)
        assertTrue(model.content.about.isNotEmpty()) // the panel still has something to show
    }
}
