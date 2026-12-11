import SwiftUI
import FirebaseFirestore

struct Room: Identifiable, Hashable {
    let id: String
    var title: String
    var kind: String          // direct | group | class | news | new
    var members: [String]
    var updatedAt: Date
    /// Kanał przestrzeni: id przestrzeni (servers/{spaceId}/channels/{id}).
    var spaceId: String? = nil
}

/// Nazwy użytkowników pobierane raz i trzymane w pamięci.
final class Names: ObservableObject {
    static let shared = Names()
    @Published var byUid: [String: String] = [:]
    private var pending = Set<String>()
    func load(_ uid: String, db: Firestore) {
        guard byUid[uid] == nil, !pending.contains(uid) else { return }
        pending.insert(uid)
        db.collection("users").document(uid).getDocument { [weak self] snap, _ in
            self?.pending.remove(uid)
            if let name = snap?.get("displayName") as? String { self?.byUid[uid] = name }
        }
    }
}

/// Lista rozmów: czaty prywatne, grupy, czaty klas, ogłoszenia i znajomi bez rozmowy.
struct HomeView: View {
    @EnvironmentObject var session: Session
    @ObservedObject private var names = Names.shared
    @ObservedObject private var calls = CallCenter.shared
    @State private var chats: [Room] = []
    @State private var contacts: [String] = []
    @State private var listeners: [ListenerRegistration] = []
    @State private var spaces: [Space] = []
    @State private var stories: [Story] = []
    @State private var kidSettings = KidSettings()
    @State private var path = NavigationPath()
    @State private var showAdd = false
    @State private var showAccount = false
    @State private var showGroup = false
    @State private var showSpace = false
    @State private var showStory = false
    @State private var showMap = false
    @State private var showPhone = false
    @ObservedObject private var phone = SipPhone.shared
    @State private var openStory: Story?
    @State private var status = ""

    private var isKid: Bool { session.profile?.kid == true }
    private var isStudent: Bool { session.profile?.isStudent == true }
    /// Dziecko i uczeń widzą relacje i przestrzenie tylko swoich znajomych (tak jak na Androidzie).
    private var visibleStories: [Story] {
        if isKid { return kidSettings.stories ? stories.filter { contacts.contains($0.ownerUid) || $0.ownerUid == uid } : [] }
        if isStudent { return stories.filter { contacts.contains($0.ownerUid) || $0.ownerUid == uid } }
        return stories
    }
    private var visibleSpaces: [Space] {
        if isKid { return kidSettings.groups ? spaces.filter { contacts.contains($0.ownerUid) || $0.ownerUid == uid } : [] }
        if isStudent { return spaces.filter { contacts.contains($0.ownerUid) || $0.ownerUid == uid } }
        return spaces
    }
    private var canPostStory: Bool { !isKid && !isStudent }
    private var canCreateGroups: Bool { !isKid || kidSettings.groups }

    private var uid: String { session.user?.uid ?? "" }

    private var rooms: [Room] {
        let named = chats.map { room -> Room in
            var r = room
            if r.kind == "direct", let other = r.members.first(where: { $0 != uid }) { r.title = names.byUid[other] ?? "…" }
            return r
        }
        let order: (Room) -> Int = { $0.kind == "news" ? 0 : $0.kind == "class" ? 1 : 2 }
        let sorted = named.sorted { order($0) != order($1) ? order($0) < order($1) : $0.updatedAt > $1.updatedAt }
        let withChat = Set(chats.filter { $0.kind == "direct" }.flatMap(\.members))
        let fresh = contacts.filter { !withChat.contains($0) && $0 != uid }.map { other -> Room in
            let members = [uid, other].sorted()
            return Room(id: members.joined(separator: "_"), title: names.byUid[other] ?? "…", kind: "new", members: members, updatedAt: .distantPast)
        }.sorted { $0.title.lowercased() < $1.title.lowercased() }
        return sorted + fresh
    }

