import SwiftUI
import FirebaseCore
import FirebaseAuth
import FirebaseFirestore

// Rozmowy Kids – konto dla dziecka z kontrolą rodzicielską (tak samo jak na Androidzie):
// kidLinks/{kidUid}      – powiązanie dziecka z rodzicem (zatwierdza rodzic)
// kidSettings/{kidUid}   – kontrola rodzicielska (zmienia tylko rodzic)
// kidRequests/{kid_uid}  – prośba dziecka o dodanie znajomego (decyduje rodzic)

enum KidTheme {
    static let sky = Color(red: 0x8F / 255, green: 0xD3 / 255, blue: 0xFF / 255)
    static let sun = Color(red: 0xFF / 255, green: 0xD6 / 255, blue: 0x6B / 255)
    static let pink = Color(red: 0xFF / 255, green: 0x7E / 255, blue: 0xB9 / 255)
    static let violet = Color(red: 0x9B / 255, green: 0x7B / 255, blue: 0xFF / 255)
    static let panel = Color(red: 0x1A / 255, green: 0x24 / 255, blue: 0x30 / 255)
    static let panel2 = Color(red: 0x24 / 255, green: 0x32 / 255, blue: 0x43 / 255)
    static let text = Color(red: 0xE9 / 255, green: 0xF2 / 255, blue: 0xFA / 255)
    static let muted = Color(red: 0x9D / 255, green: 0xB0 / 255, blue: 0xC2 / 255)
    static let ink = Color(red: 0x0E / 255, green: 0x16 / 255, blue: 0x20 / 255)
}

/// Kolorowe logo „r.” w wersji Kids.
struct KidsMark: View {
    var size: CGFloat = 44
    var body: some View {
        ZStack(alignment: .topTrailing) {
            (Text("r").foregroundStyle(.white) + Text(".").foregroundStyle(KidTheme.sun))
                .font(.system(size: size * 0.55, weight: .black))
                .frame(width: size, height: size)
            Text("✦").font(.system(size: size / 4.5)).foregroundStyle(Color(red: 1, green: 0.95, blue: 0.69))
                .padding(.top, size / 12).padding(.trailing, size / 10)
        }
        .background(LinearGradient(colors: [Color(red: 0x5E / 255, green: 0xC8 / 255, blue: 1), KidTheme.violet, KidTheme.pink],
                                    startPoint: .topLeading, endPoint: .bottomTrailing),
                    in: RoundedRectangle(cornerRadius: size * 0.3, style: .continuous))
    }
}

/// Kontrola rodzicielska. Nowych znajomych zawsze zatwierdza rodzic – tego nie da się wyłączyć.
struct KidSettings: Equatable {
    var calls = true
    var groups = true
    var stories = true
    var desktop = false
    var location = "parent" // off | parent | friends

    var data: [String: Any] {
        ["calls": calls, "groups": groups, "stories": stories, "desktop": desktop, "location": location,
         "updatedAt": FieldValue.serverTimestamp()]
    }
    init() {}
    init(_ d: [String: Any]?) {
        guard let d else { return }
        calls = d["calls"] as? Bool ?? true
        groups = d["groups"] as? Bool ?? true
        stories = d["stories"] as? Bool ?? true
        desktop = d["desktop"] as? Bool ?? false
        let loc = d["location"] as? String ?? "parent"
        location = ["off", "parent", "friends"].contains(loc) ? loc : "parent"
    }
}

struct KidRequest: Identifiable {
    let id: String
    let kidUid: String
    let kidName: String
    let targetUid: String
    let targetName: String
    let status: String
    init(_ doc: DocumentSnapshot) {
        id = doc.documentID
        kidUid = doc.get("kidUid") as? String ?? ""
        kidName = doc.get("kidName") as? String ?? "Dziecko"
        targetUid = doc.get("targetUid") as? String ?? ""
        targetName = doc.get("targetName") as? String ?? "Znajomy"
        status = doc.get("status") as? String ?? "pending"
    }
}

// MARK: - Tymczasowa sesja rodzica

