import SwiftUI
import FirebaseCore
import FirebaseAuth
import FirebaseFirestore

// Tryb szkolny dla nauczyciela – to samo co na Androidzie: szkoła, klasy (czat + ogłoszenia),
// loginy szkolne uczniów i nauczycieli. Konto ucznia zakłada osobna sesja Firebase,
// więc nauczyciel pozostaje zalogowany.

struct SchoolInfo { let id: String; let name: String; let adminUids: [String]; let teacherUids: [String] }
struct SchoolClass: Identifiable {
    let id: String; let title: String; let members: [String]; let names: [String: String]; let teachers: [String]; let muted: [String]
    var students: [String] { members.filter { !teachers.contains($0) } }
}
struct IssuedLogin: Identifiable {
    let name: String; let login: String; let schoolId: String; let password: String
    var id: String { login }
    var asText: String { "Rozmowy – login szkolny\n\(name)\nKod szkoły: \(schoolId)\nLogin: \(login)\nHasło startowe: \(password)\n(przy pierwszym logowaniu ustawisz własne hasło)" }
}

/// „Jan Kowalski” → „jan.kowalski” (bez polskich znaków).
func suggestLogin(_ name: String) -> String {
    let ascii = name.lowercased().replacingOccurrences(of: "ł", with: "l").folding(options: .diacriticInsensitive, locale: .init(identifier: "pl"))
    let cleaned = ascii.replacingOccurrences(of: "[^a-z0-9]+", with: ".", options: .regularExpression).trimmingCharacters(in: CharacterSet(charactersIn: "."))
    return cleaned.isEmpty ? "uczen" : String(cleaned.prefix(24))
}

/// Hasło startowe bez znaków łatwych do pomylenia.
func generatePassword() -> String {
    let chars = Array("abcdefghjkmnpqrstuvwxyz23456789")
    var rng = SystemRandomNumberGenerator()
    return String((0..<8).map { _ in chars.randomElement(using: &rng)! })
}

private func schoolApp() -> FirebaseApp? {
    if FirebaseApp.app(name: "rozmowy-school") == nil, let options = FirebaseApp.app()?.options {
        FirebaseApp.configure(name: "rozmowy-school", options: options)
    }
    return FirebaseApp.app(name: "rozmowy-school")
}

func issueSchoolAccount(db: Firestore, me: String, schoolId: String, name: String, role: String, chatIds: [String],
                        done: @escaping (IssuedLogin?, String) -> Void) {
    let cleanName = String(name.trimmingCharacters(in: .whitespaces).prefix(32))
    guard cleanName.count >= 2 else { done(nil, "Wpisz imię i nazwisko (co najmniej 2 znaki)."); return }
    let roster = db.collection("schools").document(schoolId).collection("roster")
    let base = suggestLogin(cleanName)

    func create(_ login: String) {
        let password = generatePassword()
        roster.document(login).setData(["login": login, "name": cleanName, "role": role, "createdBy": me, "createdAt": FieldValue.serverTimestamp()]) { error in
            if error != nil { done(nil, "Nie udało się zapisać loginu na liście szkoły."); return }
            guard let app = schoolApp() else { done(nil, "Coś poszło nie tak."); return }
            let auth2 = Auth.auth(app: app)
            let db2 = Firestore.firestore(app: app)
            auth2.createUser(withEmail: schoolEmail(login: login, code: schoolId), password: password) { result, error in
                guard let uid = result?.user.uid else {
                    roster.document(login).delete()
                    done(nil, "Nie udało się założyć konta: \(friendlyAuthError(error))"); return
                }
                db2.collection("users").document(uid).setData([
                    "displayName": cleanName, "phoneNumber": "", "createdAt": FieldValue.serverTimestamp(),
                    "termsVersion": termsVersion, "termsAcceptedAt": FieldValue.serverTimestamp(),
                    "schoolId": schoolId, "schoolRole": role, "schoolLogin": login, "mustChangePassword": true
                ]) { error in
                    if error != nil { try? auth2.signOut(); done(nil, "Konto powstało, ale nie zapisano profilu. Spróbuj ponownie."); return }
                    db2.collection("schools").document(schoolId).collection("roster").document(login).updateData(["uid": uid]) { _ in
                        try? auth2.signOut()
                        let issued = IssuedLogin(name: cleanName, login: login, schoolId: schoolId, password: password)
                        let batch = db.batch()
                        for chatId in chatIds {
                            var data: [String: Any] = ["members": FieldValue.arrayUnion([uid]), "memberNames.\(uid)": cleanName]
                            if role == "teacher" { data["teachers"] = FieldValue.arrayUnion([uid]) }
                            batch.updateData(data, forDocument: db.collection("chats").document(chatId))
                        }
                        if role == "teacher" {
                            batch.updateData(["teacherUids": FieldValue.arrayUnion([uid])], forDocument: db.collection("schools").document(schoolId))
                        }
                        batch.commit { error in done(issued, error == nil ? "" : "Login gotowy, ale nie udało się dopisać go do klasy.") }
                    }
                }
            }
        }
    }

    // Szukamy wolnego loginu: jan.kowalski, jan.kowalski2, …
    func tryLogin(_ n: Int) {
        let login = n == 1 ? base : "\(base)\(n)"
        roster.document(login).getDocument { snap, error in
            if error != nil { done(nil, "Nie udało się sprawdzić listy szkoły. Sprawdź internet."); return }
            if snap?.exists == true { n < 50 ? tryLogin(n + 1) : done(nil, "Brak wolnego loginu.") } else { create(login) }
        }
    }
    tryLogin(1)
}

