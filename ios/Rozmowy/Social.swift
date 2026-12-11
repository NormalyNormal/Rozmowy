import SwiftUI
import FirebaseFirestore

// Grupy, przestrzenie z kanałami i relacje – te same dane co w Rozmowach na Androidzie.

struct Space: Identifiable, Hashable {
    let id: String
    var name: String
    var members: [String]
    var memberNames: [String: String]
    var ownerUid: String
}

struct Channel: Identifiable, Hashable {
    let id: String
    let name: String
}

struct Story: Identifiable {
    let id: String
    let ownerUid: String
    let ownerName: String
    let text: String
    let expiresAt: Date
}

// MARK: - Wybór osób z kontaktów

struct PeoplePicker: View {
    let contacts: [String]
    @Binding var selected: Set<String>
    @ObservedObject private var names = Names.shared

    var body: some View {
        if contacts.isEmpty {
            Text("Najpierw dodaj znajomych przyciskiem ＋.").font(.footnote).foregroundStyle(Theme.muted)
        }
        ForEach(contacts.sorted { (names.byUid[$0] ?? "").lowercased() < (names.byUid[$1] ?? "").lowercased() }, id: \.self) { uid in
            let name = names.byUid[uid] ?? "…"
            Button {
                if selected.contains(uid) { selected.remove(uid) } else { selected.insert(uid) }
            } label: {
                HStack(spacing: 12) {
                    Avatar(label: initials(name), size: 36)
                    Text(name).foregroundStyle(Theme.soft)
                    Spacer()
                    Image(systemName: selected.contains(uid) ? "checkmark.circle.fill" : "circle")
                        .font(.title3).foregroundStyle(selected.contains(uid) ? Theme.lime : Theme.muted)
                }
            }
        }
    }
}

// MARK: - Nowa grupa

struct CreateGroupSheet: View {
    @EnvironmentObject var session: Session
    @Environment(\.dismiss) private var dismiss
    let contacts: [String]
    let onCreated: (Room) -> Void
    @State private var title = ""
    @State private var selected = Set<String>()
    @State private var busy = false
    @State private var message = ""

    var body: some View {
        NavigationStack {
            List {
                Section {
                    TextField("Nazwa grupy", text: $title).foregroundStyle(Theme.soft)
                } header: { Text("NAZWA").font(.caption.bold()).foregroundStyle(Theme.muted) }
                .listRowBackground(Theme.panel)
                Section {
                    PeoplePicker(contacts: contacts, selected: $selected)
                } header: { Text("UCZESTNICY").font(.caption.bold()).foregroundStyle(Theme.muted) } footer: {
                    if !message.isEmpty { Text(message).foregroundStyle(Theme.error) }
                }
                .listRowBackground(Theme.panel)
            }
            .scrollContentBackground(.hidden)
            .background(Theme.ink)
            .navigationTitle("Nowa grupa")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Anuluj") { dismiss() }.disabled(busy) }
                ToolbarItem(placement: .confirmationAction) {
                    Button(busy ? "Tworzenie…" : "Utwórz", action: create).bold()
                        .disabled(busy || title.trimmingCharacters(in: .whitespaces).isEmpty || selected.isEmpty)
                }
            }
        }
    }

    private func create() {
        guard let me = session.user?.uid else { return }
        let clean = String(title.trimmingCharacters(in: .whitespaces).prefix(40))
        let members = [me] + selected.filter { $0 != me }
        var names: [String: String] = [me: session.profile?.name ?? "Ja"]
        for uid in selected { names[uid] = Names.shared.byUid[uid] ?? "Użytkownik" }
        busy = true; message = ""
        let ref = session.db.collection("chats").document()
        ref.setData(["type": "group", "title": clean, "members": members, "memberNames": names, "createdBy": me,
                     "createdAt": FieldValue.serverTimestamp(), "updatedAt": FieldValue.serverTimestamp()]) { error in
            busy = false
            if error != nil { message = "Nie udało się utworzyć grupy. Sprawdź połączenie."; return }
            dismiss()
            onCreated(Room(id: ref.documentID, title: clean, kind: "group", members: members, updatedAt: Date()))
        }
    }
}

// MARK: - Przestrzenie

struct CreateSpaceSheet: View {
    @EnvironmentObject var session: Session
    @Environment(\.dismiss) private var dismiss
    let contacts: [String]
    let onCreated: (Space) -> Void
    @State private var name = ""
    @State private var selected = Set<String>()
    @State private var busy = false
    @State private var message = ""

