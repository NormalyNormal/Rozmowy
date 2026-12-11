import SwiftUI
import CryptoKit
import CommonCrypto
import Security
import FirebaseAuth

/// Szybkie przelogowanie PIN-em: hasło konta zostaje tylko na tym iPhonie, w pęku kluczy,
/// zaszyfrowane kluczem wyprowadzonym z PIN-u. Po 5 błędnych PIN-ach hasło jest kasowane.
enum PinVault {
    static let maxAttempts = 5
    private static let service = "pl.rozmowy.pin"

    private struct Entry: Codable {
        var salt: Data
        var sealed: Data
        var attempts: Int
    }

    static func has(_ email: String) -> Bool { read(email) != nil }

    static func save(email: String, password: String, pin: String) -> Bool {
        var salt = Data(count: 16)
        guard salt.withUnsafeMutableBytes({ SecRandomCopyBytes(kSecRandomDefault, 16, $0.baseAddress!) }) == errSecSuccess,
              let key = deriveKey(pin: pin, salt: salt),
              let sealed = try? AES.GCM.seal(Data(password.utf8), using: key).combined else { return false }
        return write(email, Entry(salt: salt, sealed: sealed, attempts: 0))
    }

    enum Unlock { case password(String), wrong(left: Int), locked, missing }

    static func unlock(email: String, pin: String) -> Unlock {
        guard var entry = read(email) else { return .missing }
        if let key = deriveKey(pin: pin, salt: entry.salt),
           let box = try? AES.GCM.SealedBox(combined: entry.sealed),
           let data = try? AES.GCM.open(box, using: key),
           let password = String(data: data, encoding: .utf8) {
            if entry.attempts != 0 { entry.attempts = 0; _ = write(email, entry) }
            return .password(password)
        }
        entry.attempts += 1
        if entry.attempts >= maxAttempts { remove(email); return .locked }
        _ = write(email, entry)
        return .wrong(left: maxAttempts - entry.attempts)
    }

    static func remove(_ email: String) {
        SecItemDelete(query(email) as CFDictionary)
    }

    private static func query(_ email: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: email.lowercased()]
    }

    private static func read(_ email: String) -> Entry? {
        var q = query(email)
        q[kSecReturnData as String] = true
        var result: AnyObject?
        guard SecItemCopyMatching(q as CFDictionary, &result) == errSecSuccess, let data = result as? Data else { return nil }
        return try? JSONDecoder().decode(Entry.self, from: data)
    }

    private static func write(_ email: String, _ entry: Entry) -> Bool {
        guard let data = try? JSONEncoder().encode(entry) else { return false }
        SecItemDelete(query(email) as CFDictionary)
        var add = query(email)
        add[kSecValueData as String] = data
        add[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        return SecItemAdd(add as CFDictionary, nil) == errSecSuccess
    }

    private static func deriveKey(pin: String, salt: Data) -> SymmetricKey? {
        var derived = Data(count: 32)
        let pinData = Data(pin.utf8)
        let status = derived.withUnsafeMutableBytes { out in
            salt.withUnsafeBytes { saltBytes in
                pinData.withUnsafeBytes { pinBytes in
                    CCKeyDerivationPBKDF(CCPBKDFAlgorithm(kCCPBKDF2),
                                         pinBytes.baseAddress?.assumingMemoryBound(to: CChar.self), pinData.count,
                                         saltBytes.baseAddress?.assumingMemoryBound(to: UInt8.self), salt.count,
                                         CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), 200_000,
                                         out.baseAddress?.assumingMemoryBound(to: UInt8.self), 32)
                }
            }
        }
        return status == kCCSuccess ? SymmetricKey(data: derived) : nil
    }
}

private func isValidPin(_ pin: String) -> Bool { (4...6).contains(pin.count) && pin.allSatisfy(\.isNumber) }

