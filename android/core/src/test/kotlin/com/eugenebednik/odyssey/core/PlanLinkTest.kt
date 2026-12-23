package com.eugenebednik.odyssey.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

// The Kotlin twin of the AppLink and PlanLinkModel suites in
// ios/OdysseyKit/Tests/OdysseyKitTests/PlanLinkTests.swift. Its "Sharing a plan as a link" suite
// drives PlannerModel and lives with the planner's tests.

/** Links into the app. */
class AppLinkTest {
    @Test
    fun `reads both kinds of link`() {
        val cases = listOf(
            "https://odyssey.eugenebednik.com/t/K7M2PQ4T" to AppLink.Trip("K7M2PQ4T"),
            "https://odyssey.eugenebednik.com/p/K7M2PQ4TXH" to AppLink.Plan("K7M2PQ4TXH"),
            "odyssey://t/K7M2PQ4T" to AppLink.Trip("K7M2PQ4T"),
            "odyssey://p/K7M2PQ4TXH" to AppLink.Plan("K7M2PQ4TXH"),
        )
        for ((text, expected) in cases) {
            assertEquals(expected, AppLink.parse(text), text)
        }
    }

    @Test
    fun `ignores everything else`() {
        val cases = listOf(
            "https://odyssey.eugenebednik.com/",
            "https://odyssey.eugenebednik.com/privacy",
            "https://odyssey.eugenebednik.com/p/",
            "https://odyssey.eugenebednik.com/p/A/B",
            "https://odyssey.eugenebednik.com/x/K7M2PQ4T",
            "mailto:someone@example.com",
        )
        for (text in cases) {
            assertNull(AppLink.parse(text), text)
        }
    }
}

/** Opening a plan someone sent. */
class PlanLinkModelTest {
    private val linkJson =
        """{"sharedPlan":{"id":"K7M2PQ4TXH","title":"Museums · Sat 19 Dec","shareUrl":"https://x/p/K7M2PQ4TXH","sharedAt":"2026-12-20T10:00:00Z","expiresAt":"2027-01-19T10:00:00Z","plan":{"date":"2026-12-19","mode":"walk","stops":[{"name":"Museu do Fado","kind":"Museum","lat":38.7118,"lng":-9.1264,"arrive":"10:00","depart":"11:15"},{"name":"Ponto Final","lat":38.689,"lng":-9.172}]}}}"""

    private fun model(transport: FakeTransport) =
        PlanLinkModel(ApiClient("https://api.test", transport, accountStore = InMemoryAccountTokenStore()))

    @Test
    fun `shows the plan and can hand it to a trip`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, linkJson)
        val links = model(transport)

        links.open("K7M2PQ4TXH")

        val link = assertNotNull(links.link)
        assertEquals("K7M2PQ4TXH", links.openId)
        assertEquals("Museums · Sat 19 Dec", link.title)
        assertEquals(TravelMode.Walk, link.plan.mode)
        assertNull(link.plan.stops[1].kind)
        assertEquals(listOf("Museu do Fado", "Ponto Final"), link.tripStops.map { it.name })
        assertEquals("10:00", link.tripStops[0].arrive)
        // The id goes in the path, and nothing about where anyone is goes anywhere.
        assertEquals("/v1/plans/shared/K7M2PQ4TXH", transport.paths.last())
    }

    @Test
    fun `an expired link says so rather than blaming the connection`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(
            404,
            """{"error":{"code":"shared_plan_not_found","message":"That plan link has expired or is not valid."}}""",
        )
        val links = model(transport)

        links.open("K7M2PQ4TXH")

        assertEquals(PlanLinkModel.State.Gone, links.state)
    }

    @Test
    fun `no connection can be retried`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(java.io.IOException("The Internet connection appears to be offline."))
        val links = model(transport)

        links.open("K7M2PQ4TXH")
        assertEquals(PlanLinkModel.State.Offline, links.state)

        transport.enqueueSession()
        transport.enqueue(200, linkJson)
        links.retry()
        assertEquals("K7M2PQ4TXH", links.link?.id)

        links.close()
        assertNull(links.openId)
        assertNull(links.link)
    }
}
