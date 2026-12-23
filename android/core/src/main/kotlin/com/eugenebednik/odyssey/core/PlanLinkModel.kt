package com.eugenebednik.odyssey.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.cancellation.CancellationException

/**
 * A plan someone sent, opened from its link. Read-only: nobody owns it, so nothing here can
 * change it. The screen showing it is up while [openId] is set.
 */
class PlanLinkModel(private val api: ApiClient) {
    sealed interface State {
        data object Loading : State
        data class Ready(val link: PlanLink) : State

        /** Expired, or never existed: the API answers both alike, and so does the app. */
        data object Gone : State
        data object Offline : State
    }

    var openId: String? by mutableStateOf(null)
        private set
    var state: State by mutableStateOf(State.Loading)
        private set

    private var generation = 0

    val link: PlanLink? get() = (state as? State.Ready)?.link

    suspend fun open(id: String) {
        openId = id
        load(id)
    }

    suspend fun retry() {
        val id = openId ?: return
        load(id)
    }

    fun close() {
        generation += 1
        openId = null
        state = State.Loading
    }

    private suspend fun load(id: String) {
        generation += 1
        val mine = generation
        state = State.Loading
        val next = try {
            State.Ready(api.planLink(id))
        } catch (_: ApiError.NotFound) {
            State.Gone
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            State.Offline
        }
        // A link opened after this one, or a closed screen, wins over a late answer.
        if (mine == generation) state = next
    }
}
