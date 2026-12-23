package com.eugenebednik.odyssey.ui

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.eugenebednik.odyssey.core.Format
import com.eugenebednik.odyssey.core.HoursLogic
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.TimeFormat
import com.eugenebednik.odyssey.core.TimeSource
import com.eugenebednik.odyssey.core.WallClock
import com.eugenebednik.odyssey.theme.AccentHairline
import com.eugenebednik.odyssey.theme.ChipButton
import com.eugenebednik.odyssey.theme.GhostButton
import com.eugenebednik.odyssey.theme.GlowButton
import com.eugenebednik.odyssey.theme.MonoLabel
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.StatTile
import com.eugenebednik.odyssey.theme.glass
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.max

/**
 * The time setter: not in the mockups, built from the same parts: glass panel, accent hairline,
 * mono labels, stat tiles, glow / ghost buttons. Opening hours are evaluated against this
 * wall-clock time at the searched location.
 *
 * The date and time tiles work like the iPhone's compact pickers: each shows its value, and a tap
 * opens the full picker over the sheet. Nothing reaches the model until "Set time".
 */
@Composable
fun TimeSetterView(model: PlannerModel, onDone: () -> Unit) {
    val scope = LocalAppScope.current
    var selection by rememberSaveable { mutableStateOf(model.planningTime.toLocalDateTime() ?: LocalDateTime.now()) }
    var picking by rememberSaveable { mutableStateOf<Picking?>(null) }
    val edited = model.timeSource.isEdited

    Box(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 26.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MonoLabel("Planning time", color = Nocturne.accent)
                Spacer(Modifier.weight(1f))
                if (edited) MonoLabel("edited", color = Nocturne.warning)
            }

            Text(
                "When are you heading out?",
                style = OdyType.body(22, FontWeight.Medium).copy(letterSpacing = (-0.4).sp),
                modifier = Modifier.padding(top = 6.dp).semantics { heading() },
            )

            Text(
                "Opening hours are checked against this time at your location.",
                style = OdyType.body(13, color = Nocturne.muted),
                modifier = Modifier.padding(top = 4.dp),
            )

            Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PickerTile(
                    label = "Date",
                    value = selection.toLocalDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)),
                    actionLabel = "Change date",
                    onClick = { picking = Picking.Date },
                    modifier = Modifier.weight(1f),
                )
                PickerTile(
                    label = "Time",
                    value = WallClock.of(selection).clockText(model.timeFormat),
                    actionLabel = "Change time",
                    onClick = { picking = Picking.Time },
                    modifier = Modifier.weight(1f),
                )
            }

            // Wraps onto a second line rather than squeezing when the font is large.
            FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ChipButton("+1 h", onClick = { selection = selection.plusHours(1) })
                ChipButton("This evening", onClick = { selection = preset(model, hour = 19, dayOffset = 0) })
                ChipButton("Tomorrow 10:00", onClick = { selection = preset(model, hour = 10, dayOffset = 1) })
            }

            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile("Weather", model.temperatureText, Modifier.weight(1f), caption = model.context?.weather?.condition)
                StatTile(
                    "Daylight",
                    daylightValue(model, selection),
                    Modifier.weight(1f),
                    caption = model.sunsetText?.let { "Sunset $it" },
                )
            }

            Row(
                Modifier.padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GhostButton(
                    "Now",
                    onClick = {
                        scope.launch { model.resetTimeToNow() }
                        onDone()
                    },
                    enabled = model.timeSource != TimeSource.Device,
                    modifier = Modifier.widthIn(min = 56.dp),
                )
                TimeFormatControl(model)
                GlowButton(
                    "Set time →",
                    onClick = {
                        val time = WallClock.of(selection)
                        scope.launch { model.setTime(time) }
                        onDone()
                    },
                    fillWidth = true,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        AccentHairline(Modifier.align(Alignment.TopCenter))
    }

    when (picking) {
        Picking.Date -> DateDialog(selection.toLocalDate(), onDismiss = { picking = null }) { date ->
            selection = LocalDateTime.of(date, selection.toLocalTime())
            picking = null
        }
        Picking.Time -> TimeDialog(selection.toLocalTime(), model.timeFormat, onDismiss = { picking = null }) { time ->
            selection = LocalDateTime.of(selection.toLocalDate(), time)
            picking = null
        }
        null -> Unit
    }
}

private enum class Picking { Date, Time }

/** `21 Sep` (or `Sep 21`, as the phone's language orders it): the time pill when planning for another day. */
fun shortPlanDate(time: WallClock, locale: Locale = Locale.getDefault()): String {
    val date = time.toLocalDateTime()?.toLocalDate() ?: return time.dateKey
    return date.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "dMMM"), locale))
}

