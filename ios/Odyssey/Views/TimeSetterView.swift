import OdysseyKit
import SwiftUI

/// The time setter — not in the mockups, built from the same parts: glass panel, accent
/// hairline, mono labels, stat tiles, glow / ghost buttons. Opening hours are evaluated against
/// this wall-clock time at the searched location.
struct TimeSetterView: View {
    let model: PlannerModel
    @Environment(\.dismiss) private var dismiss
    @State private var selection: Date

    init(model: PlannerModel) {
        self.model = model
        _selection = State(initialValue: model.planningTime.date() ?? Date())
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text("Planning time").odyMono(Theme.accent)
                Spacer()
                if model.timeSource.isEdited {
                    Text("edited").odyMono(Theme.warning)
                }
            }

            Text("When are you heading out?")
                .odyFont(22, .medium, relativeTo: .title2)
                .tracking(-0.4)
                .foregroundStyle(Theme.text)
                .padding(.top, 6)
                .accessibilityAddTraits(.isHeader)

            Text("Opening hours are checked against this time at your location.")
                .odyFont(13)
                .foregroundStyle(Theme.muted)
                .padding(.top, 4)
                .fixedSize(horizontal: false, vertical: true)

            HStack(spacing: 10) {
                pickerTile("Date") {
                    DatePicker("Date", selection: $selection, displayedComponents: .date)
                }
                pickerTile("Time") {
                    DatePicker("Time", selection: $selection, displayedComponents: .hourAndMinute)
                        // Honour 12H · 24H whatever the device is set to.
                        .environment(\.locale, model.timeFormat.locale())
                        .id(model.timeFormat)
                }
            }
            .padding(.top, 16)

            HStack(spacing: 6) {
                ChipButton(title: "+1 h") { shift(hours: 1) }
                ChipButton(title: "This evening") { set(hour: 19, dayOffset: 0) }
                ChipButton(title: "Tomorrow 10:00") { set(hour: 10, dayOffset: 1) }
            }
            .padding(.top, 6)

            HStack(spacing: 10) {
                StatTile(label: "Weather", value: weatherValue, caption: model.context?.weather?.condition)
                StatTile(label: "Daylight", value: daylightValue, caption: model.sunsetText.map { "Sunset \($0)" })
            }
            .padding(.top, 8)

            HStack(spacing: 8) {
                Button("Now") {
                    Task { await model.resetTimeToNow() }
                    dismiss()
                }
                .buttonStyle(GhostButtonStyle())
                .frame(minWidth: 56, minHeight: Theme.hitTarget)
                .disabled(model.timeSource == .device)
                .opacity(model.timeSource == .device ? 0.45 : 1)

                TimeFormatControl(model: model)

                Button {
                    let time = WallClock(date: selection)
                    Task { await model.setTime(time) }
                    dismiss()
                } label: {
                    Text("Set time →").frame(maxWidth: .infinity, minHeight: 26)
                }
                .buttonStyle(GlowButtonStyle())
                .frame(minHeight: Theme.hitTarget)
            }
            .padding(.top, 16)
        }
        .padding(.horizontal, 22)
        .padding(.top, 26)
        .padding(.bottom, 12)
        .frame(maxHeight: .infinity, alignment: .top)
        .overlay(alignment: .top) { AccentHairline() }
        .tint(Theme.accent)
    }

    private func pickerTile<Picker: View>(_ label: String, @ViewBuilder picker: () -> Picker) -> some View {
        let shape = RoundedRectangle(cornerRadius: 12, style: .continuous)
        return VStack(alignment: .leading, spacing: 4) {
            Text(label).odyMono()
            picker()
                .labelsHidden()
                .datePickerStyle(.compact)
                .frame(minHeight: 36)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(shape.fill(Theme.text.opacity(0.03)))
        .overlay(shape.strokeBorder(Theme.hairline(0.08), lineWidth: 1))
    }

    private var weatherValue: String { model.temperatureText }

    private var daylightValue: String {
        guard model.context?.daylight != nil else { return "—" }
        // Follows the picker live, before the time is committed.
        let sunset = model.context?.daylight.flatMap { HoursLogic.minutes($0.sunset) } ?? 0
        return Format.daylight(remainingMinutes: max(0, sunset - WallClock(date: selection).minutesOfDay))
    }

    private func shift(hours: Int) {
        selection = Calendar.current.date(byAdding: .hour, value: hours, to: selection) ?? selection
    }

    private func set(hour: Int, dayOffset: Int) {
        let calendar = Calendar.current
        let base = calendar.date(byAdding: .day, value: dayOffset, to: model.deviceTime.date() ?? Date()) ?? Date()
        selection = calendar.date(bySettingHour: hour, minute: 0, second: 0, of: base) ?? selection
    }

    /// `21 Sep` — shown in the time pill when planning for another day.
    static func shortDate(_ time: WallClock) -> String {
        guard let date = time.date() else { return time.dateKey }
        return date.formatted(.dateTime.day().month(.abbreviated))
    }
}