struct SchoolView: View {
    @EnvironmentObject var session: Session
    @Environment(\.dismiss) private var dismiss
    @State private var schools: [SchoolInfo]?
    @State private var classes: [SchoolClass] = []
    @State private var teacherNames: [String: String] = [:]
    @State private var listeners: [ListenerRegistration] = []
    @State private var openClassId: String?
    @State private var askKind: String?   // class | teacher | student
    @State private var askText = ""
    @State private var issued: IssuedLogin?
    @State private var busy = false
    @State private var message = ""
    // Zakładanie szkoły
    @State private var newName = ""
    @State private var newCode = ""

    private var me: String { session.user?.uid ?? "" }
    private var school: SchoolInfo? { schools?.first }
    private var isAdmin: Bool { school?.adminUids.contains(me) == true }
    private var openClass: SchoolClass? { classes.first { $0.id == openClassId } }

    var body: some View {
            List {
                if schools == nil {
                    Text("Wczytuję…").foregroundStyle(Theme.muted).listRowBackground(Theme.ink)
                } else if let school {
                    if let c = openClass { classDetail(school, c) } else { overview(school) }
                } else {
                    createSchool
                }
                if busy { Text("Chwila…").font(.footnote).foregroundStyle(Theme.blue).listRowBackground(Theme.ink) }
                if !message.isEmpty { Text(message).font(.footnote).foregroundStyle(Theme.muted).listRowBackground(Theme.ink) }
            }
            .scrollContentBackground(.hidden)
            .background(Theme.ink)
            .navigationTitle(openClass?.title ?? "🎓 Tryb szkolny")
            .navigationBarTitleDisplayMode(.inline)
            .navigationBarBackButtonHidden(openClassId != nil)
            .toolbar {
                if openClassId != nil {
                    ToolbarItem(placement: .topBarLeading) {
                        Button { openClassId = nil; message = "" } label: { Label("Klasy", systemImage: "chevron.left") }
                    }
                }
            }
            .alert(askKind == "class" ? "Nowa klasa" : askKind == "teacher" ? "Nowy nauczyciel" : "Nowy uczeń",
                   isPresented: Binding(get: { askKind != nil }, set: { if !$0 { askKind = nil } })) {
                TextField(askKind == "class" ? "Nazwa klasy, np. 5B" : "Imię i nazwisko", text: $askText)
                Button("Anuluj", role: .cancel) { askKind = nil }
                Button(askKind == "class" ? "Utwórz" : "Utwórz login") { submit() }
            } message: {
                if askKind != "class" { Text("Utworzę login i hasło startowe do przekazania.") }
            }
            .sheet(item: $issued) { IssuedLoginSheet(issued: $0) }
        .onAppear(perform: listen)
        .onDisappear { listeners.forEach { $0.remove() }; listeners = [] }
    }