/// Ustawienie PIN-u przed przelogowaniem: potwierdzenie hasłem, potem PIN dwa razy.
struct SetPinSheet: View {
    let email: String
    let onDone: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var password = ""
    @State private var pin = ""
    @State private var pin2 = ""
    @State private var busy = false
    @State private var message = ""

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    Text("Ustaw PIN do konta \(RecentAccounts.label(email)). Gdy wybierzesz je przy logowaniu, wpiszesz tylko PIN zamiast hasła.")
                        .font(.subheadline).foregroundStyle(Theme.soft)
                    Text("Hasło zostaje tylko na tym iPhonie, w pęku kluczy, zaszyfrowane Twoim PIN-em. Po 5 błędnych PIN-ach zostanie usunięte i trzeba będzie wpisać hasło.")
                        .font(.caption).foregroundStyle(Theme.muted)
                    RField(title: "Hasło do tego konta", text: $password, secure: true)
                    RField(title: "PIN (4–6 cyfr)", text: $pin, secure: true, keyboard: .numberPad)
                    RField(title: "Powtórz PIN", text: $pin2, secure: true, keyboard: .numberPad)
                    if !message.isEmpty { Text(message).font(.footnote).foregroundStyle(Theme.error) }
                    PrimaryButton(title: "Ustaw PIN i przeloguj", busy: busy, color: Theme.lime, action: save).padding(.top, 6)
                }
                .padding(20)
            }
            .background(Theme.ink)
            .navigationTitle("PIN do konta")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Anuluj") { dismiss() } } }
        }
    }

    private func save() {
        message = ""
        guard !password.isEmpty else { message = "Wpisz hasło do tego konta."; return }
        guard isValidPin(pin) else { message = "PIN musi mieć od 4 do 6 cyfr."; return }
        guard pin == pin2 else { message = "PIN-y się różnią."; return }
        guard let user = Auth.auth().currentUser else { message = "Nie jesteś zalogowany."; return }
        busy = true
        // Sprawdzamy hasło na serwerze, żeby nie zapisać złego.
        user.reauthenticate(with: EmailAuthProvider.credential(withEmail: email, password: password)) { _, error in
            busy = false
            if let error { message = friendlyAuthError(error); return }
            guard PinVault.save(email: email, password: password, pin: pin) else { message = "Nie udało się zapisać PIN-u."; return }
            password = ""; pin = ""; pin2 = ""
            dismiss()
            onDone()
        }
    }
}

/// Logowanie PIN-em na konto z listy ostatnich kont.
struct PinLoginSheet: View {
    let email: String
    let onPasswordInstead: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var pin = ""
    @State private var busy = false
    @State private var message = ""
    @FocusState private var focused: Bool

    var body: some View {
        NavigationStack {
            VStack(spacing: 16) {
                Image(systemName: "lock.fill").font(.largeTitle).foregroundStyle(Theme.lime).padding(.top, 30)
                Text(RecentAccounts.label(email)).font(.headline).foregroundStyle(Theme.soft)
                Text("Wpisz PIN do tego konta").font(.subheadline).foregroundStyle(Theme.muted)
                SecureField("PIN", text: $pin)
                    .keyboardType(.numberPad).textContentType(.oneTimeCode).focused($focused)
                    .multilineTextAlignment(.center).font(.title2.monospacedDigit())
                    .padding(14).background(Theme.panel, in: RoundedRectangle(cornerRadius: 14)).foregroundStyle(Theme.soft)
                    .frame(maxWidth: 220)
                    .onChange(of: pin) { pin = String(pin.filter(\.isNumber).prefix(6)) }
                if !message.isEmpty { Text(message).font(.footnote).foregroundStyle(Theme.error).multilineTextAlignment(.center) }
                PrimaryButton(title: "Zaloguj się", busy: busy, color: Theme.lime, action: submit).frame(maxWidth: 260)
                Button("Zaloguj się hasłem") { dismiss(); onPasswordInstead() }.font(.subheadline).foregroundStyle(Theme.muted)
                Spacer()
            }
            .padding(20)
            .frame(maxWidth: .infinity)
            .background(Theme.ink)
            .navigationTitle("Logowanie PIN-em")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Anuluj") { dismiss() } } }
            .onAppear { focused = true }
        }
    }

    private func submit() {
        guard isValidPin(pin) else { message = "PIN ma od 4 do 6 cyfr."; return }
        busy = true
        let entered = pin
        DispatchQueue.global(qos: .userInitiated).async {
            let result = PinVault.unlock(email: email, pin: entered)
            DispatchQueue.main.async {
                switch result {
                case .password(let password):
                    Auth.auth().signIn(withEmail: email, password: password) { _, error in
                        busy = false
                        if let error {
                            // Hasło zmieniło się gdzie indziej – stary zapis nie działa.
                            if (error as NSError).code == AuthErrorCode.wrongPassword.rawValue || (error as NSError).code == AuthErrorCode.invalidCredential.rawValue {
                                PinVault.remove(email)
                                message = "Hasło do konta się zmieniło. Zaloguj się hasłem i ustaw PIN ponownie."
                            } else { message = friendlyAuthError(error) }
                        } else { dismiss() }
                    }
                case .wrong(let left):
                    busy = false; pin = ""
                    message = "Zły PIN. Zostało prób: \(left)."
                case .locked:
                    busy = false; pin = ""
                    message = "Za dużo błędnych PIN-ów. Zapisane hasło usunięto – zaloguj się hasłem."
                case .missing:
                    busy = false
                    message = "Brak PIN-u dla tego konta. Zaloguj się hasłem."
                }
            }
        }
    }
}