    var body: some View {
        NavigationStack {
            List {
                Section {
                    TextField("Nazwa przestrzeni", text: $name).foregroundStyle(Theme.soft)
                } header: { Text("NAZWA").font(.caption.bold()).foregroundStyle(Theme.muted) } footer: {
                    Text("Przestrzeń to miejsce z kilkoma kanałami tekstowymi – np. dla drużyny albo klasy. Na start dostaje kanał #ogólny.")
                }
                .listRowBackground(Theme.panel)
                Section {
                    PeoplePicker(contacts: contacts, selected: $selected)
                } header: { Text("CZŁONKOWIE").font(.caption.bold()).foregroundStyle(Theme.muted) } footer: {
                    if !message.isEmpty { Text(message).foregroundStyle(Theme.error) }
                }
                .listRowBackground(Theme.panel)
            }
            .scrollContentBackground(.hidden)
            .background(Theme.ink)
            .navigationTitle("Nowa przestrzeń")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Anuluj") { dismiss() }.disabled(busy) }
                ToolbarItem(placement: .confirmationAction) {
                    Button(busy ? "Tworzenie…" : "Utwórz", action: create).bold()
                        .disabled(busy || name.trimmingCharacters(in: .whitespaces).count < 2 || selected.isEmpty)
                }
            }
        }
    }

    private func create() {
        guard let me = session.user?.uid else { return }
        let clean = String(name.trimmingCharacters(in: .whitespaces).prefix(50))
        let members = [me] + selected.filter { $0 != me }
        var names: [String: String] = [me: session.profile?.name ?? "Ja"]
        for uid in selected { names[uid] = Names.shared.byUid[uid] ?? "Użytkownik" }
        busy = true; message = ""
        let ref = session.db.collection("servers").document()
        ref.setData(["name": clean, "ownerUid": me, "members": members, "memberNames": names,
                     "createdAt": FieldValue.serverTimestamp()]) { error in
            if error != nil { busy = false; message = "Nie udało się utworzyć przestrzeni."; return }
            ref.collection("channels").document("general").setData(["name": "ogólny", "createdBy": me, "createdAt": FieldValue.serverTimestamp()]) { error in
                busy = false
                if error != nil { message = "Przestrzeń jest utworzona, ale nie udało się dodać kanału."; return }
                dismiss()
                onCreated(Space(id: ref.documentID, name: clean, members: members, memberNames: names, ownerUid: me))
            }
        }
    }
}

/// Lista kanałów przestrzeni. Kanały dodaje właściciel.
struct SpaceView: View {
    @EnvironmentObject var session: Session
    let space: Space
    @State private var channels: [Channel] = []
    @State private var listener: ListenerRegistration?
    @State private var showAdd = false
    @State private var newChannel = ""

    private var isOwner: Bool { space.ownerUid == session.user?.uid }

    var body: some View {
        List {
            Section {
                ForEach(channels) { channel in
                    NavigationLink(value: Room(id: channel.id, title: "#\(channel.name)", kind: "channel",
                                               members: space.members, updatedAt: .distantPast, spaceId: space.id)) {
                        HStack(spacing: 10) {
                            Text("#").font(.title3.bold()).foregroundStyle(Theme.lime).frame(width: 28)
                            Text(channel.name).foregroundStyle(Theme.soft)
                        }
                        .padding(.vertical, 4)
                    }
                }
                if channels.isEmpty { Text("Wczytuję kanały…").foregroundStyle(Theme.muted) }
            } header: { Text("KANAŁY TEKSTOWE").font(.caption.bold()).foregroundStyle(Theme.muted) }
            .listRowBackground(Theme.panel)

            Section {
                ForEach(space.members, id: \.self) { uid in
                    let name = space.memberNames[uid] ?? Names.shared.byUid[uid] ?? "Użytkownik"
                    HStack(spacing: 10) {
                        Avatar(label: initials(name), size: 30)
                        Text(uid == session.user?.uid ? "\(name) (Ty)" : name).foregroundStyle(Theme.soft)
                        if uid == space.ownerUid { Spacer(); Text("właściciel").font(.caption).foregroundStyle(Theme.muted) }
                    }
                }
            } header: { Text("CZŁONKOWIE · \(space.members.count)").font(.caption.bold()).foregroundStyle(Theme.muted) }
            .listRowBackground(Theme.panel)
        }
        .scrollContentBackground(.hidden)
        .background(Theme.ink)
        .navigationTitle(space.name)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if isOwner {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { newChannel = ""; showAdd = true } label: { Label("Kanał", systemImage: "plus") }
                }
            }
        }
        .alert("Dodaj kanał", isPresented: $showAdd) {
            TextField("Nazwa kanału", text: $newChannel)
                .textInputAutocapitalization(.never)
            Button("Anuluj", role: .cancel) {}
            Button("Utwórz") {
                let clean = String(newChannel.trimmingCharacters(in: .whitespaces).lowercased().replacingOccurrences(of: " ", with: "-").prefix(32))
                guard !clean.isEmpty, let me = session.user?.uid else { return }
                session.db.collection("servers").document(space.id).collection("channels")
                    .addDocument(data: ["name": clean, "createdBy": me, "createdAt": FieldValue.serverTimestamp()])
            }
        }
        .onAppear {
            guard listener == nil else { return }
            listener = session.db.collection("servers").document(space.id).collection("channels").addSnapshotListener { snap, _ in
                guard let snap else { return }
                channels = snap.documents.compactMap { doc in
                    (doc.get("name") as? String).map { Channel(id: doc.documentID, name: $0) }
                }.sorted { $0.name < $1.name }
            }
        }
        .onDisappear { listener?.remove(); listener = nil }
    }
}

