import SwiftUI
import FirebaseAuth
import FirebaseFirestore

/// Logowanie e-mailem, loginem szkolnym albo zakładanie konta.
struct LoginView: View {
    enum Mode { case email, school, register }
    @EnvironmentObject var session: Session
    @State private var mode: Mode = .email
    @State private var name = ""
    @State private var phone = ""
    @State private var code = ""
    @State private var email = ""
    @State private var password = ""
    @State private var terms = false
    @State private var busy = false
    @State private var message = ""
    @State private var recent = RecentAccounts.list
    @State private var kidSignup = false
    @State private var pinAccount: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                BrandMark().padding(.top, 30)
                Text(title).font(.system(size: 30, weight: .bold)).foregroundStyle(Theme.soft).padding(.top, 14)
                Text(subtitle).font(.subheadline).foregroundStyle(Theme.muted).padding(.bottom, 10)

                if mode == .email && !recent.isEmpty {
                    Text("OSTATNIO UŻYWANE KONTA").font(.caption.bold()).foregroundStyle(Theme.muted)
                    ForEach(recent, id: \.self) { account in
                        HStack {
                            Button {
                                if PinVault.has(account) { message = ""; pinAccount = account; return }
                                if let (login, school) = RecentAccounts.schoolParts(account) {
                                    code = school; email = login; mode = .school
                                } else { email = account }
                                password = ""; message = ""
                            } label: {
                                HStack {
                                    Text(RecentAccounts.label(account)).foregroundStyle(Theme.soft).frame(maxWidth: .infinity, alignment: .leading)
                                    if PinVault.has(account) {
                                        Label("PIN", systemImage: "lock.fill").font(.caption.bold()).foregroundStyle(Theme.lime)
                                    }
                                }
                            }
                            Button { RecentAccounts.remove(account); PinVault.remove(account); recent = RecentAccounts.list } label: { Image(systemName: "xmark").foregroundStyle(Theme.muted) }
                        }
                        .padding(12).background(email == account ? Theme.panel2 : Theme.panel, in: RoundedRectangle(cornerRadius: 12))
                    }
                    Text("Wybierz konto i wpisz hasło (albo PIN 🔒) lub zaloguj się na inne.").font(.caption).foregroundStyle(Theme.muted).padding(.bottom, 6)
                }

                if mode == .register {
                    RField(title: "Nazwa wyświetlana", text: $name)
                    RField(title: "Numer telefonu z kierunkowym, np. +48…", text: $phone, keyboard: .phonePad)
                }
                if mode == .school { RField(title: "Kod szkoły", text: $code, keyboard: .asciiCapable) }
                RField(title: mode == .school ? "Login, np. jan.kowalski" : "Adres e-mail", text: $email, keyboard: .emailAddress)
                RField(title: mode == .register ? "Hasło (min. 6 znaków)" : "Hasło", text: $password, secure: true)

                if mode == .register {
                    Toggle(isOn: $terms) {
                        Text("Akceptuję regulamin i politykę prywatności oraz mam co najmniej 16 lat").font(.footnote).foregroundStyle(Theme.soft)
                    }.tint(Theme.lime)
                    Link("Przeczytaj regulamin", destination: termsURL).font(.footnote.bold())
                } else {
                    Link("Logując się, akceptujesz regulamin i politykę prywatności.", destination: termsURL).font(.caption).foregroundStyle(Theme.muted)
                }
                if !message.isEmpty { Text(message).font(.footnote).foregroundStyle(Theme.error) }

                PrimaryButton(title: mode == .register ? "Utwórz konto" : "Zaloguj się", busy: busy, color: mode == .school ? Theme.blue : Theme.lime, action: submit)
                    .padding(.top, 6)