/// Rodzic logowany w osobnej instancji Firebase, więc na telefonie nikt nie zostaje wylogowany.
struct ParentSession {
    let auth: Auth
    let db: Firestore
    let uid: String
    let name: String
    func signOut() { try? auth.signOut() }
}

func parentSignIn(email: String, password: String, done: @escaping (ParentSession?, String) -> Void) {
    if FirebaseApp.app(name: "rozmowy-parent") == nil, let options = FirebaseApp.app()?.options {
        FirebaseApp.configure(name: "rozmowy-parent", options: options)
    }
    guard let app = FirebaseApp.app(name: "rozmowy-parent") else { done(nil, "Coś poszło nie tak."); return }
    let auth = Auth.auth(app: app)
    let db = Firestore.firestore(app: app)
    auth.signIn(withEmail: email.trimmingCharacters(in: .whitespaces), password: password) { result, error in
        guard let uid = result?.user.uid else { done(nil, friendlyAuthError(error)); return }
        db.collection("users").document(uid).getDocument { snap, _ in
            guard let snap, snap.exists else { try? auth.signOut(); done(nil, "Nie udało się sprawdzić konta rodzica. Sprawdź internet."); return }
            if snap.get("kid") as? Bool == true { try? auth.signOut(); done(nil, "To jest konto dziecka. Zaloguj się kontem rodzica."); return }
            done(ParentSession(auth: auth, db: db, uid: uid, name: snap.get("displayName") as? String ?? "Rodzic"), "")
        }
    }
}

/// Rodzic (w swojej sesji) zatwierdza powiązanie, zapisuje kontrolę rodzicielską i dodaje się z dzieckiem do kontaktów.
private func approveAsParent(_ parent: ParentSession, kidUid: String, settings: KidSettings, done: @escaping (Bool) -> Void) {
    let db = parent.db
    let now = FieldValue.serverTimestamp()
    let batch = db.batch()
    batch.updateData(["status": "approved", "approvedAt": now], forDocument: db.collection("kidLinks").document(kidUid))
    batch.setData(settings.data, forDocument: db.collection("kidSettings").document(kidUid))
    batch.setData(["createdAt": now], forDocument: db.collection("users").document(kidUid).collection("contacts").document(parent.uid))
    batch.setData(["createdAt": now], forDocument: db.collection("users").document(parent.uid).collection("contacts").document(kidUid))
    batch.commit { error in done(error == nil); parent.signOut() }
}

/// Dziecko (zalogowane na tym telefonie) tworzy prośbę o powiązanie, a rodzic od razu ją zatwierdza.
func linkAndApprove(db: Firestore, kidUid: String, kidName: String, parent: ParentSession, settings: KidSettings, done: @escaping (String) -> Void) {
    let ref = db.collection("kidLinks").document(kidUid)
    ref.delete { _ in
        ref.setData(["kidUid": kidUid, "kidName": String(kidName.prefix(32)), "parentUid": parent.uid,
                     "parentName": String(parent.name.prefix(32)), "status": "pending", "createdAt": FieldValue.serverTimestamp()]) { error in
            if error != nil { parent.signOut(); done("Nie udało się połączyć konta z rodzicem. Sprawdź internet."); return }
            approveAsParent(parent, kidUid: kidUid, settings: settings) { ok in
                done(ok ? "Gotowe! Konto \(kidName) jest połączone z kontem \(parent.name)."
                        : "Nie udało się zatwierdzić konta. Rodzic może spróbować ponownie na ekranie dziecka.")
            }
        }
    }
}