    @ViewBuilder private func overview(_ school: SchoolInfo) -> some View {
        Section {
            Text("\(school.name) · kod szkoły: \(school.id)").font(.subheadline.bold()).foregroundStyle(Theme.soft)
            Text("Uczniowie logują się przyciskiem „Zaloguj się loginem szkolnym”, wpisując kod szkoły \(school.id), swój login i hasło. Piszą tylko z osobami z tej szkoły.")
                .font(.caption).foregroundStyle(Theme.muted)
        }
        .listRowBackground(Theme.panel)
        Section {
            if classes.isEmpty { Text("Nie masz jeszcze żadnej klasy.").foregroundStyle(Theme.muted) }
            ForEach(classes) { c in
                Button { openClassId = c.id; message = "" } label: {
                    HStack(spacing: 12) {
                        Text("📚").font(.title2)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(c.title).font(.headline).foregroundStyle(Theme.soft)
                            Text("\(c.students.count) uczniów").font(.caption).foregroundStyle(Theme.muted)
                        }
                        Spacer()
                        Image(systemName: "chevron.right").foregroundStyle(Theme.lime)
                    }
                }
            }
            Button { ask("class") } label: { Label("Nowa klasa", systemImage: "plus").foregroundStyle(Theme.lime) }.disabled(busy)
        } header: { header("Klasy") }
        .listRowBackground(Theme.panel)
        if isAdmin {
            Section {
                ForEach(school.teacherUids, id: \.self) { uid in
                    Text((teacherNames[uid] ?? "…") + (school.adminUids.contains(uid) ? " (administrator)" : "")).foregroundStyle(Theme.soft)
                }
                Button { ask("teacher") } label: { Label("Dodaj nauczyciela (nowy login)", systemImage: "person.badge.plus").foregroundStyle(Theme.lime) }.disabled(busy)
            } header: { header("Nauczyciele") } footer: {
                Text("Całą klasę naraz dodasz w panelu szkoły na stronie rozmowy-android.web.app/szkola.html.")
            }
            .listRowBackground(Theme.panel)
        }
    }

    @ViewBuilder private func classDetail(_ school: SchoolInfo, _ c: SchoolClass) -> some View {
        let classRef = session.db.collection("chats").document(c.id)
        let newsRef = session.db.collection("chats").document("\(c.id)_news")
        Section {
            Text("Czat klasy i ogłoszenia znajdziesz na liście rozmów. W ogłoszeniach piszą tylko nauczyciele.").font(.caption).foregroundStyle(Theme.muted)
        }
        .listRowBackground(Theme.panel)
        Section {
            ForEach(c.teachers, id: \.self) { uid in
                Text(c.names[uid] ?? teacherNames[uid] ?? "Nauczyciel").foregroundStyle(Theme.soft)
            }
            if isAdmin {
                ForEach(school.teacherUids.filter { !c.teachers.contains($0) }, id: \.self) { uid in
                    let name = teacherNames[uid] ?? "Nauczyciel"
                    Button {
                        let batch = session.db.batch()
                        for ref in [classRef, newsRef] {
                            batch.updateData(["members": FieldValue.arrayUnion([uid]), "teachers": FieldValue.arrayUnion([uid]), "memberNames.\(uid)": name], forDocument: ref)
                        }
                        batch.commit { message = $0 == nil ? "Dodano nauczyciela \(name) do klasy." : "Nie udało się dodać nauczyciela." }
                    } label: { Label("Dodaj do klasy: \(name)", systemImage: "plus").foregroundStyle(Theme.blue) }
                }
            }
        } header: { header("Nauczyciele klasy") }
        .listRowBackground(Theme.panel)
        Section {
            let students = c.students.sorted { (c.names[$0] ?? "").lowercased() < (c.names[$1] ?? "").lowercased() }
            if students.isEmpty { Text("Dodaj pierwszego ucznia – dostaniesz login i hasło startowe do przekazania.").foregroundStyle(Theme.muted) }
            ForEach(students, id: \.self) { uid in
                let muted = c.muted.contains(uid)
                HStack {
                    Text((c.names[uid] ?? "Uczeń") + (muted ? " 🔇" : "")).foregroundStyle(Theme.soft)
                    Spacer()
                    Button(muted ? "Odcisz" : "Wycisz") {
                        classRef.updateData(["muted": muted ? FieldValue.arrayRemove([uid]) : FieldValue.arrayUnion([uid])]) { error in
                            if error != nil { message = "Nie udało się zmienić wyciszenia." }
                        }
                    }
                    .buttonStyle(.borderless).foregroundStyle(Theme.blue).font(.caption)
                }
                .swipeActions {
                    Button("Usuń", role: .destructive) {
                        let batch = session.db.batch()
                        for ref in [classRef, newsRef] {
                            batch.updateData(["members": FieldValue.arrayRemove([uid]), "muted": FieldValue.arrayRemove([uid])], forDocument: ref)
                        }
                        batch.commit { message = $0 == nil ? "Usunięto ucznia z klasy." : "Nie udało się usunąć ucznia." }
                    }
                }
            }
            Button { ask("student") } label: { Label("Dodaj ucznia (nowy login)", systemImage: "person.badge.plus").foregroundStyle(Theme.lime) }.disabled(busy)
        } header: { header("Uczniowie (\(c.students.count))") } footer: {
            Text("Wyciszony uczeń czyta czat klasy, ale nie może w nim pisać. Ucznia usuniesz z klasy, przesuwając go w lewo. Wiadomość usuniesz w czacie, przytrzymując ją.")
        }
        .listRowBackground(Theme.panel)
    }

    private var createSchool: some View {
        Section {
            Text("Zostaniesz administratorem szkoły. Dodasz nauczycieli i klasy, a uczniom wydasz loginy szkolne. Uczniowie będą pisać tylko z osobami ze szkoły.")
                .font(.footnote).foregroundStyle(Theme.muted)
            TextField("Nazwa szkoły", text: $newName).foregroundStyle(Theme.soft)
            TextField("Kod szkoły, np. sp12krakow", text: $newCode)
                .textInputAutocapitalization(.never).autocorrectionDisabled().foregroundStyle(Theme.soft)
                .onChange(of: newCode) { _, value in
                    let clean = String(value.lowercased().filter { ("a"..."z").contains($0) || ("0"..."9").contains($0) }.prefix(12))
                    if clean != value { newCode = clean }
                }
            Button(busy ? "Zakładam…" : "Załóż szkołę", action: createSchoolNow).bold().foregroundStyle(Theme.lime).disabled(busy)
        } header: { header("Załóż szkołę") } footer: {
            Text("Kod (3–12 liter i cyfr) wpisują uczniowie przy logowaniu. Nie da się go później zmienić.")
        }
        .listRowBackground(Theme.panel)
    }

    private func header(_ text: String) -> some View { Text(text.uppercased()).font(.caption.bold()).foregroundStyle(Theme.muted) }

    private func ask(_ kind: String) { askText = ""; askKind = kind }

    private func createSchoolNow() {
        let name = newName.trimmingCharacters(in: .whitespaces)
        guard name.count >= 2, newCode.count >= 3 else { message = "Wpisz nazwę szkoły i kod (co najmniej 3 znaki)."; return }
        busy = true; message = ""
        let ref = session.db.collection("schools").document(newCode)
        ref.getDocument { snap, error in
            if error != nil { busy = false; message = "Nie udało się sprawdzić kodu. Sprawdź internet."; return }
            if snap?.exists == true { busy = false; message = "Ten kod szkoły jest już zajęty. Wybierz inny."; return }
            ref.setData(["name": String(name.prefix(60)), "adminUids": [me], "teacherUids": [me], "createdBy": me, "createdAt": FieldValue.serverTimestamp()]) { error in
                busy = false; message = error == nil ? "Szkoła założona." : "Nie udało się założyć szkoły."
            }
        }
    }

    private func submit() {
        let kind = askKind ?? ""; askKind = nil
        let value = String(askText.trimmingCharacters(in: .whitespaces).prefix(32))
        guard !value.isEmpty, let school else { return }
        busy = true; message = ""
        if kind == "class" {
            let db = session.db
            let ref = db.collection("chats").document()
            func data(_ type: String, _ title: String) -> [String: Any] {
                ["type": type, "title": String(title.prefix(40)), "members": [me], "memberNames": [me: session.profile?.name ?? "Nauczyciel"],
                 "teachers": [me], "muted": [String](), "schoolId": school.id, "classId": ref.documentID, "createdBy": me,
                 "createdAt": FieldValue.serverTimestamp(), "updatedAt": FieldValue.serverTimestamp()]
            }
            let batch = db.batch()
            batch.setData(data("class", value), forDocument: ref)
            batch.setData(data("news", "\(value) · ogłoszenia"), forDocument: db.collection("chats").document("\(ref.documentID)_news"))
            batch.commit { error in busy = false; message = error == nil ? "Utworzono klasę \(value)." : "Nie udało się utworzyć klasy." }
        } else {
            let chats = kind == "student" && openClassId != nil ? [openClassId!, "\(openClassId!)_news"] : []
            issueSchoolAccount(db: session.db, me: me, schoolId: school.id, name: value, role: kind, chatIds: chats) { result, error in
                busy = false; message = error; issued = result
            }
        }
    }

    private func listen() {
        guard listeners.isEmpty, !me.isEmpty else { return }
        let db = session.db
        listeners.append(db.collection("schools").whereField("teacherUids", arrayContains: me).addSnapshotListener { snap, _ in
            guard let snap else { return }
            schools = snap.documents.map { doc in
                SchoolInfo(id: doc.documentID, name: doc.get("name") as? String ?? doc.documentID,
                           adminUids: doc.get("adminUids") as? [String] ?? [], teacherUids: doc.get("teacherUids") as? [String] ?? [])
            }
            for uid in schools?.first?.teacherUids ?? [] where teacherNames[uid] == nil {
                db.collection("users").document(uid).getDocument { p, _ in
                    if let name = p?.get("displayName") as? String { teacherNames[uid] = name }
                }
            }
        })
        listeners.append(db.collection("chats").whereField("members", arrayContains: me).addSnapshotListener { snap, _ in
            guard let snap else { return }
            classes = snap.documents.filter { $0.get("type") as? String == "class" }.map { doc in
                SchoolClass(id: doc.documentID, title: doc.get("title") as? String ?? "Klasa",
                            members: doc.get("members") as? [String] ?? [], names: doc.get("memberNames") as? [String: String] ?? [:],
                            teachers: doc.get("teachers") as? [String] ?? [], muted: doc.get("muted") as? [String] ?? [])
            }.sorted { $0.title.lowercased() < $1.title.lowercased() }
        })
    }
}