                // Każda droga osobno: konto zwykłe, konto dziecka i login szkolny.
                VStack(spacing: 14) {
                    if mode == .school {
                        Button("Mam zwykłe konto · zaloguj się e-mailem") { mode = .email; message = "" }
                            .font(.subheadline.bold()).foregroundStyle(Theme.blue)
                        Text("Zapomniałeś hasła? Poproś nauczyciela o nowy login.").font(.caption).foregroundStyle(Theme.muted)
                    } else {
                        Button(mode == .register ? "Mam już konto · Zaloguj się" : "Nie masz konta? Zarejestruj się") {
                            mode = mode == .register ? .email : .register; message = ""
                        }
                        .font(.subheadline.bold()).foregroundStyle(Theme.lime)

                        Button { kidSignup = true; message = "" } label: {
                            HStack(spacing: 8) {
                                KidsMark(size: 26)
                                Text("Załóż konto dla dziecka").font(.subheadline.bold()).foregroundStyle(KidTheme.sun)
                            }
                        }

                        HStack {
                            Rectangle().fill(Theme.panel2).frame(height: 1)
                            Text("albo").font(.caption).foregroundStyle(Theme.muted)
                            Rectangle().fill(Theme.panel2).frame(height: 1)
                        }

                        Button { mode = .school; message = "" } label: {
                            Text("🎓  Zaloguj się loginem szkolnym").font(.subheadline.bold()).foregroundStyle(Theme.blue)
                                .frame(maxWidth: .infinity).padding(.vertical, 14)
                                .overlay(RoundedRectangle(cornerRadius: 12).stroke(Theme.blue, lineWidth: 1.2))
                        }
                    }
                }
                .frame(maxWidth: .infinity).padding(.top, 10)
            }
            .padding(24)
            // Na dużym ekranie (iPhone Duo rozłożony) formularz zostaje wąską kolumną na środku.
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .sheet(isPresented: $kidSignup) { KidSignupView() }
        .sheet(isPresented: Binding(get: { pinAccount != nil }, set: { if !$0 { pinAccount = nil; recent = RecentAccounts.list } })) {
            if let account = pinAccount {
                PinLoginSheet(email: account) {
                    // Logowanie hasłem zamiast PIN-u.
                    if let (login, school) = RecentAccounts.schoolParts(account) { code = school; email = login; mode = .school }
                    else { email = account }
                    password = ""
                }
            }
        }
    }

    private var title: String {
        switch mode { case .email: "Witaj ponownie"; case .school: "Login szkolny"; case .register: "Załóż konto" }
    }
    private var subtitle: String {
        switch mode {
        case .email: "Zaloguj się, aby otworzyć swoje rozmowy."
        case .school: "Kod szkoły, login i hasło dostajesz od nauczyciela."
        case .register: "Konto pozwoli rozmawiać z dowolnego miejsca."
        }
    }

    private func submit() {
        message = ""
        let address = mode == .school ? (code.isEmpty || email.isEmpty ? "" : schoolEmail(login: email, code: code))
                                      : email.trimmingCharacters(in: .whitespaces).lowercased()
        guard !address.isEmpty, !password.isEmpty else { message = "Uzupełnij wszystkie pola."; return }
        busy = true
        switch mode {
        case .register:
            let phoneNumber = normalizePhone(phone)
            guard name.trimmingCharacters(in: .whitespaces).count >= 2, phoneNumber.count >= 8 else {
                busy = false; message = "Podaj nazwę i numer telefonu z kierunkowym."; return
            }
            guard terms else { busy = false; message = "Aby założyć konto, zaakceptuj regulamin."; return }
            Auth.auth().createUser(withEmail: address, password: password) { result, error in
                guard let uid = result?.user.uid else { busy = false; message = friendlyAuthError(error); return }
                session.db.collection("users").document(uid).setData([
                    "displayName": String(name.trimmingCharacters(in: .whitespaces).prefix(32)), "phoneNumber": phoneNumber,
                    "createdAt": FieldValue.serverTimestamp(), "termsVersion": termsVersion, "termsAcceptedAt": FieldValue.serverTimestamp()
                ]) { _ in busy = false }
            }
        default:
            Auth.auth().signIn(withEmail: address, password: password) { _, error in
                busy = false
                if let error { message = mode == .school ? "Nie udało się zalogować. Sprawdź kod szkoły, login i hasło." : friendlyAuthError(error) }
            }
        }
    }
}

func normalizePhone(_ raw: String) -> String {
    let digits = raw.filter { $0.isNumber || $0 == "+" }
    if digits.hasPrefix("+") { return digits }
    if digits.hasPrefix("00") { return "+" + digits.dropFirst(2) }
    if digits.count == 9 { return "+48" + digits }
    return digits
}

