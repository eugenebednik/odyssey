package com.eugenebednik.odyssey.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

class SmokeTest {
    @Test
    fun decodesTheContractExample() {
        val response = OdysseyJson.decodeFromString(VenueSearchResponse.serializer(), Fixtures.contractSearchJson)
        assertEquals(HoursStatus.Open, response.venues.single().hours.status)
        assertEquals("Praised in visitor reviews", response.venues.single().tryThis.provenanceText)
    }

    @Test
    fun theBundledLegalCopyLoads() {
        assertEquals(12, LegalContent.bundled.privacy.detail.size)
        assertEquals(5, LegalContent.bundled.cookies.detail.size)
    }

    @Test
    fun aSessionIsFetchedOnceAndSent() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, """{"results":[]}""")
        val api = ApiClient("http://api.test", transport)
        assertEquals(emptyList(), api.searchLocations("Lisbon"))
        assertEquals(listOf("/v1/session", "/v1/locations/search"), transport.paths)
        assertEquals("""{"client":"android"}""", transport.requests[0].bodyText)
        assertEquals("Bearer tok-1", transport.requests[1].header("Authorization"))
    }
}