    var body: some View {
        NavigationStack(path: $path) {
            List {
                if session.profile?.isStudent == true {
                    Text("🎓 Login szkolny · piszesz z osobami ze swojej szkoły")
                        .font(.caption).foregroundStyle(Theme.muted).listRowBackground(Theme.ink)
                }
                if !session.notice.isEmpty {
                    HStack(alignment: .top) {
                        Text(session.notice).font(.footnote).foregroundStyle(KidTheme.sky)
                        Spacer()
                        Button { session.notice = "" } label: { Image(systemName: "xmark").foregroundStyle(Theme.muted) }.buttonStyle(.borderless)
                    }
                    .listRowBackground(Theme.panel)
                }
                if session.profile?.kid == true {
                    KidStatusCard().listRowBackground(Theme.ink).listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0))
                } else {
                    ParentRequestsCard().listRowBackground(Theme.ink).listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0))
                }
                if !status.isEmpty { Text(status).font(.caption).foregroundStyle(Theme.muted).listRowBackground(Theme.ink) }
                if canPostStory || !visibleStories.isEmpty {
                    StoriesRow(stories: visibleStories, canPost: canPostStory, onNew: { showStory = true }, onOpen: { openStory = $0 })
                        .listRowBackground(Theme.ink).listRowInsets(EdgeInsets(top: 4, leading: 12, bottom: 4, trailing: 12))
                }
                if !visibleSpaces.isEmpty {
                    Section {
                        ForEach(visibleSpaces) { space in
                            NavigationLink(value: space) {
                                HStack(spacing: 12) {
                                    Avatar(label: String(space.name.prefix(1)).uppercased(), color: Theme.blue)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(space.name).font(.headline).foregroundStyle(Theme.soft)
                                        Text("\(space.members.count) członków · kanały tekstowe").font(.caption).foregroundStyle(Theme.muted)
                                    }
                                }
                                .padding(.vertical, 4)
                            }
                            .listRowBackground(Theme.panel)
                        }
                    } header: { Text("PRZESTRZENIE").font(.caption.bold()).foregroundStyle(Theme.muted) }
                }
                if rooms.isEmpty {
                    Text("Nie masz jeszcze rozmów. Dodaj kogoś przyciskiem ＋.").foregroundStyle(Theme.muted).listRowBackground(Theme.ink)
                }
                Section {
                    ForEach(rooms) { room in
                        NavigationLink(value: room) { RoomRow(room: room) }
                            .listRowBackground(Theme.panel)
                    }
                } header: { if !rooms.isEmpty { Text("ROZMOWY").font(.caption.bold()).foregroundStyle(Theme.muted) } }
            }
            .scrollContentBackground(.hidden)
            .background(Theme.ink)
            .navigationTitle(session.profile?.kid == true ? "Rozmowy Kids" : "Rozmowy")
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button { showAccount = true } label: {
                        if session.profile?.kid == true { KidsMark(size: 32) } else { BrandMark(size: 32) }
                    }
                }
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Menu {
                        Button { showAdd = true } label: { Label(isKid ? "Dodaj znajomego" : "Dodaj znajomego", systemImage: "person.badge.plus") }
                        if canCreateGroups {
                            Button { showGroup = true } label: { Label("Nowa grupa", systemImage: "person.3") }
                            Button { showSpace = true } label: { Label("Nowa przestrzeń", systemImage: "square.grid.2x2") }
                        }
                        if canPostStory {
                            Button { showStory = true } label: { Label("Nowa relacja", systemImage: "text.bubble") }
                        }
                        Button { showMap = true } label: { Label("Mapa znajomych", systemImage: "map") }
                        if !isKid && !isStudent {
                            Button { showPhone = true } label: { Label("Telefon (SIP)", systemImage: "circle.grid.3x3.fill") }
                        }
                    } label: { Image(systemName: "plus") }
                    Button { showAccount = true } label: { Image(systemName: "gearshape") }
                }
            }
            .navigationDestination(for: Room.self) { room in ChatView(room: room) }
            .navigationDestination(for: Space.self) { space in SpaceView(space: space) }
        }
        .sheet(isPresented: $showAdd) { AddFriendSheet { room in status = ""; path = NavigationPath(); path.append(room) } }
        .sheet(isPresented: $showGroup) { CreateGroupSheet(contacts: contacts) { room in path.append(room) } }
        .sheet(isPresented: $showSpace) { CreateSpaceSheet(contacts: contacts) { space in path.append(space) } }
        .sheet(isPresented: $showStory) { StoryComposer() }
        .fullScreenCover(item: $openStory) { story in StoryViewer(story: story) }
        .fullScreenCover(isPresented: $showMap) { FriendsMapView(contacts: contacts) }
        .fullScreenCover(isPresented: Binding(get: { showPhone || (phone.inCall && !isKid && !isStudent) }, set: { if !$0 { showPhone = false } })) { SipDialerView() }
        .fullScreenCover(item: Binding(get: { calls.call }, set: { calls.call = $0 })) { call in
            CallScreen(call: call) { calls.call = nil }
        }
        .fullScreenCover(item: Binding(get: { calls.groupCall }, set: { calls.groupCall = $0 })) { call in
            GroupCallScreen(call: call) { calls.groupCall = nil }
        }
        .alert("Rozmowa grupowa: \(calls.invite?.route.title ?? "")", isPresented: Binding(get: { calls.invite != nil }, set: { if !$0 { calls.invite = nil } })) {
            Button("Nie teraz", role: .cancel) { calls.invite = nil }
            Button("Dołącz") {
                if let route = calls.invite?.route {
                    calls.groupCall = GroupCallSession(route: route, db: session.db, me: uid, myName: session.profile?.name ?? "Ja")
                }
                calls.invite = nil
            }
        } message: { Text(calls.invite?.text ?? "") }
        .sheet(isPresented: $showAccount) { SettingsView() }
        .onAppear(perform: listen)
        .onDisappear { listeners.forEach { $0.remove() }; listeners = [] }
    }

    private func listen() {
        guard listeners.isEmpty, !uid.isEmpty else { return }
        let db = session.db
        listeners.append(db.collection("chats").whereField("members", arrayContains: uid).addSnapshotListener { snap, error in
            if let error { status = "Nie udało się wczytać rozmów: \(error.localizedDescription)"; return }
            chats = snap?.documents.map { doc in
                let members = doc.get("members") as? [String] ?? []
                let type = doc.get("type") as? String ?? (members.count == 2 ? "direct" : "group")
                members.filter { $0 != uid }.prefix(type == "direct" ? 1 : 0).forEach { Names.shared.load($0, db: db) }
                return Room(id: doc.documentID, title: doc.get("title") as? String ?? "Grupa", kind: type, members: members,
                            updatedAt: (doc.get("updatedAt") as? Timestamp)?.dateValue() ?? .distantPast)
            } ?? []
        })
        listeners.append(db.collection("servers").whereField("members", arrayContains: uid).addSnapshotListener { snap, _ in
            guard let snap else { return }
            spaces = snap.documents.map { doc in
                Space(id: doc.documentID, name: doc.get("name") as? String ?? "Przestrzeń", members: doc.get("members") as? [String] ?? [],
                      memberNames: doc.get("memberNames") as? [String: String] ?? [:], ownerUid: doc.get("ownerUid") as? String ?? "")
            }.sorted { $0.name.lowercased() < $1.name.lowercased() }
        })
        listeners.append(db.collection("stories").whereField("expiresAt", isGreaterThan: Timestamp(date: Date().addingTimeInterval(300))).addSnapshotListener { snap, _ in
            guard let snap else { return }
            stories = snap.documents.compactMap { doc in
                guard let text = doc.get("text") as? String else { return nil }
                return Story(id: doc.documentID, ownerUid: doc.get("ownerUid") as? String ?? "", ownerName: doc.get("ownerName") as? String ?? "Użytkownik",
                             text: text, expiresAt: (doc.get("expiresAt") as? Timestamp)?.dateValue() ?? Date())
            }.filter { $0.expiresAt > Date() }.sorted { $0.expiresAt > $1.expiresAt }
        })
        if isKid {
            listeners.append(db.collection("kidSettings").document(uid).addSnapshotListener { snap, _ in
                kidSettings = KidSettings(snap?.data())
                CallCenter.shared.callsAllowed = kidSettings.calls
            })
        }
        // Telefon SIP z własnego konta – tylko dla dorosłych.
        if !isKid && !isStudent { SipPhone.shared.start() }
        // Rozmowy przychodzące i zaproszenia do rozmów grupowych.
        CallCenter.shared.start(db: db, uid: uid, name: { [weak session] in session?.profile?.name ?? "Użytkownik" }, isKid: isKid,
                                kidAllows: { starter in CallCenter.shared.callsAllowed && CallCenter.shared.contacts.contains(starter) })
        // Położenie: dziecko pokazuje je wg ustawień rodzica (wyłączone / tylko rodzic / znajomi).
        let me = uid
        let kid = isKid
        LocationSharer.shared.configure(db: db, uid: me, name: { [weak session] in session?.profile?.name ?? "Znajomy" },
                                        viewers: kid ? { contacts, send in
            db.collection("kidSettings").document(me).getDocument { settings, _ in
                let mode = KidSettings(settings?.data()).location
                if mode == "off" { send(nil); return }
                if mode == "friends" { send(contacts); return }
                db.collection("kidLinks").document(me).getDocument { link, _ in
                    let parent = link?.get("parentUid") as? String
                    send(contacts.filter { $0 == parent })
                }
            }
        } : nil)
        listeners.append(db.collection("users").document(uid).collection("contacts").addSnapshotListener { snap, _ in
            contacts = snap?.documents.map(\.documentID) ?? []
            CallCenter.shared.contacts = Set(contacts)
            contacts.forEach { Names.shared.load($0, db: db) }
        })
    }
}

