import OdysseyKit
import SwiftUI

/// State A — the location gate: a bottom glass sheet over the dimmed map, with a slowly rotating
/// dashed ring + amber dot standing in for the unknown position.
struct LocationGateView: View {
    @Bindable var model: PlannerModel
    let bottomSafeArea: CGFloat

    var body: some View {
        GeometryReader { proxy in
            ZStack(alignment: .bottom) {
                UnknownPositionRing()
                    .position(x: proxy.size.width / 2, y: proxy.size.height * 0.34)

                sheet
            }
            .frame(width: proxy.size.width, height: proxy.size.height, alignment: .bottom)
        }
    }

    private var sheet: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 10) {
                LogoMark(size: 22)
                Text("Odyssey").odyFont(16, .medium).foregroundStyle(Theme.text)
                Spacer()
                Text("● No GPS").odyMono(Theme.warning)
            }
            .padding(.bottom, 18)

            Text("Where are you?")
                .odyFont(24, .medium, relativeTo: .title)
                .tracking(-0.48)
                .foregroundStyle(Theme.text)
                .accessibilityAddTraits(.isHeader)

            Text("I couldn’t get your location. Tell me where you are and I’ll plan around it.")
                .odyFont(13.5)
                .lineSpacing(3)
                .foregroundStyle(Theme.muted)
                .padding(.top, 6)
                .padding(.bottom, 16)
                .fixedSize(horizontal: false, vertical: true)

            ZStack(alignment: .trailing) {
                OdyTextField(
                    placeholder: "City or neighbourhood", text: $model.locationText,
                    minHeight: 50, trailingInset: 80, submitLabel: .done
                ) { submit() }
                #if os(iOS)
                .textInputAutocapitalization(.words)
                .textContentType(.addressCity)
                #endif

                Button("Set") { submit() }
                    .buttonStyle(GlowButtonStyle(horizontalPadding: 12))
                    .frame(minHeight: Theme.hitTarget)
                    .padding(.trailing, 6)
                    .disabled(model.locationText.trimmingCharacters(in: .whitespaces).isEmpty)
            }

            if let error = model.locationError {
                Text(error)
                    .odyFont(12)
                    .foregroundStyle(Theme.warning)
                    .padding(.top, 8)
                    .fixedSize(horizontal: false, vertical: true)
                    .transition(.opacity)
            }

            HStack(spacing: 6) {
                ForEach(PlannerModel.quickLocations, id: \.self) { name in
                    ChipButton(title: name) {
                        Task { await model.pickLocation(name) }
                    }
                }
            }
            .padding(.top, 4)

            Button {
                Task { await model.useDeviceLocation() }
            } label: {
                Text("Allow location access").frame(maxWidth: .infinity, minHeight: 32)
            }
            .buttonStyle(SecondaryButtonStyle(cornerRadius: 14))
            .padding(.top, 10)
        }
        .padding(.top, 24)
        .padding(.horizontal, 22)
        .padding(.bottom, max(34, bottomSafeArea + 12))
        .overlay(alignment: .top) { AccentHairline() }
        .glass(SheetShape())
        .fadeUp()
        .animation(.easeOut(duration: 0.2), value: model.locationError)
    }

    private func submit() {
        Task { await model.submitLocationText() }
    }
}

/// Dashed 120px ring rotating every 20s with an amber "unknown position" dot.
private struct UnknownPositionRing: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var turning = false

    var body: some View {
        Circle()
            .strokeBorder(Theme.accent(0.5), style: StrokeStyle(lineWidth: 1, dash: [4, 4]))
            .frame(width: 120, height: 120)
            .rotationEffect(.degrees(turning ? 360 : 0))
            .overlay(Circle().fill(Theme.warning).frame(width: 6, height: 6).shadow(color: Theme.warning, radius: 6))
            .onAppear {
                guard !reduceMotion else { return }
                withAnimation(.linear(duration: 20).repeatForever(autoreverses: false)) { turning = true }
            }
            .accessibilityHidden(true)
    }
}

/// State B — centred glass toast with three pulsing dots.
struct LocatingToast: View {
    let message: String

    var body: some View {
        HStack(spacing: 12) {
            PulsingDots()
            Text(message).odyFont(14).foregroundStyle(Theme.textSecondary).lineLimit(1)
        }
        .padding(.horizontal, 22)
        .padding(.vertical, 16)
        .glass(cornerRadius: 14)
        .fadeUp()
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.updatesFrequently)
    }
}