/// Dziecko prosi rodzica o zgodę na dodanie znajomego.
func requestKidContact(db: Firestore, kidUid: String, kidName: String, targetUid: String, targetName: String, done: @escaping (String) -> Void) {
    db.collection("kidLinks").document(kidUid).getDocument { link, _ in
        guard let link, link.get("status") as? String == "approved", let parentUid = link.get("parentUid") as? String else {
            done("Najpierw rodzic musi zatwierdzić Twoje konto."); return
        }
        let ref = db.collection("kidRequests").document("\(kidUid)_\(targetUid)")
        ref.delete { _ in
            ref.setData(["kidUid": kidUid, "kidName": String(kidName.prefix(32)), "parentUid": parentUid,
                         "targetUid": targetUid, "targetName": String(targetName.prefix(32)),
                         "status": "pending", "createdAt": FieldValue.serverTimestamp()]) { error in
                done(error == nil ? "Poproszono rodzica o zgodę na dodanie: \(targetName)." : "Nie udało się wysłać prośby. Sprawdź internet.")
            }
        }
    }
}

// MARK: - Wspólne elementy

struct KidField: View {
    let title: String
    @Binding var text: String
    var secure = false
    var keyboard: UIKeyboardType = .default
    var body: some View {
        Group {
            if secure { SecureField(title, text: $text) } else { TextField(title, text: $text).keyboardType(keyboard) }
        }
        .textInputAutocapitalization(keyboard == .default ? .words : .never)
        .autocorrectionDisabled()
        .padding(14)
        .background(KidTheme.ink, in: RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(KidTheme.panel2))
        .foregroundStyle(KidTheme.text)
    }
}

struct KidButton: View {
    let title: String
    var busy = false
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Text(title).font(.headline).frame(maxWidth: .infinity).padding(.vertical, 15)
                .foregroundStyle(KidTheme.ink).background(KidTheme.sun, in: RoundedRectangle(cornerRadius: 12))
        }
        .disabled(busy)
    }
}

struct KidSettingsEditor: View {
    @Binding var settings: KidSettings
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("✓ Nowych znajomych zawsze zatwierdzasz Ty – dziecko nie doda nikogo samo.").font(.caption).foregroundStyle(KidTheme.sky)
            toggle("Rozmowy głosowe i wideo", "z zatwierdzonymi znajomymi", $settings.calls)
            toggle("Grupy i przestrzenie", "zakładanie i widok grup", $settings.groups)
            toggle("Relacje znajomych", "krótkie wpisy znikające po 24 h", $settings.stories)
            toggle("Logowanie na komputerze", "kodem QR", $settings.desktop)
            Text("Położenie dziecka na mapie").font(.subheadline).foregroundStyle(KidTheme.text).padding(.top, 4)
            Picker("Położenie", selection: $settings.location) {
                Text("Wyłączone").tag("off")
                Text("Tylko rodzic").tag("parent")
                Text("Znajomi").tag("friends")
            }
            .pickerStyle(.segmented)
            Text("Dziecko samo włącza udostępnianie na mapie; tu decydujesz, kto może je zobaczyć.").font(.caption2).foregroundStyle(KidTheme.muted)
        }
    }
    private func toggle(_ title: String, _ subtitle: String, _ value: Binding<Bool>) -> some View {
        Toggle(isOn: value) {
            VStack(alignment: .leading, spacing: 1) {
                Text(title).font(.subheadline).foregroundStyle(KidTheme.text)
                Text(subtitle).font(.caption2).foregroundStyle(KidTheme.muted)
            }
        }
        .tint(KidTheme.sun)
    }
}

// MARK: - Ekran: Załóż konto dla dziecka

struct KidSignupView: View {
    @EnvironmentObject var session: Session
    @Environment(\.dismiss) private var dismiss
    @State private var parent: ParentSession?
    @State private var parentEmail = ""
    @State private var parentPassword = ""
    @State private var name = ""
    @State private var phone = ""
    @State private var email = ""
    @State private var password = ""
    @State private var settings = KidSettings()
    @State private var consent = false
    @State private var busy = false
    @State private var message = ""

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    HStack(spacing: 12) {
                        KidsMark(size: 48)
                        VStack(alignment: .leading, spacing: 2) {
                            (Text("Rozmowy ") + Text("Kids").foregroundStyle(KidTheme.sun)).font(.system(size: 28, weight: .black)).foregroundStyle(KidTheme.text)
                            Text("Konto dla dziecka z kontrolą rodzicielską").font(.caption).foregroundStyle(KidTheme.muted)
                        }
                    }
                    .padding(.bottom, 8)

