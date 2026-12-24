import OdysseyKit
import SwiftUI

/// The invitation. It asks for the one thing that is needed, a name, and says before the button what
/// joining means. It is shown only when the link leads somewhere.
struct InviteView: View {
    let trips: TripModel
    let code: String
    let back: () -> Void

    @State private var name = ""
    @FocusState private var isFocused: Bool
    @Environment(\.windowFrame) private var window

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Button(action: back) { Label("Back", systemImage: "chevron.left").labelStyle(TightLabelStyle()) }
                .buttonStyle(LinkButtonStyle())
                .padding(.top, -10)
            if !window.sideways { BrandLine().padding(.top, 2).padding(.bottom, 14) }
            Text("A friend invited you to a group trip").odyHeading().stepHeading()
            Text("You'll see the plan for the day and where to meet the others. No account needed.").odyLine().padding(.top, 4)
            Text("Your name, so the others know who joined").odyLabel().padding(.top, 16).padding(.bottom, 6).accessibilityHidden(true)
            OdyTextField(label: "Your name, so the others know who joined", placeholder: "For example: Sam", text: $name, isFocused: $isFocused, submit: join)
                .padding(.trailing, 12)
                .odyField(isFocused: isFocused)
                #if os(iOS)
                .textContentType(.givenName)
                .textInputAutocapitalization(.words)
                #endif
            if let error = trips.error { WrongText(error).padding(.top, 8) }
            Button(trips.busy ? "Joining" : "Agree and join", action: join)
                .buttonStyle(OdyButtonStyle(.glow))
                .disabled(trips.busy)
                .padding(.top, 14)
            AgreeLine(by: "joining").padding(.top, 2)
            Text("Nobody sees where you are unless you turn that on inside.").odyQuiet().padding(.top, 8)
        }
        .onAppear { name = trips.inviteName }
        .onChange(of: name) {
            if name.count > 40 { name = String(name.prefix(40)) }
            trips.dismissError()
        }
    }

    private func join() {
        guard !trips.busy else { return }
        isFocused = false
        Task {
            await trips.join(code: code, displayName: name)
            if trips.error != nil { isFocused = true }
        }
    }
}