struct RoomRow: View {
    let room: Room
    var body: some View {
        HStack(spacing: 12) {
            switch room.kind {
            case "news": Avatar(label: "📣", color: Theme.panel2)
            case "class": Avatar(label: "📚", color: Theme.panel2)
            case "group": Avatar(label: "#", color: Theme.panel2)
            default: Avatar(label: initials(room.title))
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(room.title).font(.headline).foregroundStyle(Theme.soft)
                Text(subtitle).font(.caption).foregroundStyle(Theme.muted)
            }
        }
        .padding(.vertical, 4)
    }
    private var subtitle: String {
        switch room.kind {
        case "news": "Ogłoszenia klasy"
        case "class": "Czat klasy · \(room.members.count) osób"
        case "group": "Grupa · \(room.members.count) uczestników"
        case "new": "Znajomy · napisz pierwszą wiadomość"
        default: "Prywatna rozmowa"
        }
    }
}

/// Dodawanie znajomego po e-mailu (albo po loginie szkolnym dla ucznia).
struct AddFriendSheet: View {
    @EnvironmentObject var session: Session
    @Environment(\.dismiss) private var dismiss
    let onOpen: (Room) -> Void
    @State private var value = ""
    @State private var message = ""
    @State private var busy = false

    var body: some View {
        let student = session.profile?.isStudent == true
        NavigationStack {
            VStack(alignment: .leading, spacing: 12) {
                if session.profile?.kid == true {
                    Text("Wpisz adres e-mail kolegi lub koleżanki. Rodzic dostanie prośbę i zdecyduje, czy możecie pisać.")
                        .font(.subheadline).foregroundStyle(KidTheme.muted)
                    RField(title: "Adres e-mail", text: $value, keyboard: .emailAddress)
                    if !message.isEmpty { Text(message).font(.footnote).foregroundStyle(KidTheme.sky) }
                    KidButton(title: busy ? "Wysyłam…" : "Poproś rodzica o zgodę", busy: busy, action: askParent)
                } else {
                    Text(student ? "Wpisz login szkolny kolegi lub nauczyciela, np. jan.kowalski." : "Wpisz adres e-mail, którym ta osoba loguje się do Rozmów.")
                        .font(.subheadline).foregroundStyle(Theme.muted)
                    RField(title: student ? "Login szkolny" : "Adres e-mail", text: $value, keyboard: .emailAddress)
                    if !message.isEmpty { Text(message).font(.footnote).foregroundStyle(Theme.error) }
                    PrimaryButton(title: "Dodaj", busy: busy) { add(student: student) }
                }
                Spacer()
            }
            .padding(20)
            .background(Theme.ink)
            .navigationTitle(session.profile?.kid == true ? "Dodaj znajomego" : student ? "Dodaj kogoś ze szkoły" : "Dodaj przez e-mail")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Anuluj") { dismiss() } } }
        }
        .presentationDetents([.medium])
    }

