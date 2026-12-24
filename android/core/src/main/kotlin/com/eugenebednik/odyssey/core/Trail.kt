package com.eugenebednik.odyssey.core

import androidx.compose.runtime.mutableStateListOf
import kotlinx.serialization.Serializable

// The way back. One entry per step a person took, so that Back goes one step back inside Odyssey
// instead of leaving it.
//
// An entry holds names and small numbers only. Never words, a place, a place id or a coordinate:
// on the website it ends up in the browser's history, and it is the same entry here.

@Serializable(with = Screen.Serializer::class)
enum class Screen(val wire: String) {
    Say("say"), Where("where"), Pick("pick"), Day("day");

    object Serializer : WireEnumSerializer<Screen>("Screen", entries, { it.wire })
}

/** Everything that lies over a screen. Those of a group trip are here too: Back closes them alike. */
@Serializable(with = Sheet.Serializer::class)
enum class Sheet(val wire: String) {
    Where("where"), When("when"), Reach("reach"), Mode("mode"), NewDay("newDay"), Share("share"), Sent("sent"),
    SignIn("signIn"), TripName("tripName"), LastDay("lastDay"), Menu("menu"), DeleteAccount("deleteAccount"), LeaveTrip("leaveTrip"),
    EndTrip("endTrip"), RemovePlan("removePlan"), Person("person"), Report("report"), ReportDay("reportDay"), RemovePerson("removePerson");

    object Serializer : WireEnumSerializer<Sheet>("Sheet", entries, { it.wire })
}

@Serializable
data class Entry(
    /** A random number per launch: an entry of an earlier one has nothing to show any more. */
    val run: Int,
    val screen: Screen,
    /** Which search is on screen, counted from 1. 0 = none. */
    val n: Int = 0,
    /** A row of the list is open. Which one is remembered in memory only. */
    val open: Boolean = false,
    /** A stop of the day is open. The same. */
    val edit: Boolean = false,
    val sheet: Sheet? = null,
)

/** A plain list. It is snapshot state, so a screen knows by itself whether Back has somewhere to go. */
class MemoryTrail {
    private val list = mutableStateListOf<Entry>()
    private val listeners = mutableListOf<(Entry) -> Unit>()

    val entries: List<Entry> get() = list
    /** What the app is on now. */
    val current: Entry? get() = list.lastOrNull()

    /** Whether Back stays inside Odyssey. */
    val canGoBack: Boolean get() = list.size > 1

    fun push(entry: Entry) {
        list += entry
    }

    fun replace(entry: Entry) {
        if (list.isEmpty()) list += entry else list[list.lastIndex] = entry
    }

    /** One step back; the planner is told through [listen]. False = there is nothing to go back to. */
    fun back(): Boolean {
        if (list.size < 2) return false
        list.removeAt(list.lastIndex)
        listeners.toList().forEach { it(list.last()) }
        return true
    }

    /** [show] is handed the entry a person went back to. */
    fun listen(show: (Entry) -> Unit) {
        listeners += show
    }
}
