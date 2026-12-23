import AuthenticationServices
import CryptoKit
import Foundation

/// Sign in with Google on the phone, through the system's own browser sheet.
///
/// Deliberately no SDK: Google's OpenID Connect flow for installed apps, done by hand. The sheet
/// returns a one-time code (an iOS client may not ask for the token in the redirect: that is
/// the web's flow, and Google answers it with "Error 400: unsupported_response_type"), the app
/// trades the code for the ID token at Google's token endpoint, and the API verifies that token
/// exactly as it verifies the web's. PKCE stands in for the client secret an app cannot keep:
/// only the app that asked for a code can redeem it. `ASWebAuthenticationSession`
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
        let verifier = Self.randomToken(byteCount: 32)

        var components = URLComponents(string: "https://accounts.google.com/o/oauth2/v2/auth")!
        components.queryItems = [
            .init(name: "client_id", value: clientID),
            .init(name: "response_type", value: "code"),
            .init(name: "scope", value: "openid email profile"),
            .init(name: "redirect_uri", value: redirectURI),
            .init(name: "state", value: state),
            .init(name: "nonce", value: nonce),
            .init(name: "code_challenge", value: Self.codeChallenge(for: verifier)),
            .init(name: "code_challenge_method", value: "S256"),
            // Phones get handed round, and joining a trip as the wrong person is worse than a tap.
            .init(name: "prompt", value: "select_account"),
        ]

        let callback = try await present(components.url!, anchor: anchor)

        // The code comes back in the redirect's query.
        let query = URLComponents(url: callback, resolvingAgainstBaseURL: false)?.queryItems ?? []
        let value = { (name: String) in query.first(where: { $0.name == name })?.value }

        // "Cancel" on Google's consent page comes back as access_denied, not as a closed sheet.
        if value("error") == "access_denied" { throw Failure.cancelled }

        // The state is echoed; the nonce rides inside the token as a claim. Checking the wrong
        // one of those is exactly the bug that broke the web flow for an afternoon.
        guard value("state") == state, let code = value("code") else { throw Failure.unusableResponse }

        let idToken = try await redeem(code: code, verifier: verifier)
        guard Self.nonceClaim(of: idToken) == nonce else { throw Failure.unusableResponse }
        return idToken
    }

    /// Trades the one-time code for the ID token. Google sends an access token with it, which is
    /// dropped unread: Odyssey never calls a Google API on anybody's behalf.
    private func redeem(code: String, verifier: String) async throws -> String {
        var request = URLRequest(url: URL(string: "https://oauth2.googleapis.com/token")!)
        request.httpMethod = "POST"
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.httpBody = Self.formBody([
            ("grant_type", "authorization_code"),
            ("code", code),
            ("client_id", clientID),
            ("redirect_uri", redirectURI),
            ("code_verifier", verifier),
        ])

        let (data, response) = try await URLSession.shared.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200,
              let body = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let idToken = body["id_token"] as? String
        else { throw Failure.unusableResponse }
        return idToken
    }

    /// PKCE's S256 challenge: the verifier's SHA-256, base64url without padding (RFC 7636).
    static func codeChallenge(for verifier: String) -> String {
        Data(SHA256.hash(data: Data(verifier.utf8))).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    /// application/x-www-form-urlencoded, escaping everything but the unreserved characters (a
    /// code can hold a "/", and "+" would read as a space).
    private static func formBody(_ fields: [(String, String)]) -> Data {
        let unreserved = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")
        let encode = { (text: String) in text.addingPercentEncoding(withAllowedCharacters: unreserved) ?? text }
        return Data(fields.map { encode($0.0) + "=" + encode($0.1) }.joined(separator: "&").utf8)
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

    /// Hex, so it is also a valid PKCE verifier (43 to 128 unreserved characters) at 32 bytes.
    private static func randomToken(byteCount: Int = 16) -> String {
        var bytes = [UInt8](repeating: 0, count: byteCount)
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
