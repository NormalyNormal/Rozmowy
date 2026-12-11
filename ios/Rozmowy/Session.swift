import Foundation
import FirebaseAuth
import FirebaseFirestore

let schoolDomain = "szkola.rozmowy-android.web.app"
let termsVersion = "2026-12-06"
let termsURL = URL(string: "https://rozmowy-android.web.app/regulamin.html")!

func schoolEmail(login: String, code: String) -> String {
    "\(login.trimmingCharacters(in: .whitespaces).lowercased()).\(code.trimmingCharacters(in: .whitespaces).lowercased())@\(schoolDomain)"
}

struct Profile {
    var name: String
    var kid: Bool
    var schoolId: String
    var schoolRole: String
    var schoolLogin: String
    var mustChangePassword: Bool
    var isStudent: Bool { schoolRole == "student" }
}

/// Stan logowania i profil zalogowanej osoby.
final class Session: ObservableObject {
    @Published var user: User?
    @Published var profile: Profile?
    @Published var profileLoaded = false
    /// Konto istnieje, ale w bazie nie ma jego profilu (imienia i telefonu).
    @Published var profileMissing = false
    /// Krótki komunikat pokazywany na liście rozmów (np. wynik zakładania konta dziecka).
    @Published var notice = ""

    let db = Firestore.firestore()
    private var authHandle: AuthStateDidChangeListenerHandle?
    private var profileListener: ListenerRegistration?
    private var indexedEmail: String?

    init() {
        authHandle = Auth.auth().addStateDidChangeListener { [weak self] _, user in
            self?.userChanged(user)
        }
    }

    private func userChanged(_ user: User?) {
        profileListener?.remove()
        self.user = user
        profile = nil
        profileLoaded = false
        profileMissing = false
        guard let user else { return }
        if let email = user.email { RecentAccounts.add(email) }
        profileListener = db.collection("users").document(user.uid).addSnapshotListener(includeMetadataChanges: true) { [weak self] snap, _ in
            guard let self else { return }
            if let d = snap?.data() {
                profile = Profile(
                    name: d["displayName"] as? String ?? "Użytkownik",
                    kid: d["kid"] as? Bool ?? false,
                    schoolId: d["schoolId"] as? String ?? "",
                    schoolRole: d["schoolRole"] as? String ?? "",
                    schoolLogin: d["schoolLogin"] as? String ?? "",
                    mustChangePassword: d["mustChangePassword"] as? Bool ?? false)
            }
            // Pusta odpowiedź z pamięci telefonu jeszcze nic nie znaczy – czekamy na serwer.
            if let snap, snap.exists || !snap.metadata.isFromCache {
                profileMissing = !snap.exists
                profileLoaded = true
            }
            // Żeby inni znaleźli to konto po e-mailu (tak samo jak na Androidzie).
            if let email = user.email?.lowercased(), indexedEmail != email {
                indexedEmail = email
                db.collection("emailIndex").document(email).setData(["uid": user.uid])
            }
        }
    }

    func signOut() {
        CallCenter.shared.stop()
        CallCenter.shared.callsAllowed = true
        try? Auth.auth().signOut()
    }
}

/// Ostatnio używane konta na tym telefonie – tylko adresy, nigdy hasła.
enum RecentAccounts {
    private static let key = "recentAccounts"
    static var list: [String] { UserDefaults.standard.stringArray(forKey: key) ?? [] }
    static func add(_ email: String) {
        let clean = email.lowercased()
        UserDefaults.standard.set(Array(([clean] + list.filter { $0 != clean }).prefix(5)), forKey: key)
    }
    static func remove(_ email: String) { UserDefaults.standard.set(list.filter { $0 != email }, forKey: key) }
    /// (login, kod szkoły) dla loginu szkolnego.
    static func schoolParts(_ email: String) -> (String, String)? {
        guard email.hasSuffix("@" + schoolDomain) else { return nil }
        let local = email.split(separator: "@").first.map(String.init) ?? ""
        guard let dot = local.lastIndex(of: ".") else { return nil }
        return (String(local[..<dot]), String(local[local.index(after: dot)...]))
    }
    static func label(_ email: String) -> String {
        if let (login, code) = schoolParts(email) { return "🎓 \(login) · \(code)" }
        return email
    }
}

func friendlyAuthError(_ error: Error?) -> String {
    guard let error = error as NSError? else { return "Coś poszło nie tak." }
    switch AuthErrorCode(rawValue: error.code) {
    case .wrongPassword, .invalidCredential, .userNotFound: return "Nieprawidłowy e-mail, login lub hasło."
    case .emailAlreadyInUse: return "To konto już istnieje. Zaloguj się."
    case .weakPassword: return "Hasło musi mieć co najmniej 6 znaków."
    case .invalidEmail: return "Nieprawidłowy adres e-mail."
    case .networkError: return "Brak połączenia z internetem."
    case .tooManyRequests: return "Za dużo prób. Spróbuj za chwilę."
    case .requiresRecentLogin: return "Wyloguj się, zaloguj hasłem startowym i od razu zmień hasło."
    default: return error.localizedDescription
    }
}
