import AuthenticationServices
import CryptoKit
import Foundation

/// Sign in with Google on the phone, through the system's own browser sheet.
///
/// Deliberately no SDK. This is the same OpenID Connect flow the web app uses — ask Google's
/// authorization endpoint for an `id_token` and verify it server-side — so both clients behave
/// identically and there is one less dependency to keep current. `ASWebAuthenticationSession`
/// gives the sheet Apple requires: it runs out of process, so Odyssey never sees the password,
/// and the person can see the real accounts.google.com address bar.
///
/// Nothing here decides who anybody is. The API checks the token's signature against Google's
/// published keys and its audience; this just carries it.
@MainActor
final class GoogleSignIn: NSObject {
    enum Failure: Error, Equatable {
        case notConfigured
        case cancelled
        /// Came back without a token, or with one that does not answer this attempt.
        case unusableResponse
    }

    private let clientID: String
    private var session: ASWebAuthenticationSession?

    init(clientID: String) {
        self.clientID = clientID
    }

    var isConfigured: Bool { !clientID.isEmpty && !clientID.hasPrefix("$(") }

    /// Google's iOS clients redirect to the reversed client id, which is also the URL scheme
    /// the app registers. Built from the client id rather than written down twice, because two
    /// copies of the same string drift and the failure is an opaque redirect_uri_mismatch.
    var redirectScheme: String {
        "com.googleusercontent.apps." + clientID.replacingOccurrences(of: ".apps.googleusercontent.com", with: "")
    }

    private var redirectURI: String { redirectScheme + ":/oauth2redirect" }

    func signIn(presentingFrom anchor: ASPresentationAnchor?) async throws -> String {
        guard isConfigured else { throw Failure.notConfigured }

        let state = Self.randomToken()
        let nonce = Self.randomToken()

        var components = URLComponents(string: "https://accounts.google.com/o/oauth2/v2/auth")!
        components.queryItems = [
            .init(name: "client_id", value: clientID),
            .init(name: "response_type", value: "id_token"),
            .init(name: "scope", value: "openid email profile"),
            .init(name: "redirect_uri", value: redirectURI),
            .init(name: "state", value: state),
            .init(name: "nonce", value: nonce),
            // Phones get handed round, and joining a trip as the wrong person is worse than a tap.
            .init(name: "prompt", value: "select_account"),
        ]

        let callback = try await present(components.url!, anchor: anchor)

        // Google returns the token in the fragment, as on the web.
        let fragment = URLComponents(string: "?" + (callback.fragment ?? ""))?.queryItems ?? []
        let value = { (name: String) in fragment.first(where: { $0.name == name })?.value }

        // The state is echoed; the nonce rides inside the token as a claim. Checking the wrong
        // one of those is exactly the bug that broke the web flow for an afternoon.
        guard value("state") == state,
              let idToken = value("id_token"),
              Self.nonceClaim(of: idToken) == nonce
        else { throw Failure.unusableResponse }

        return idToken
    }

    private func present(_ url: URL, anchor: ASPresentationAnchor?) async throws -> URL {
        try await withCheckedThrowingContinuation { continuation in
            let session = ASWebAuthenticationSession(url: url, callbackURLScheme: redirectScheme) { callback, error in
                if let callback {
                    continuation.resume(returning: callback)
                } else if let error = error as? ASWebAuthenticationSessionError, error.code == .canceledLogin {
                    continuation.resume(throwing: Failure.cancelled)
                } else {
                    continuation.resume(throwing: error ?? Failure.unusableResponse)
                }
            }
            session.presentationContextProvider = self
            // A fresh session every time, so signing out actually offers the account picker
            // rather than silently returning whoever was signed in before.
            session.prefersEphemeralWebBrowserSession = true
            self.session = session
            session.start()
        }
    }

    private static func randomToken() -> String {
        var bytes = [UInt8](repeating: 0, count: 16)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        return bytes.map { String(format: "%02x", $0) }.joined()
    }

    /// The `nonce` claim, read without verifying anything — safe only because of what it is
    /// used for: checking the token answers this attempt before sending it to the API, which
    /// is what decides whether it is genuine.
    static func nonceClaim(of idToken: String) -> String? {
        let parts = idToken.split(separator: ".")
        guard parts.count >= 2 else { return nil }

        var base64 = String(parts[1]).replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        // Base64url strips padding; Foundation's decoder insists on it.
        base64 += String(repeating: "=", count: (4 - base64.count % 4) % 4)

        guard let data = Data(base64Encoded: base64),
              let claims = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else { return nil }

        return claims["nonce"] as? String
    }
}

extension GoogleSignIn: ASWebAuthenticationPresentationContextProviding {
    nonisolated func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        MainActor.assumeIsolated {
            #if os(iOS)
            ASPresentationAnchor()
            #else
            ASPresentationAnchor()
            #endif
        }
    }
}