                    if let parent {
                        Text("Rodzic: \(parent.name) ✓").font(.subheadline.bold()).foregroundStyle(KidTheme.sky)
                        Text("2. Dane dziecka").font(.headline).foregroundStyle(KidTheme.sun).padding(.top, 6)
                        KidField(title: "Imię dziecka (widoczne dla znajomych)", text: $name)
                        KidField(title: "Numer telefonu dziecka (nieobowiązkowy)", text: $phone, keyboard: .phonePad)
                        KidField(title: "E-mail do logowania dziecka", text: $email, keyboard: .emailAddress)
                        KidField(title: "Hasło dziecka (min. 6 znaków)", text: $password, secure: true)
                        Text("3. Kontrola rodzicielska").font(.headline).foregroundStyle(KidTheme.sun).padding(.top, 6)
                        KidSettingsEditor(settings: $settings)
                        Toggle(isOn: $consent) {
                            Text("Jestem rodzicem lub opiekunem prawnym dziecka, zakładam mu konto i akceptuję regulamin oraz politykę prywatności")
                                .font(.footnote).foregroundStyle(KidTheme.text)
                        }
                        .tint(KidTheme.sun).padding(.top, 6)
                        Link("Przeczytaj regulamin", destination: termsURL).font(.footnote.bold()).tint(KidTheme.sky)
                        if !message.isEmpty { Text(message).font(.footnote).foregroundStyle(Theme.error) }
                        KidButton(title: busy ? "Zakładam konto…" : "Załóż konto dziecka", busy: busy, action: createKid)
                        Text("Po założeniu ten telefon zaloguje się na konto dziecka.").font(.caption2).foregroundStyle(KidTheme.muted)
                    } else {
                        Text("1. Zaloguj się jako rodzic").font(.headline).foregroundStyle(KidTheme.sun)
                        Text("Użyj swojego konta Rozmowy. Na nim będziesz zatwierdzać znajomych dziecka. Ten telefon nie zostanie na nim zalogowany.")
                            .font(.caption).foregroundStyle(KidTheme.muted)
                        KidField(title: "E-mail rodzica", text: $parentEmail, keyboard: .emailAddress)
                        KidField(title: "Hasło rodzica", text: $parentPassword, secure: true)
                        if !message.isEmpty { Text(message).font(.footnote).foregroundStyle(Theme.error) }
                        KidButton(title: busy ? "Sprawdzam…" : "Dalej", busy: busy) {
                            guard !parentEmail.isEmpty, !parentPassword.isEmpty else { message = "Wpisz e-mail i hasło rodzica."; return }
                            busy = true; message = ""
                            parentSignIn(email: parentEmail, password: parentPassword) { result, error in
                                busy = false; parentPassword = ""
                                if let result { parent = result } else { message = error }
                            }
                        }
                        Text("Nie masz konta? Wróć i załóż najpierw zwykłe konto dla siebie.").font(.caption2).foregroundStyle(KidTheme.muted)
                    }
                }
                .padding(24)
                .frame(maxWidth: 560)
                .frame(maxWidth: .infinity)
            }
            .background(KidTheme.ink)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Wróć") { parent?.signOut(); dismiss() }.tint(KidTheme.sky).disabled(busy)
                }
            }
        }
    }

    private func createKid() {
        let kidName = name.trimmingCharacters(in: .whitespaces)
        let kidPhone = phone.trimmingCharacters(in: .whitespaces).isEmpty ? "" : normalizePhone(phone)
        if kidName.count < 2 { message = "Wpisz imię dziecka (co najmniej 2 znaki)."; return }
        if !phone.isEmpty && kidPhone.count < 8 { message = "Wpisz numer telefonu dziecka z numerem kierunkowym albo zostaw puste pole."; return }
        if email.isEmpty || password.count < 6 { message = "Wpisz e-mail dziecka i hasło długości co najmniej 6 znaków."; return }
        if !consent { message = "Zaznacz zgodę rodzica, aby założyć konto."; return }
        guard let parent else { return }
        busy = true; message = ""
        let db = session.db
        let settings = settings
        Auth.auth().createUser(withEmail: email.trimmingCharacters(in: .whitespaces).lowercased(), password: password) { result, error in
            guard let uid = result?.user.uid else { busy = false; message = friendlyAuthError(error); return }
            db.collection("users").document(uid).setData([
                "displayName": String(kidName.prefix(32)), "phoneNumber": kidPhone, "createdAt": FieldValue.serverTimestamp(),
                "termsVersion": termsVersion, "termsAcceptedAt": FieldValue.serverTimestamp(), "kid": true
            ]) { error in
                if error != nil { parent.signOut(); session.notice = "Konto utworzono, ale nie zapisano profilu dziecka. Sprawdź internet."; return }
                linkAndApprove(db: db, kidUid: uid, kidName: kidName, parent: parent, settings: settings) { session.notice = $0 }
            }
        }
    }
}

