import Foundation
import Observation
import OdysseyKit

/// Carries out the sign-in somebody chose and hands the identity token to the trips. What goes
/// wrong before our server is asked is kept here, for the buttons to say.
@MainActor
@Observable
final class SignInFlow {
    private(set) var problem: String?
    /// A provider's own window is up.
    private(set) var waiting = false

    @ObservationIgnored private let trips: TripModel
    @ObservationIgnored private let google: GoogleSignIn
    @ObservationIgnored private let config: AppConfig

    init(trips: TripModel, config: AppConfig) {
        self.trips = trips
        self.config = config
        google = GoogleSignIn(clientID: config.googleClientID)
    }

    func choose(_ choice: SignInChoice) {
        guard !waiting, !trips.busy else { return }
        problem = nil
        trips.dismissError()
        switch choice {
        case .google: Task { await withGoogle() }
        case .apple(.signedIn(let idToken, let name)): Task { await trips.signIn(provider: "apple", idToken: idToken, name: name) }
        // Closing the window is a choice, and nothing to talk about.
        case .apple(.cancelled): break
        case .apple(.failed): problem = "Signing in with Apple didn't work. Try again."
        }
    }

    /// What went wrong the last time is old by the time the buttons are shown again.
    func forget() {
        problem = nil
        trips.dismissError()
    }

    private func withGoogle() async {
        guard google.isConfigured else {
            #if DEBUG
            // The API of a development machine has a stand-in for the providers; the real one refuses it.
            if ["localhost", "127.0.0.1"].contains(config.apiBaseURL.host()) {
                return await trips.signIn(provider: "google", idToken: "mock:google-local:local@example.com:Traveller", name: nil)
            }
            #endif
            problem = "Signing in with Google isn't set up in this version. Use Apple instead."
            return
        }
        waiting = true
        defer { waiting = false }
        do {
            let idToken = try await google.signIn(presentingFrom: nil)
            await trips.signIn(provider: "google", idToken: idToken, name: nil)
        } catch GoogleSignIn.Failure.cancelled {
            // The same: they closed it.
        } catch {
            problem = "Signing in with Google didn't work. Try again."
        }
    }
}