// MARK: - Relacje

struct StoriesRow: View {
    let stories: [Story]
    let canPost: Bool
    let onNew: () -> Void
    let onOpen: (Story) -> Void

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(alignment: .top, spacing: 14) {
                if canPost {
                    Button(action: onNew) {
                        VStack(spacing: 6) {
                            Image(systemName: "plus").font(.title2.bold()).foregroundStyle(Theme.lime)
                                .frame(width: 58, height: 58)
                                .overlay(Circle().stroke(Theme.lime, style: StrokeStyle(lineWidth: 2, dash: [5, 4])))
                            Text("Twoja relacja").font(.caption2).foregroundStyle(Theme.muted).lineLimit(1)
                        }
                        .frame(width: 70)
                    }
                    .buttonStyle(.plain)
                }
                ForEach(stories) { story in
                    Button { onOpen(story) } label: {
                        VStack(spacing: 6) {
                            Text(initials(story.ownerName)).font(.headline.bold()).foregroundStyle(Theme.ink)
                                .frame(width: 52, height: 52)
                                .background(Theme.lime, in: Circle())
                                .padding(3)
                                .overlay(Circle().stroke(LinearGradient(colors: [Theme.lime, Theme.blue], startPoint: .top, endPoint: .bottom), lineWidth: 2.5))
                            Text(story.ownerName).font(.caption2).foregroundStyle(Theme.soft).lineLimit(1)
                        }
                        .frame(width: 70)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.vertical, 4)
        }
    }
}

struct StoryComposer: View {
    @EnvironmentObject var session: Session
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    @State private var busy = false
    @State private var message = ""

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 12) {
                Text("Krótki wpis dla znajomych. Zniknie po 24 godzinach.").font(.subheadline).foregroundStyle(Theme.muted)
                TextField("Co słychać?", text: $text, axis: .vertical)
                    .lineLimit(4...8).padding(14)
                    .background(Theme.panel, in: RoundedRectangle(cornerRadius: 14))
                    .foregroundStyle(Theme.soft)
                    .onChange(of: text) { _, value in if value.count > 500 { text = String(value.prefix(500)) } }
                Text("\(text.count)/500").font(.caption2).foregroundStyle(Theme.muted).frame(maxWidth: .infinity, alignment: .trailing)
                if !message.isEmpty { Text(message).font(.footnote).foregroundStyle(Theme.error) }
                Spacer()
            }
            .padding(20)
            .background(Theme.ink)
            .navigationTitle("Nowa relacja")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Anuluj") { dismiss() }.disabled(busy) }
                ToolbarItem(placement: .confirmationAction) {
                    Button(busy ? "Publikowanie…" : "Opublikuj", action: publish).bold()
                        .disabled(busy || text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func publish() {
        guard let me = session.user?.uid else { return }
        busy = true; message = ""
        session.db.collection("stories").addDocument(data: [
            "ownerUid": me, "ownerName": String((session.profile?.name ?? "Ja").prefix(32)),
            "text": text.trimmingCharacters(in: .whitespacesAndNewlines), "createdAt": FieldValue.serverTimestamp(),
            "expiresAt": Timestamp(date: Date().addingTimeInterval(24 * 3600))
        ]) { error in
            busy = false
            if error != nil { message = "Nie udało się opublikować relacji. Sprawdź połączenie."; return }
            dismiss()
        }
    }
}

struct StoryViewer: View {
    @Environment(\.dismiss) private var dismiss
    let story: Story

    var body: some View {
        ZStack {
            LinearGradient(colors: [Color(red: 0.12, green: 0.2, blue: 0.12), Theme.ink], startPoint: .top, endPoint: .bottom).ignoresSafeArea()
            VStack(alignment: .leading, spacing: 16) {
                HStack(spacing: 10) {
                    Avatar(label: initials(story.ownerName), size: 40)
                    VStack(alignment: .leading) {
                        Text(story.ownerName).font(.headline).foregroundStyle(Theme.soft)
                        Text(remaining).font(.caption).foregroundStyle(Theme.muted)
                    }
                    Spacer()
                    Button { dismiss() } label: { Image(systemName: "xmark").font(.title3).foregroundStyle(Theme.soft) }
                }
                Spacer()
                Text(story.text).font(.system(size: 28, weight: .semibold)).foregroundStyle(Theme.soft)
                    .frame(maxWidth: .infinity, alignment: .center).multilineTextAlignment(.center)
                Spacer()
            }
            .padding(24)
            .frame(maxWidth: 600)
        }
        .onTapGesture { dismiss() }
    }

    private var remaining: String {
        let hours = max(0, Int(story.expiresAt.timeIntervalSinceNow / 3600))
        return hours >= 1 ? "zniknie za \(hours) h" : "zniknie za chwilę"
    }
}
