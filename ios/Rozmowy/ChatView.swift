import SwiftUI
import FirebaseFirestore

struct Message: Identifiable, Equatable {
    let id: String
    let sender: String
    let text: String
    let time: Date
    let replyText: String?
    let replySender: String?
    let reactions: [String: String]
}

/// Czat prywatny, grupowy, klasy albo ogłoszenia – na żywo, z odpowiedziami, reakcjami i moderacją.
struct ChatView: View {
    @EnvironmentObject var session: Session
    @ObservedObject private var names = Names.shared
    let room: Room
    @State private var messages: [Message] = []
    @State private var teachers: [String] = []
    @State private var muted: [String] = []
    @State private var memberNames: [String: String] = [:]
    @State private var draft = ""
    @State private var replyTo: Message?
    @State private var status = ""
    @State private var sending = false
    @State private var listeners: [ListenerRegistration] = []

    private var me: String { session.user?.uid ?? "" }
    private var chatRef: DocumentReference { session.db.collection("chats").document(room.id) }
    private var isChannel: Bool { room.kind == "channel" }
    /// Rozmowy głosowe/wideo: czaty prywatne i grupy (nie kanały, nie czaty klas), jeśli rodzic pozwala.
    private var canCall: Bool {
        ["direct", "new", "group"].contains(room.kind) && (session.profile?.kid != true || CallCenter.shared.callsAllowed)
    }

    private func startCall(video: Bool) {
        guard let me = session.user?.uid else { return }
        let myName = session.profile?.name ?? "Użytkownik"
        if room.kind == "group" {
            CallCenter.shared.groupCall = GroupCallSession(route: GroupCallRoute(chatId: room.id, title: room.title, members: room.members, video: video),
                                                           db: session.db, me: me, myName: myName)
        } else if let other = room.members.first(where: { $0 != me }) {
            let route = CallRoute(id: UUID().uuidString, peerUid: other, peerName: nameOf(other), incoming: false, video: video)
            CallCenter.shared.call = OneToOneCall(route: route, db: session.db, me: me, myName: myName)
        }
    }
    /// Wiadomości czatu albo kanału przestrzeni.
    private var messagesRef: CollectionReference {
        if let spaceId = room.spaceId {
            return session.db.collection("servers").document(spaceId).collection("channels").document(room.id).collection("messages")
        }
        return chatRef.collection("messages")
    }
    private var isSchoolChat: Bool { room.kind == "class" || room.kind == "news" }
    private var amTeacher: Bool { teachers.contains(me) }
    private var blockedNote: String? {
        if room.kind == "news" && !amTeacher { return "W ogłoszeniach piszą tylko nauczyciele." }
        if isSchoolChat && muted.contains(me) { return "Nauczyciel wyciszył Cię w tym czacie – możesz czytać, ale nie pisać." }
        return nil
    }

