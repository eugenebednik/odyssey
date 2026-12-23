package com.eugenebednik.odyssey.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

// The Kotlin twin of the "Sharing a plan as a link" suite in PlanLinkTests.swift. AppLink and
// PlanLinkModel are ported with their own types.

/** Sharing a plan as a link. */
class SharePlanLinkTest {
    private suspend fun plannedModel(api: FakeApi): PlannerModel {
        api.searchResult = Result.success(Fixtures.response(Fixtures.manyVenues(3)))
        val model = testPlanner(api)
        model.useDeviceLocation()
        model.runQuick("museums")
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        model.planDay()
        return model
    }

    @Test
    fun `makes a link from the stops alone`() = runTest {
        val api = FakeApi()
        val model = plannedModel(api)
        val plan = assertNotNull(model.plan)

        val url = model.sharePlanLink()

        assertEquals("https://odyssey.eugenebednik.com/p/K7M2PQ4TXH", url)
        val (title, sent) = api.planLinkRequests.first()
        assertEquals(model.planTitle, title)
        assertEquals(plan.stops.map { it.name }, sent.stops.map { it.name })
        assertEquals(plan.stops[0].arrive, sent.stops[0].arrive)
        assertEquals(plan.date, sent.date)
        assertFalse(model.isSharingPlan)
    }

    @Test
    fun `a failed link says why and hands nothing to the share sheet`() = runTest {
        val api = FakeApi()
        val model = plannedModel(api)
        api.planLinkResult = Result.failure(ApiError.Transport("offline"))

        val url = model.sharePlanLink()

        assertNull(url)
        assertEquals("Can’t reach Odyssey. Check your connection.", model.toast?.message)
    }
}