/// Pierwsze logowanie loginem szkolnym: hasło startowe trzeba zamienić na własne.
struct SetPasswordView: View {
    @EnvironmentObject var session: Session
    @State private var first = ""
    @State private var second = ""
    @State private var busy = false
    @State private var message = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("🔑").font(.system(size: 40))
            Text("Ustaw swoje hasło").font(.system(size: 28, weight: .bold)).foregroundStyle(Theme.soft)
            Text("Hasło startowe od nauczyciela zamień na własne. Nie mów go nikomu.").font(.subheadline).foregroundStyle(Theme.muted)
            RField(title: "Nowe hasło (min. 6 znaków)", text: $first, secure: true).padding(.top, 10)
            RField(title: "Powtórz hasło", text: $second, secure: true)
            if !message.isEmpty { Text(message).font(.footnote).foregroundStyle(Theme.error) }
            PrimaryButton(title: "Zapisz hasło", busy: busy, color: Theme.blue) {
                if first.count < 6 { message = "Hasło musi mieć co najmniej 6 znaków."; return }
                if first != second { message = "Hasła się różnią."; return }
                guard let user = session.user else { return }
                busy = true
                user.updatePassword(to: first) { error in
                    if let error { busy = false; message = friendlyAuthError(error); return }
                    session.db.collection("users").document(user.uid).updateData(["mustChangePassword": false]) { _ in busy = false }
                }
            }
            Button("Wyloguj") { session.signOut() }.foregroundStyle(Theme.muted).frame(maxWidth: .infinity)
        }
        .padding(24)
        .frame(maxWidth: 520)
    }
}

/// Konto bez profilu w bazie: prosimy o nazwę i telefon, tak jak przy rejestracji.
struct CompleteProfileView: View {
    @EnvironmentObject var session: Session
    @State private var name = ""
    @State private var phone = ""
    @State private var terms = false
    @State private var busy = false
    @State private var message = ""

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                BrandMark().padding(.top, 30)
                Text("Uzupełnij profil").font(.system(size: 28, weight: .bold)).foregroundStyle(Theme.soft).padding(.top, 14)
                Text("Konto \(session.user?.email ?? "") nie ma jeszcze profilu w Rozmowach. Podaj nazwę, którą zobaczą znajomi, i numer telefonu.")
                    .font(.subheadline).foregroundStyle(Theme.muted).padding(.bottom, 10)
                RField(title: "Nazwa wyświetlana", text: $name)
                RField(title: "Numer telefonu z kierunkowym, np. +48…", text: $phone, keyboard: .phonePad)
                Toggle(isOn: $terms) {
                    Text("Akceptuję regulamin i politykę prywatności oraz mam co najmniej 16 lat").font(.footnote).foregroundStyle(Theme.soft)
                }.tint(Theme.lime)
                Link("Przeczytaj regulamin", destination: termsURL).font(.footnote.bold())
                if !message.isEmpty { Text(message).font(.footnote).foregroundStyle(Theme.error) }
                PrimaryButton(title: "Zapisz profil", busy: busy, action: save).padding(.top, 6)
                Button("Wyloguj") { session.signOut() }.foregroundStyle(Theme.muted).frame(maxWidth: .infinity).padding(.top, 6)
            }
            .padding(24)
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
    }

    private func save() {
        let cleanName = name.trimmingCharacters(in: .whitespaces)
        let phoneNumber = normalizePhone(phone)
        guard cleanName.count >= 2, phoneNumber.count >= 8 else { message = "Podaj nazwę i numer telefonu z kierunkowym."; return }
        guard terms else { message = "Zaakceptuj regulamin, aby korzystać z Rozmów."; return }
        guard let uid = session.user?.uid else { return }
        busy = true; message = ""
        session.db.collection("users").document(uid).setData([
            "displayName": String(cleanName.prefix(32)), "phoneNumber": String(phoneNumber.prefix(16)),
            "createdAt": FieldValue.serverTimestamp(), "termsVersion": termsVersion, "termsAcceptedAt": FieldValue.serverTimestamp()
        ]) { error in
            busy = false
            if let error { message = "Nie udało się zapisać profilu: \(error.localizedDescription)" }
        }
    }
}