// MARK: - Karta dziecka: rodzic i prośby o znajomych

struct KidStatusCard: View {
    @EnvironmentObject var session: Session
    @State private var loaded = false
    @State private var status = ""
    @State private var parentName = ""
    @State private var requests: [KidRequest] = []
    @State private var listeners: [ListenerRegistration] = []
    @State private var parentEmail = ""
    @State private var parentPassword = ""
    @State private var busy = false
    @State private var message = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if !loaded {
                ProgressView().tint(KidTheme.sky)
            } else if status == "approved" {
                Text("Opiekun: \(parentName) · nowych znajomych zatwierdza rodzic").font(.caption).foregroundStyle(KidTheme.muted)
            } else {
                // Konto nie jest jeszcze zatwierdzone (np. zabrakło internetu przy zakładaniu) – rodzic może to zrobić tutaj.
                Text("Rodzic musi zatwierdzić to konto").font(.headline).foregroundStyle(KidTheme.sun)
                Text("Rodzicu, zaloguj się tu swoim kontem Rozmowy. Ten telefon zostanie na koncie dziecka.").font(.caption).foregroundStyle(KidTheme.muted)
                KidField(title: "E-mail rodzica", text: $parentEmail, keyboard: .emailAddress)
                KidField(title: "Hasło rodzica", text: $parentPassword, secure: true)
                KidButton(title: busy ? "Zatwierdzam…" : "Zatwierdź jako rodzic", busy: busy || parentEmail.isEmpty || parentPassword.isEmpty) {
                    guard let uid = session.user?.uid else { return }
                    busy = true; message = ""
                    parentSignIn(email: parentEmail, password: parentPassword) { parent, error in
                        parentPassword = ""
                        guard let parent else { busy = false; message = error; return }
                        linkAndApprove(db: session.db, kidUid: uid, kidName: session.profile?.name ?? "Dziecko", parent: parent, settings: KidSettings()) {
                            busy = false; message = $0
                        }
                    }
                }
            }
            ForEach(requests) { request in
                HStack {
                    Text(request.targetName).font(.subheadline.bold()).foregroundStyle(KidTheme.text)
                    Spacer()
                    if request.status == "rejected" {
                        Text("rodzic się nie zgodził").font(.caption).foregroundStyle(Theme.error)
                        Button("OK") { session.db.collection("kidRequests").document(request.id).delete() }.tint(KidTheme.sky)
                    } else {
                        Text("czeka na zgodę rodzica").font(.caption).foregroundStyle(KidTheme.muted)
                    }
                }
            }
            if !message.isEmpty { Text(message).font(.caption).foregroundStyle(KidTheme.muted) }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(KidTheme.panel, in: RoundedRectangle(cornerRadius: 16))
        .onAppear(perform: listen)
        .onDisappear { listeners.forEach { $0.remove() }; listeners = [] }
    }

    private func listen() {
        guard listeners.isEmpty, let uid = session.user?.uid else { return }
        let db = session.db
        listeners.append(db.collection("kidLinks").document(uid).addSnapshotListener { doc, _ in
            loaded = true
            status = doc?.get("status") as? String ?? ""
            parentName = doc?.get("parentName") as? String ?? "Rodzic"
        })
        listeners.append(db.collection("kidRequests").whereField("kidUid", isEqualTo: uid).addSnapshotListener { snap, _ in
            if let snap { requests = snap.documents.map(KidRequest.init).filter { $0.status != "approved" } }
        })
    }
}