@Composable
private fun PickerTile(label: String, value: String, actionLabel: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier
            .clip(shape)
            .background(Nocturne.text.copy(alpha = 0.03f))
            .border(1.dp, Nocturne.hairline(0.08f), shape)
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = "$label $value"
                onClick(label = actionLabel) { onClick(); true }
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MonoLabel(label)
        // The value in the iPhone's compact-picker capsule.
        Box(
            Modifier
                .defaultMinSize(minHeight = 36.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Nocturne.text.copy(alpha = 0.08f))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(value, style = OdyType.body(15, color = Nocturne.accentText), maxLines = 1)
        }
    }
}

/** Follows the picker live, before the time is committed. */
private fun daylightValue(model: PlannerModel, selection: LocalDateTime): String {
    val daylight = model.context?.daylight ?: return "—"
    val sunset = HoursLogic.minutes(daylight.sunset) ?: 0
    return Format.daylight(max(0, sunset - WallClock.of(selection).minutesOfDay))
}

private fun preset(model: PlannerModel, hour: Int, dayOffset: Long): LocalDateTime {
    // "This evening" and "Tomorrow" at the place, where it can already be another day.
    val base = model.placeTime.toLocalDateTime() ?: LocalDateTime.now()
    return LocalDateTime.of(base.toLocalDate().plusDays(dayOffset), LocalTime.of(hour, 0))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateDialog(initial: LocalDate, onDismiss: () -> Unit, onPick: (LocalDate) -> Unit) {
    // The Material date picker counts days in UTC milliseconds.
    val state = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    val colors = DatePickerDefaults.colors(
        containerColor = Nocturne.panel,
        titleContentColor = Nocturne.mutedDim,
        headlineContentColor = Nocturne.text,
        weekdayContentColor = Nocturne.muted,
        subheadContentColor = Nocturne.muted,
        navigationContentColor = Nocturne.text,
        yearContentColor = Nocturne.textSecondary,
        currentYearContentColor = Nocturne.accentText,
        selectedYearContentColor = Nocturne.canvasDeep,
        selectedYearContainerColor = Nocturne.accent,
        dayContentColor = Nocturne.textSecondary,
        selectedDayContentColor = Nocturne.canvasDeep,
        selectedDayContainerColor = Nocturne.accent,
        todayContentColor = Nocturne.accentText,
        todayDateBorderColor = Nocturne.accent,
        dividerColor = Nocturne.hairline(),
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            GhostButton("Done", onClick = {
                state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) } ?: onDismiss()
            })
        },
        dismissButton = { GhostButton("Cancel", onClick = onDismiss, color = Nocturne.textTertiary) },
        colors = colors,
    ) {
        DatePicker(state = state, colors = colors, showModeToggle = false)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(initial: LocalTime, format: TimeFormat, onDismiss: () -> Unit, onPick: (LocalTime) -> Unit) {
    // Honour 12H · 24H whatever the phone is set to.
    val state = rememberTimePickerState(initial.hour, initial.minute, is24Hour = format == TimeFormat.H24)
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .glass(Nocturne.Radius.card, tint = 0.96f)
                .padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MonoLabel("Time", color = Nocturne.accent, modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp))
            TimePicker(
                state = state,
                colors = TimePickerDefaults.colors(
                    clockDialColor = Nocturne.canvas,
                    clockDialSelectedContentColor = Nocturne.canvasDeep,
                    clockDialContentColor = Nocturne.textSecondary,
                    selectorColor = Nocturne.accent,
                    containerColor = Nocturne.panel,
                    periodSelectorBorderColor = Nocturne.accent(0.35f),
                    periodSelectorSelectedContainerColor = Nocturne.accent(0.16f),
                    periodSelectorContainerColor = Nocturne.canvas,
                    periodSelectorSelectedContentColor = Nocturne.accentText,
                    periodSelectorContentColor = Nocturne.muted,
                    timeSelectorSelectedContainerColor = Nocturne.accent(0.16f),
                    timeSelectorContainerColor = Nocturne.canvas,
                    timeSelectorSelectedContentColor = Nocturne.accentText,
                    timeSelectorContentColor = Nocturne.textSecondary,
                ),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                GhostButton("Cancel", onClick = onDismiss, color = Nocturne.textTertiary)
                GhostButton("Done", onClick = { onPick(LocalTime.of(state.hour, state.minute)) })
            }
        }
    }
}