/// Login i hasło startowe do przekazania uczniowi.
struct IssuedLoginSheet: View {
    @Environment(\.dismiss) private var dismiss
    let issued: IssuedLogin
    @State private var copied = false

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 14) {
                Text("Przekaż te dane osobie \(issued.name). Hasło widać tylko teraz – przy pierwszym logowaniu ustawi własne.")
                    .font(.footnote).foregroundStyle(Theme.muted)
                VStack(alignment: .leading, spacing: 8) {
                    row("Kod szkoły", issued.schoolId)
                    row("Login", issued.login)
                    row("Hasło startowe", issued.password)
                }
                .padding(16)
                .background(Theme.panel, in: RoundedRectangle(cornerRadius: 14))
                HStack {
                    Button { UIPasteboard.general.string = issued.asText; copied = true } label: {
                        Label(copied ? "Skopiowano" : "Kopiuj", systemImage: copied ? "checkmark" : "doc.on.doc")
                    }
                    .buttonStyle(.borderedProminent).tint(Theme.lime).foregroundStyle(Theme.ink)
                    ShareLink(item: issued.asText) { Label("Udostępnij", systemImage: "square.and.arrow.up") }
                        .buttonStyle(.bordered).tint(Theme.lime)
                }
                Spacer()
            }
            .padding(20)
            .background(Theme.ink)
            .navigationTitle("Login szkolny gotowy")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Gotowe") { dismiss() }.bold() } }
        }
        .presentationDetents([.medium, .large])
    }

    private func row(_ label: String, _ value: String) -> some View {
        HStack {
            Text(label).foregroundStyle(Theme.muted)
            Spacer()
            Text(value).font(.body.monospaced().bold()).foregroundStyle(Theme.soft).textSelection(.enabled)
        }
    }
}
