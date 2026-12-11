import SwiftUI
import FirebaseCore

@main
struct RozmowyApp: App {
    @StateObject private var session: Session

    init() {
        FirebaseApp.configure()
        _session = StateObject(wrappedValue: Session())
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(session)
                .preferredColorScheme(.dark)
                .tint(Theme.lime)
        }
    }
}

/// Wybiera ekran: logowanie, zmiana hasła startowego albo lista rozmów.
struct RootView: View {
    @EnvironmentObject var session: Session

    var body: some View {
        ZStack {
            Theme.ink.ignoresSafeArea()
            if session.user == nil {
                LoginView()
            } else if !session.profileLoaded {
                ProgressView().tint(Theme.lime)
            } else if session.profileMissing {
                CompleteProfileView()
            } else if session.profile?.mustChangePassword == true {
                SetPasswordView()
            } else {
                HomeView()
            }
        }
    }
}