// MARK: - Karta rodzica: prośby dzieci

struct ParentRequestsCard: View {
    @EnvironmentObject var session: Session
    @State private var requests: [KidRequest] = []
    @State private var listener: ListenerRegistration?
    @State private var message = ""

    var body: some View {
        Group {
            if !requests.isEmpty || !message.isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    Text("ROZMOWY KIDS · PROŚBY DZIECI").font(.caption2.bold()).foregroundStyle(KidTheme.sky)
                    ForEach(requests) { request in
                        Text("\(request.kidName) chce dodać do znajomych: \(request.targetName)").font(.subheadline).foregroundStyle(KidTheme.text)
                        HStack(spacing: 18) {
                            Button("Zgadzam się") { approve(request) }.font(.subheadline.bold()).tint(KidTheme.sun)
                            Button("Nie zgadzam się") {
                                session.db.collection("kidRequests").document(request.id)
                                    .updateData(["status": "rejected", "decidedAt": FieldValue.serverTimestamp()])
                                message = "Nie zgodzono się na: \(request.targetName)."
                            }.font(.subheadline).tint(KidTheme.muted)
                        }
                        .buttonStyle(.borderless)
                    }
                    if !message.isEmpty { Text(message).font(.caption).foregroundStyle(KidTheme.muted) }
                }
                .padding(14)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(KidTheme.panel, in: RoundedRectangle(cornerRadius: 16))
            }
        }
        .onAppear {
            guard listener == nil, let uid = session.user?.uid else { return }
            listener = session.db.collection("kidRequests").whereField("parentUid", isEqualTo: uid).addSnapshotListener { snap, _ in
                if let snap { requests = snap.documents.map(KidRequest.init).filter { $0.status == "pending" } }
            }
        }
        .onDisappear { listener?.remove(); listener = nil }
    }

    private func approve(_ request: KidRequest) {
        let db = session.db
        let now = FieldValue.serverTimestamp()
        let batch = db.batch()
        batch.updateData(["status": "approved", "decidedAt": now], forDocument: db.collection("kidRequests").document(request.id))
        batch.setData(["createdAt": now], forDocument: db.collection("users").document(request.kidUid).collection("contacts").document(request.targetUid))
        batch.setData(["createdAt": now], forDocument: db.collection("users").document(request.targetUid).collection("contacts").document(request.kidUid))
        batch.commit { error in
            message = error == nil ? "\(request.kidName) może teraz pisać z: \(request.targetName)." : "Nie udało się zatwierdzić. Sprawdź internet."
        }
    }
}

// MARK: - Ustawienia rodzica: Moje dzieci

struct KidLinkItem: Identifiable, Hashable {
    let id: String
    let name: String
}

