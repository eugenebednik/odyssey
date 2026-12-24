import OdysseyKit
import SwiftUI

/// The three steps. Which one is on screen, how its panel stands and what is on the map; the rest is
/// in the frame or in the step itself.
struct PlannerPage: View {
    let app: AppModel

    @Environment(\.windowFrame) private var window
    @State private var camera = MapCameraModel()
    @State private var size = PanelSize.half

    private var planner: PlannerModel { app.planner }

    var body: some View {
        PanelFrame(
            message: app.message, shape: shape, scene: app.mapScene(compact: !window.wide), camera: camera, step: step,
            share: planner.screen == .day ? (0.67, 0.72) : (0.67, 0.69), size: $size,
            open: planner.screen == .day ? planner.editStopID : planner.openVenueID, hasBar: hasBar, isWorking: planner.dayWork == .making, onPress: press
        ) {
            StepBar(planner: planner)
        } content: {
            VStack(alignment: .leading, spacing: 0) {
                if let trip = app.trips.running {
                    Strip(text: "You're in a group trip: \(trip.name)") {
                        Button("Open it") { Task { await app.trips.open(code: trip.code) } }
                    }
                    .padding(.bottom, 12)
                }
                switch planner.screen {
                case .say: SayView(planner: planner)
                case .where: WhereView(planner: planner)
                case .pick: PickView(planner: planner)
                case .day: DayView(planner: planner)
                }
            }
        } bar: {
            if planner.screen == .day { DayBar(planner: planner, trips: app.trips) } else { PickBar(planner: planner) }
        }
    }

    private var shape: PanelShape {
        switch planner.screen {
        case .say: planner.place == nil ? .middle : .card
        case .where: .middle
        // Only words and one button: no need to cover the map with an empty sheet.
        case .pick: !planner.searching && (planner.current?.state == .empty || planner.problem?.boxed == false) ? .content : .sheet
        case .day: .sheet
        }
    }

    /// Each search is a step of its own.
    private var step: String { planner.screen == .pick ? "pick \(planner.current?.id ?? 0)" : planner.screen.rawValue }

    private var hasBar: Bool {
        switch planner.screen {
        // "Say it" has the way on once there is enough for a day.
        case .say: planner.bar.kind != .none
        case .where: false
        // With nothing further out to look at, the list says what else to try.
        case .pick: planner.bar.kind != .none || planner.current?.state != .empty
        case .day: planner.mainAction != nil
        }
    }

    private func press(_ id: String) {
        if planner.screen == .day { planner.openStop(id) }
        // A list that is about to be replaced cannot be opened, on the map as little as in the panel.
        else if planner.screen == .pick, !planner.searching, planner.current?.state != .empty { planner.openRow(id) }
        else if planner.screen == .say {
            planner.earlierOpen = true
            planner.openRow(id)
        }
    }
}