    /// Dziecko nie dodaje nikogo samo – wysyła prośbę do rodzica.
    private func askParent() {
        let key = value.trimmingCharacters(in: .whitespaces).lowercased()
        guard !key.isEmpty, let me = session.user?.uid else { return }
        busy = true; message = ""
        let db = session.db
        db.collection("emailIndex").document(key).getDocument { snap, _ in
            guard let uid = snap?.get("uid") as? String, uid != me else { busy = false; message = "Nie znaleziono konta \(key)."; return }
            db.collection("users").document(uid).getDocument { profile, _ in
                guard let name = profile?.get("displayName") as? String else { busy = false; message = "Nie znaleziono konta \(key)."; return }
                requestKidContact(db: db, kidUid: me, kidName: session.profile?.name ?? "Dziecko", targetUid: uid, targetName: name) {
                    busy = false; message = $0; value = ""
                }
            }
        }
    }

    private func add(student: Bool) {
        let raw = value.trimmingCharacters(in: .whitespaces)
        guard !raw.isEmpty, let me = session.user?.uid else { return }
        let key = student && !raw.contains("@") ? schoolEmail(login: raw, code: session.profile?.schoolId ?? "") : raw.lowercased()
        busy = true; message = ""
        let db = session.db
        db.collection("emailIndex").document(key).getDocument { snap, _ in
            guard let uid = snap?.get("uid") as? String, uid != me else { busy = false; message = "Nie znaleziono konta \(key)."; return }
            db.collection("users").document(uid).getDocument { profile, _ in
                guard let name = profile?.get("displayName") as? String else { busy = false; message = "Nie znaleziono konta \(key)."; return }
                db.collection("users").document(me).collection("contacts").document(uid).setData(["createdAt": FieldValue.serverTimestamp()]) { error in
                    busy = false
                    if let error { message = "Nie można dodać tej osoby: \(error.localizedDescription)"; return }
                    Names.shared.byUid[uid] = name
                    let members = [me, uid].sorted()
                    dismiss()
                    onOpen(Room(id: members.joined(separator: "_"), title: name, kind: "new", members: members, updatedAt: .distantPast))
                }
            }
        }
    }
}
