import AuthenticationServices
import Foundation
import OdysseyKit
import SwiftUI

/// Which sign-in the person chose on the trip screen, handed up to the app to carry out.
enum SignInChoice {
    /// Opens Google's sheet; the app runs it.
    case google
    /// Apple's sheet has already run — the system button does that itself — and this is how it ended.
    case apple(AppleSignIn.Outcome)
}

/// Sign in with Apple on the phone, through the system's own sheet.
///
/// The system's `SignInWithAppleButton` runs the request; this only sets it up and reads what
/// comes back. As with Google, nothing here decides who anybody is: the API checks the identity
/// token's signature against Apple's published keys, and its audience against our bundle id.
enum AppleSignIn {
    enum Outcome: Equatable {
        case signedIn(idToken: String, name: String?)
        case cancelled
        case failed
    }

    /// Asks for the name and the email. Apple offers that choice only on the first authorisation,
    /// and the person may answer with a relay address for the email, or share neither: accounts
    /// are keyed on Apple's id for the person, so either way works.
    static func configure(_ request: ASAuthorizationAppleIDRequest) {
        request.requestedScopes = [.fullName, .email]
    }

    static func outcome(of result: Result<ASAuthorization, Error>) -> Outcome {
        switch result {
        case .failure(let error):
            if let error = error as? ASAuthorizationError, error.code == .canceled { return .cancelled }
            return .failed
        case .success(let authorization):
            guard let credential = authorization.credential as? ASAuthorizationAppleIDCredential,
                  let data = credential.identityToken,
                  let idToken = String(data: data, encoding: .utf8),
                  !idToken.isEmpty
            else { return .failed }
            return .signedIn(idToken: idToken, name: name(from: credential.fullName))
        }
    }

    /// Before an account is deleted, Apple asks once more who this is. The API ends the sign-in there with
    /// the code that comes of it. Apple's sheet closed = they have thought better of it; anything else
    /// that goes wrong must not keep them from deleting.
    @MainActor
    static func confirm(with controller: AuthorizationController) async -> AppleAnswer {
        do {
            let result = try await controller.performRequest(ASAuthorizationAppleIDProvider().createRequest())
            guard case .appleID(let credential) = result,
                  let code = credential.authorizationCode.flatMap({ String(data: $0, encoding: .utf8) }),
                  let token = credential.identityToken.flatMap({ String(data: $0, encoding: .utf8) })
            else { return .unreachable }
            return .confirmed(AppleConfirmation(authorizationCode: code, identityToken: token))
        } catch let error as ASAuthorizationError where error.code == .canceled {
            return .cancelled
        } catch {
            return .unreachable
        }
    }

    /// Apple sends the name once, on the very first authorisation, and never inside the token, so
    /// it travels beside the token. The API uses it only when the token carries no name.
    static func name(from components: PersonNameComponents?) -> String? {
        guard let components else { return nil }
        let name = PersonNameComponentsFormatter.localizedString(from: components, style: .default)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return name.isEmpty ? nil : name
    }
}