    var body: some View {
        VStack(spacing: 0) {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(spacing: 6) {
                        if messages.isEmpty {
                            Text(room.kind == "news" ? "Brak ogłoszeń." : "Brak wiadomości. Napisz pierwszą!")
                                .font(.subheadline).foregroundStyle(Theme.muted).padding(.top, 40)
                        }
                        ForEach(messages) { message in
                            Bubble(message: message, mine: message.sender == me, showSender: room.kind != "direct" && room.kind != "new",
                                   senderName: nameOf(message.sender), myReaction: message.reactions[me])
                                .id(message.id)
                                .contextMenu { menu(for: message) }
                                .onTapGesture(count: 2) { react(message, "❤️") }
                        }
                    }
                    .padding(12)
                }
                .onChange(of: messages.last?.id) { _, last in
                    if let last { withAnimation { proxy.scrollTo(last, anchor: .bottom) } }
                }
            }
            if !status.isEmpty { Text(status).font(.caption).foregroundStyle(Theme.error).padding(.horizontal) }
            composer
        }
        .background(Theme.ink)
        .navigationTitle(room.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .principal) {
                VStack(spacing: 0) {
                    Text(room.title).font(.headline).foregroundStyle(Theme.soft)
                    Text(kindLabel).font(.caption2).foregroundStyle(Theme.muted)
                }
            }
            if canCall {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Button { startCall(video: false) } label: { Image(systemName: "phone.fill") }.accessibilityLabel("Rozmowa głosowa")
                    Button { startCall(video: true) } label: { Image(systemName: "video.fill") }.accessibilityLabel("Rozmowa wideo")
                }
            }
        }
        .onAppear(perform: listen)
        .onDisappear { listeners.forEach { $0.remove() }; listeners = [] }
    }

    @ViewBuilder private var composer: some View {
        if let note = blockedNote {
            Text(note).font(.footnote).foregroundStyle(Theme.muted).frame(maxWidth: .infinity, alignment: .leading)
                .padding(16).background(Theme.panel)
        } else {
            VStack(alignment: .leading, spacing: 6) {
                if let reply = replyTo {
                    HStack {
                        Text("↩ \(nameOf(reply.sender)): \(reply.text)").lineLimit(1).font(.caption).foregroundStyle(Theme.lime)
                        Spacer()
                        Button { replyTo = nil } label: { Image(systemName: "xmark").foregroundStyle(Theme.muted) }
                    }
                }
                HStack(alignment: .bottom, spacing: 8) {
                    TextField("Napisz wiadomość…", text: $draft, axis: .vertical)
                        .lineLimit(1...4).padding(12)
                        .background(Theme.ink, in: RoundedRectangle(cornerRadius: 14))
                        .overlay(RoundedRectangle(cornerRadius: 14).stroke(Theme.panel2))
                    Button(action: send) {
                        Image(systemName: "arrow.up").font(.headline).foregroundStyle(Theme.ink)
                            .frame(width: 44, height: 44).background(Theme.lime, in: Circle())
                    }
                    .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || sending)
                }
            }
            .padding(10).background(Theme.panel)
        }
    }

    @ViewBuilder private func menu(for message: Message) -> some View {
        Button { replyTo = message } label: { Label("Odpowiedz", systemImage: "arrowshape.turn.up.left") }
        ForEach(["👍", "❤️", "😂", "😮"], id: \.self) { emoji in
            Button { react(message, emoji) } label: { Text(message.reactions[me] == emoji ? "\(emoji)  (usuń)" : emoji) }
        }
        Button { UIPasteboard.general.string = message.text } label: { Label("Kopiuj", systemImage: "doc.on.doc") }
        if isSchoolChat && amTeacher {
            Button(role: .destructive) {
                messagesRef.document(message.id).delete { error in
                    if error != nil { status = "Nie udało się usunąć wiadomości." }
                }
            } label: { Label("Usuń (moderacja)", systemImage: "trash") }
        }
    }

    private var kindLabel: String {
        switch room.kind {
        case "news": "Ogłoszenia klasy"
        case "class": "Czat klasy"
        case "group": "Grupa · \(room.members.count) uczestników"
        case "channel": "Kanał przestrzeni · \(room.members.count) członków"
        default: "Prywatna rozmowa"
        }
    }

    private func nameOf(_ uid: String) -> String {
        uid == me ? "Ty" : memberNames[uid] ?? names.byUid[uid] ?? "Użytkownik"
    }

    private func listen() {
        guard listeners.isEmpty else { return }
        let db = session.db
        if isChannel { room.members.forEach { Names.shared.load($0, db: db) } }
        if !isChannel { listeners.append(chatRef.addSnapshotListener { snap, _ in
            guard let data = snap?.data() else { return }
            teachers = data["teachers"] as? [String] ?? []
            muted = data["muted"] as? [String] ?? []
            memberNames = data["memberNames"] as? [String: String] ?? [:]
            (data["members"] as? [String] ?? []).forEach { Names.shared.load($0, db: db) }
        }) }
        listeners.append(messagesRef.order(by: "createdAt", descending: true).limit(to: 200)
            .addSnapshotListener { snap, error in
                if error != nil, room.kind != "new" { status = "Nie udało się wczytać wiadomości." }
                messages = (snap?.documents ?? []).reversed().map { doc in
                    Message(id: doc.documentID, sender: doc.get("senderId") as? String ?? "", text: doc.get("text") as? String ?? "",
                            time: (doc.get("createdAt") as? Timestamp)?.dateValue() ?? Date(),
                            replyText: doc.get("replyToText") as? String, replySender: doc.get("replyToSender") as? String,
                            reactions: doc.get("reactions") as? [String: String] ?? [:])
                }
                messages.forEach { Names.shared.load($0.sender, db: db) }
            })
    }

    private func send() {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !sending else { return }
        sending = true; status = ""
        var payload: [String: Any] = ["senderId": me, "text": String(text.prefix(2000)), "createdAt": FieldValue.serverTimestamp()]
        if let reply = replyTo {
            payload["replyToText"] = String(reply.text.prefix(200))
            payload["replyToSender"] = String((reply.sender == me ? (session.profile?.name ?? "Ty") : nameOf(reply.sender)).prefix(32))
        }
        let post = {
            messagesRef.addDocument(data: payload) { error in
                sending = false
                if let error { status = "Nie wysłano wiadomości: \(error.localizedDescription)"; return }
                draft = ""; replyTo = nil
                if !isChannel { chatRef.setData(["updatedAt": FieldValue.serverTimestamp()], merge: true) }
            }
        }
        if room.kind == "direct" || room.kind == "new" {
            // Rozmowa prywatna powstaje tak samo jak na Androidzie: członkowie + czas.
            chatRef.setData(["members": room.members, "updatedAt": FieldValue.serverTimestamp()], merge: true) { error in
                if let error { sending = false; status = "Nie można pisać do tej osoby: \(error.localizedDescription)"; return }
                _ = post()
            }
        } else {
            _ = post()
        }
    }

    private func react(_ message: Message, _ emoji: String) {
        let value = message.reactions[me] == emoji ? "" : emoji
        messagesRef.document(message.id).updateData(["reactions.\(me)": value])
    }
}

struct Bubble: View {
    let message: Message
    let mine: Bool
    let showSender: Bool
    let senderName: String
    let myReaction: String?

    var body: some View {
        HStack {
            if mine { Spacer(minLength: 48) }
            VStack(alignment: .leading, spacing: 3) {
                if showSender && !mine { Text(senderName).font(.caption.bold()).foregroundStyle(Theme.lime) }
                if let reply = message.replyText {
                    Text("↩ \(message.replySender ?? ""): \(reply)").font(.caption).lineLimit(2)
                        .foregroundStyle(mine ? Theme.ink.opacity(0.7) : Theme.muted)
                }
                Text(message.text).foregroundStyle(mine ? Theme.ink : Theme.soft)
                HStack(spacing: 4) {
                    let reactions = message.reactions.values.filter { !$0.isEmpty }
                    if !reactions.isEmpty { Text(reactions.joined()).font(.caption) }
                    Text(message.time, format: .dateTime.hour().minute()).font(.caption2)
                        .foregroundStyle(mine ? Theme.ink.opacity(0.6) : Theme.muted)
                }
            }
            .padding(.horizontal, 12).padding(.vertical, 8)
            .background(mine ? Theme.lime : Theme.panel2, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            if !mine { Spacer(minLength: 48) }
        }
    }
}