struct MyKidsSection: View {
    @EnvironmentObject var session: Session
    @State private var kids: [KidLinkItem] = []
    @State private var listener: ListenerRegistration?
    @State private var open: KidLinkItem?

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("ROZMOWY KIDS · MOJE DZIECI").font(.caption.bold()).foregroundStyle(KidTheme.sky)
            if kids.isEmpty {
                Text("Konto dla dziecka załóż na jego telefonie: na ekranie logowania wybierz „Załóż konto dla dziecka”.")
                    .font(.footnote).foregroundStyle(Theme.muted)
            }
            ForEach(kids) { kid in
                Button { open = kid } label: {
                    HStack(spacing: 10) {
                        KidsMark(size: 34)
                        VStack(alignment: .leading, spacing: 1) {
                            Text(kid.name).font(.subheadline.bold()).foregroundStyle(KidTheme.text)
                            Text("Kontrola rodzicielska i znajomi").font(.caption2).foregroundStyle(KidTheme.muted)
                        }
                        Spacer()
                        Image(systemName: "chevron.right").foregroundStyle(KidTheme.sun)
                    }
                    .padding(12)
                    .background(KidTheme.panel, in: RoundedRectangle(cornerRadius: 14))
                }
            }
        }
        .sheet(item: $open) { kid in KidControlsView(kid: kid) }
        .onAppear {
            guard listener == nil, let uid = session.user?.uid else { return }
            listener = session.db.collection("kidLinks").whereField("parentUid", isEqualTo: uid).addSnapshotListener { snap, _ in
                guard let snap else { return }
                kids = snap.documents.filter { $0.get("status") as? String == "approved" }
                    .map { KidLinkItem(id: $0.documentID, name: $0.get("kidName") as? String ?? "Dziecko") }
            }
        }
        .onDisappear { listener?.remove(); listener = nil }
    }
}

struct KidControlsView: View {
    @EnvironmentObject var session: Session
    @Environment(\.dismiss) private var dismiss
    let kid: KidLinkItem
    @State private var settings: KidSettings?
    @State private var friends: [(uid: String, name: String)] = []
    @State private var listener: ListenerRegistration?
    @State private var message = ""

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    if settings == nil {
                        Text("Wczytuję…").foregroundStyle(KidTheme.muted)
                    } else {
                        KidSettingsEditor(settings: Binding(get: { settings ?? KidSettings() }, set: { settings = $0 }))
                    }
                    Text("ZNAJOMI DZIECKA").font(.caption2.bold()).foregroundStyle(KidTheme.sky).padding(.top, 12)
                    if friends.isEmpty { Text("Dziecko nie ma jeszcze znajomych poza Tobą.").font(.caption).foregroundStyle(KidTheme.muted) }
                    ForEach(friends, id: \.uid) { friend in
                        HStack {
                            Text(friend.name).foregroundStyle(KidTheme.text)
                            Spacer()
                            Button("Usuń") {
                                session.db.collection("users").document(kid.id).collection("contacts").document(friend.uid).delete()
                                message = "Usunięto \(friend.name) ze znajomych dziecka."
                            }.tint(Theme.error)
                        }
                    }
                    if !message.isEmpty { Text(message).font(.caption).foregroundStyle(KidTheme.muted) }
                }
                .padding(20)
                .frame(maxWidth: 560)
                .frame(maxWidth: .infinity)
            }
            .background(KidTheme.ink)
            .navigationTitle("\(kid.name) · kontrola rodzicielska")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Anuluj") { dismiss() }.tint(KidTheme.muted) }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Zapisz") {
                        guard let settings else { return }
                        session.db.collection("kidSettings").document(kid.id).setData(settings.data) { error in
                            if error == nil { dismiss() } else { message = "Nie udało się zapisać. Sprawdź internet." }
                        }
                    }
                    .bold().tint(KidTheme.sun).disabled(settings == nil)
                }
            }
        }
        .onAppear(perform: load)
        .onDisappear { listener?.remove(); listener = nil }
    }

    private func load() {
        let db = session.db
        let me = session.user?.uid ?? ""
        db.collection("kidSettings").document(kid.id).getDocument { snap, _ in settings = KidSettings(snap?.data()) }
        listener = db.collection("users").document(kid.id).collection("contacts").addSnapshotListener { snap, _ in
            guard let snap else { return }
            let ids = snap.documents.map(\.documentID).filter { $0 != me }
            friends = friends.filter { ids.contains($0.uid) }
            for uid in ids {
                db.collection("users").document(uid).getDocument { profile, _ in
                    guard let name = profile?.get("displayName") as? String else { return }
                    friends = (friends.filter { $0.uid != uid } + [(uid, name)]).sorted { $0.name.lowercased() < $1.name.lowercased() }
                }
            }
        }
    }
}
