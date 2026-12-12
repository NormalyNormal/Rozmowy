import SwiftUI
import AVFoundation
import Security
import linphonesw

// Telefon SIP z własnego konta użytkownika – to samo co na Androidzie.
// Dane konta zostają tylko na tym iPhonie: hasło w pęku kluczy, reszta w UserDefaults.
// Linphone działa bez pliku konfiguracyjnego, więc sam niczego nie zapisuje.

struct SipAccountData: Equatable {
    var server: String
    var username: String
    var password: String
    var domain: String
    var transport: String
    var effectiveDomain: String { domain.isEmpty ? String(server.split(separator: ":").first ?? "") : domain }
    var label: String { "\(username)@\(effectiveDomain)" }
}

struct SipMessage: Codable, Identifiable, Equatable {
    var id = UUID()
    var peer: String
    var text: String
    var outgoing: Bool
    var time: Date
    var failed = false
}

/// Krótka nazwa rozmówcy z adresu sip:numer@domena.
func sipPeerName(_ peer: String) -> String {
    var name = peer
    for prefix in ["sips:", "sip:"] where name.hasPrefix(prefix) { name.removeFirst(prefix.count) }
    return String(name.split(separator: "@").first ?? Substring(name)).components(separatedBy: ";").first ?? name
}

enum SipStore {
    private static let service = "pl.rozmowy.sip"
    private static let defaults = UserDefaults.standard

    static func load() -> SipAccountData? {
        guard let server = defaults.string(forKey: "sip.server"), let password = readPassword() else { return nil }
        return SipAccountData(server: server, username: defaults.string(forKey: "sip.username") ?? "", password: password,
                              domain: defaults.string(forKey: "sip.domain") ?? "", transport: defaults.string(forKey: "sip.transport") ?? "udp")
    }

    static func save(_ account: SipAccountData) {
        defaults.set(account.server, forKey: "sip.server")
        defaults.set(account.username, forKey: "sip.username")
        defaults.set(account.domain, forKey: "sip.domain")
        defaults.set(account.transport, forKey: "sip.transport")
        let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: "password"]
        SecItemDelete(query as CFDictionary)
        var add = query
        add[kSecValueData as String] = Data(account.password.utf8)
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(add as CFDictionary, nil)
    }

    /// Historia wiadomości SIP – tylko na tym iPhonie, usuwana razem z kontem.
    static func loadMessages() -> [SipMessage] {
        guard let data = defaults.data(forKey: "sip.messages") else { return [] }
        return (try? JSONDecoder().decode([SipMessage].self, from: data)) ?? []
    }

    static func saveMessages(_ messages: [SipMessage]) {
        if let data = try? JSONEncoder().encode(Array(messages.suffix(1000))) { defaults.set(data, forKey: "sip.messages") }
    }

    static func clear() {
        ["sip.server", "sip.username", "sip.domain", "sip.transport", "sip.messages"].forEach { defaults.removeObject(forKey: $0) }
        SecItemDelete([kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service] as CFDictionary)
    }

    private static func readPassword() -> String? {
        let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                    kSecAttrAccount as String: "password", kSecReturnData as String: true]
        var result: AnyObject?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess, let data = result as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }
}

final class SipPhone: ObservableObject {
    static let shared = SipPhone()
    @Published var registration = ""
    @Published var registered = false
    @Published var accountLabel: String?
    @Published var inCall = false
    @Published var incoming = false
    @Published var callState = ""
    @Published var callPeer = ""
    @Published var muted = false
    @Published var speaker = false
    @Published var messages: [SipMessage] = []
    @Published var unread: Set<String> = []

    private var core: Core?
    private var delegate: CoreDelegateStub?
    private var call: Call?

    private func makeCore() -> Core? {
        if let core { return core }
        guard let created = try? Factory.Instance.createCore(configPath: nil, factoryConfigPath: nil, systemContext: nil) else { return nil }
        created.ipv6Enabled = true
        created.videoCaptureEnabled = false
        created.videoDisplayEnabled = false
        let stub = CoreDelegateStub(
            onCallStateChanged: { [weak self] core, call, state, message in
                DispatchQueue.main.async { self?.update(core: core, call: call, state: state, message: message) }
            },
            onMessageReceived: { [weak self] _, room, message in
                guard let text = message.utf8Text, !text.isEmpty, let peer = room.peerAddress?.asStringUriOnly() else { return }
                let time = Date(timeIntervalSince1970: TimeInterval(message.time))
                DispatchQueue.main.async {
                    self?.add(SipMessage(peer: peer, text: text, outgoing: false, time: time))
                    self?.unread.insert(peer)
                }
            },
            onAccountRegistrationStateChanged: { [weak self] _, _, state, message in
                DispatchQueue.main.async {
                    guard let self else { return }
                    self.registered = state == .Ok
                    switch state {
                    case .Ok: self.registration = "Połączono z operatorem – możesz dzwonić i odbierać"
                    case .Progress, .Refreshing: self.registration = "Łączenie z operatorem…"
                    case .Failed: self.registration = "Nie udało się zalogować: \(message.isEmpty ? "sprawdź dane konta" : message)"
                    default: self.registration = "Rozłączono"
                    }
                }
            })
        created.addDelegate(delegate: stub)
        delegate = stub
        try? created.start()
        core = created
        return created
    }

    private func update(core: Core, call: Call, state: Call.State, message: String) {
        self.call = call
        inCall = true
        if let remote = call.remoteAddress {
            callPeer = (remote.displayName?.isEmpty == false ? remote.displayName : remote.username) ?? remote.asStringUriOnly()
        }
        incoming = call.dir == .Incoming && (state == .IncomingReceived || state == .IncomingEarlyMedia)
        switch state {
        case .IncomingReceived, .IncomingEarlyMedia: callState = "Połączenie przychodzące"
        case .OutgoingInit, .OutgoingProgress: callState = "Łączenie…"
        case .OutgoingRinging, .OutgoingEarlyMedia: callState = "Dzwoni…"
        case .Connected, .StreamsRunning: callState = "Połączono"
        case .Paused, .PausedByRemote: callState = "Wstrzymano"
        case .Error: callState = "Błąd połączenia: \(message.isEmpty ? "spróbuj ponownie" : message)"
        case .End, .Released: callState = "Rozmowa zakończona"
        default: break
        }
        if [.End, .Released, .Error].contains(state), core.callsNb == 0 {
            self.call = nil
            incoming = false
            muted = false
            speaker = false
            DispatchQueue.main.asyncAfter(deadline: .now() + 1.2) { if self.call == nil { self.inCall = false } }
        }
    }

    /// Uruchamia telefon z zapisanym kontem (jeśli jest).
    func start() {
        if messages.isEmpty { messages = SipStore.loadMessages() }
        guard let account = SipStore.load(), accountLabel != account.label || registration.isEmpty else { return }
        apply(account)
    }

    func apply(_ data: SipAccountData) {
        guard let core = makeCore() else { registration = "Nie udało się uruchomić telefonu SIP."; return }
        stopAccount()
        let factory = Factory.Instance
        let domain = data.effectiveDomain
        do {
            core.addAuthInfo(info: try factory.createAuthInfo(username: data.username, userid: nil, passwd: data.password, ha1: nil, realm: nil, domain: domain))
            let params = try core.createAccountParams()
            try params.setIdentityaddress(newValue: try factory.createAddress(addr: "sip:\(data.username)@\(domain)"))
            let server = try factory.createAddress(addr: "sip:\(data.server)")
            try server.setTransport(newValue: data.transport == "tcp" ? .Tcp : data.transport == "tls" ? .Tls : .Udp)
            try params.setServeraddress(newValue: server)
            params.registerEnabled = true
            let account = try core.createAccount(params: params)
            try core.addAccount(account: account)
            core.defaultAccount = account
            accountLabel = data.label
            registration = "Łączenie z operatorem…"
        } catch {
            registration = "Błędne dane konta SIP: \(error)"
        }
    }

    private func stopAccount() {
        guard let core else { return }
        core.accountList.forEach { core.removeAccount(account: $0) }
        core.clearAllAuthInfo()
        registered = false
    }

    func remove() {
        try? call?.terminate()
        stopAccount()
        SipStore.clear()
        messages = []
        unread = []
        accountLabel = nil
        registration = ""
    }

    /// Zwraca komunikat błędu albo nil, gdy połączenie ruszyło.
    func dial(_ target: String) -> String? {
        guard let core, core.defaultAccount != nil else { return "Najpierw podłącz konto SIP w ustawieniach." }
        let clean = target.replacingOccurrences(of: " ", with: "")
        guard !clean.isEmpty else { return "Wpisz numer albo adres SIP." }
        guard let address = core.interpretUrl(url: clean, applyInternationalPrefix: true) else { return "Nie rozumiem tego numeru." }
        guard let params = try? core.createCallParams(call: nil) else { return "Nie udało się przygotować połączenia." }
        params.videoEnabled = false
        callPeer = clean
        callState = "Łączenie…"
        inCall = true
        guard core.inviteAddressWithParams(addr: address, params: params) != nil else { inCall = false; return "Nie udało się zadzwonić." }
        return nil
    }

    private var messageDelegates: [ChatMessageDelegateStub] = []

    private func add(_ message: SipMessage) {
        messages.append(message)
        SipStore.saveMessages(messages)
    }

    /// Zamienia wpisany numer albo adres na pełny adres SIP rozmówcy.
    func peer(for target: String) -> String? {
        let clean = target.replacingOccurrences(of: " ", with: "")
        guard let core, !clean.isEmpty else { return nil }
        return core.interpretUrl(url: clean, applyInternationalPrefix: true)?.asStringUriOnly()
    }

    func markRead(_ peer: String) { unread.remove(peer) }

    /// Wysyła wiadomość SIP (SIP MESSAGE) przez konto użytkownika. Zwraca błąd albo nil.
    func sendMessage(to peer: String, text: String) -> String? {
        guard let core, let account = core.defaultAccount else { return "Najpierw podłącz konto SIP w ustawieniach." }
        let body = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !body.isEmpty else { return nil }
        guard let address = core.interpretUrl(url: peer, applyInternationalPrefix: true) else { return "Nie rozumiem tego adresu." }
        do {
            let params = try core.createConferenceParams(conference: nil)
            params.chatEnabled = true
            params.groupEnabled = false
            params.account = account
            params.chatParams?.backend = .Basic
            let room = try core.searchChatRoom(params: params, localAddr: nil, remoteAddr: address, participants: [address])
                ?? core.createChatRoom(params: params, participants: [address])
            let message = try room.createMessageFromUtf8(message: body)
            let local = SipMessage(peer: address.asStringUriOnly(), text: body, outgoing: true, time: Date())
            add(local)
            let delegate = ChatMessageDelegateStub(onMsgStateChanged: { [weak self] _, state in
                DispatchQueue.main.async {
                    guard let self else { return }
                    if state == .NotDelivered, let index = self.messages.firstIndex(where: { $0.id == local.id }) {
                        self.messages[index].failed = true
                        SipStore.saveMessages(self.messages)
                    }
                }
            })
            messageDelegates.append(delegate)
            message.addDelegate(delegate: delegate)
            message.send()
            return nil
        } catch {
            return "Nie udało się wysłać wiadomości."
        }
    }

    func accept() {
        guard let call else { return }
        if let params = try? core?.createCallParams(call: call) { try? call.acceptWithParams(params: params) } else { try? call.accept() }
    }
    func decline() { try? call?.decline(reason: .Declined) }
    func hangup() { try? call?.terminate() }
    func dtmf(_ digit: Character) { if let value = digit.asciiValue { try? call?.sendDtmf(dtmf: CChar(value)) } }

    func toggleMute() {
        guard let core else { return }
        core.micEnabled.toggle()
        muted = !core.micEnabled
    }

    func toggleSpeaker() {
        guard let core, let call else { return }
        speaker.toggle()
        let kind: AudioDevice.Kind = speaker ? .Speaker : .Earpiece
        if let device = core.audioDevices.first(where: { $0.type == kind && $0.hasCapability(capability: .CapabilityPlay) }) {
            call.outputAudioDevice = device
        }
    }
}

struct SipSettingsView: View {
    @ObservedObject private var phone = SipPhone.shared
    @State private var server = ""
    @State private var username = ""
    @State private var password = ""
    @State private var domain = ""
    @State private var transport = "udp"
    @State private var message = ""
    @State private var loaded = false

    var body: some View {
        List {
            Section {
                Text("Podłącz konto SIP od swojego operatora (np. telefonii internetowej albo centralki w firmie). Będziesz dzwonić na zwykłe numery i odbierać połączenia na swój numer, gdy Rozmowy są otwarte.")
                    .font(.footnote).foregroundStyle(Theme.soft)
                if let label = phone.accountLabel {
                    Text("\(phone.registered ? "●" : "○") \(label) · \(phone.registration)")
                        .font(.caption.bold()).foregroundStyle(phone.registered ? Theme.lime : Theme.muted)
                }
            } footer: { Text("Dane konta zostają tylko na tym iPhonie – hasło jest w pęku kluczy i nie trafia do Rozmów. Za połączenia płacisz operatorowi.") }
            .listRowBackground(Theme.panel)
            Section {
                TextField("Serwer SIP, np. sip.operator.pl", text: $server).keyboardType(.URL)
                TextField("Login (użytkownik SIP)", text: $username)
                SecureField("Hasło SIP", text: $password)
                TextField("Domena (opcjonalnie)", text: $domain).keyboardType(.URL)
                Picker("Transport", selection: $transport) {
                    Text("UDP").tag("udp"); Text("TCP").tag("tcp"); Text("TLS").tag("tls")
                }
                .pickerStyle(.segmented)
            }
            .textInputAutocapitalization(.never).autocorrectionDisabled()
            .foregroundStyle(Theme.soft)
            .listRowBackground(Theme.panel)
            Section {
                Button("Zapisz i połącz") {
                    let clean = SipAccountData(server: server.trimmingCharacters(in: .whitespaces), username: username.trimmingCharacters(in: .whitespaces),
                                               password: password, domain: domain.trimmingCharacters(in: .whitespaces), transport: transport)
                    guard !clean.server.isEmpty, !clean.username.isEmpty, !clean.password.isEmpty else {
                        message = "Wpisz serwer, login i hasło od operatora."; return
                    }
                    SipStore.save(clean)
                    phone.apply(clean)
                    message = "Zapisano. Łączę z operatorem…"
                }
                .bold().foregroundStyle(Theme.lime)
                if phone.accountLabel != nil {
                    Button("Usuń konto SIP z telefonu", role: .destructive) {
                        phone.remove()
                        server = ""; username = ""; password = ""; domain = ""
                        message = "Usunięto konto SIP z tego iPhone'a."
                    }
                }
            } footer: { if !message.isEmpty { Text(message) } }
            .listRowBackground(Theme.panel)
        }
        .scrollContentBackground(.hidden)
        .background(Theme.ink)
        .navigationTitle("Konto SIP")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            guard !loaded else { return }
            loaded = true
            if let saved = SipStore.load() {
                server = saved.server; username = saved.username; password = saved.password; domain = saved.domain; transport = saved.transport
            }
        }
    }
}

struct SipDialerView: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var phone = SipPhone.shared
    @State private var number = ""
    @State private var message = ""
    @State private var tab = 0
    @State private var chatPeer: String?

    var body: some View {
        NavigationStack {
            VStack(spacing: 16) {
                Text(phone.accountLabel.map { "\($0) · \(phone.registered ? "połączono" : phone.registration)" } ?? "Brak konta SIP")
                    .font(.caption).foregroundStyle(phone.registered ? Theme.lime : Theme.muted).lineLimit(1)
                if phone.inCall { callView } else {
                    Picker("Widok", selection: $tab) {
                        Text("Klawiatura").tag(0)
                        Text(phone.unread.isEmpty ? "Wiadomości" : "Wiadomości (\(phone.unread.count))").tag(1)
                    }
                    .pickerStyle(.segmented)
                    if tab == 0 { dialView } else { SipConversationsView(onOpen: { chatPeer = $0 }) }
                }
            }
            .padding(20)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Theme.ink)
            .navigationDestination(item: $chatPeer) { peer in SipChatView(peer: peer) }
            .navigationTitle("Telefon")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if !phone.inCall {
                    ToolbarItem(placement: .cancellationAction) { Button("Zamknij") { dismiss() } }
                    ToolbarItem(placement: .topBarTrailing) { NavigationLink("Konto") { SipSettingsView() } }
                }
            }
        }
        .onAppear { UIApplication.shared.isIdleTimerDisabled = true }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
    }

    @ViewBuilder private var dialView: some View {
        if phone.accountLabel == nil {
            Text("Aby dzwonić, podłącz swoje konto SIP od operatora.").font(.footnote).foregroundStyle(Theme.muted)
            NavigationLink { SipSettingsView() } label: { Text("Podłącz konto SIP").bold().foregroundStyle(Theme.ink).padding(.horizontal, 20).padding(.vertical, 10).background(Theme.lime, in: Capsule()) }
        }
        Spacer()
        HStack {
            Text(number.isEmpty ? "Numer lub adres SIP" : number)
                .font(.system(size: number.count > 14 ? 22 : 30, weight: .semibold))
                .foregroundStyle(number.isEmpty ? Theme.muted : Theme.soft).lineLimit(1).minimumScaleFactor(0.5)
            if !number.isEmpty {
                Button { number.removeLast() } label: { Image(systemName: "delete.left").foregroundStyle(Theme.muted) }.accessibilityLabel("Usuń cyfrę")
            }
        }
        if !message.isEmpty { Text(message).font(.caption).foregroundStyle(Theme.error) }
        DialPad(onPlus: { number += "+" }) { number.append($0) }
        HStack(spacing: 40) {
            callButton("phone.fill", "Zadzwoń", Theme.lime) {
                requestMic { ok in message = ok ? (phone.dial(number) ?? "") : "Zezwól na mikrofon w Ustawieniach iPhone'a." }
            }
            callButton("paperplane.fill", "Napisz", Theme.panel2) {
                if let peer = phone.peer(for: number) { message = ""; chatPeer = peer }
                else { message = phone.accountLabel == nil ? "Najpierw podłącz konto SIP w ustawieniach." : "Wpisz numer albo adres SIP." }
            }
        }
    }

    @ViewBuilder private var callView: some View {
        Spacer().frame(height: 20)
        Avatar(label: initials(phone.callPeer), size: 90)
        Text(phone.callPeer).font(.title.bold()).foregroundStyle(Theme.soft).lineLimit(1).minimumScaleFactor(0.5)
        Text(phone.callState).font(.subheadline).foregroundStyle(Theme.muted)
        Spacer()
        if phone.incoming {
            HStack(spacing: 60) {
                callButton("phone.down.fill", "Odrzuć", Theme.error) { phone.decline() }
                callButton("phone.fill", "Odbierz", Theme.lime) { requestMic { ok in if ok { phone.accept() } } }
            }
        } else {
            DialPad { phone.dtmf($0) }
            HStack(spacing: 14) {
                pill(phone.muted ? "Wyciszony" : "Mikrofon", active: phone.muted) { phone.toggleMute() }
                pill("Głośnik", active: phone.speaker) { phone.toggleSpeaker() }
            }
            callButton("phone.down.fill", "Rozłącz", Theme.error) { phone.hangup() }
        }
    }

    private func requestMic(_ done: @escaping (Bool) -> Void) {
        AVAudioApplication.requestRecordPermission { ok in DispatchQueue.main.async { done(ok) } }
    }

    private func pill(_ label: String, active: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(label).font(.subheadline.bold()).foregroundStyle(active ? Theme.ink : Theme.soft)
                .padding(.horizontal, 16).padding(.vertical, 9).background(active ? Theme.soft : Theme.panel2, in: Capsule())
        }
    }

    private func callButton(_ icon: String, _ label: String, _ color: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 6) {
                Image(systemName: icon).font(.title2).foregroundStyle(color == Theme.lime ? Theme.ink : .white)
                    .frame(width: 70, height: 70).background(color, in: Circle())
                Text(label).font(.caption).foregroundStyle(Theme.soft)
            }
        }
        .accessibilityLabel(label)
    }
}

private struct DialPad: View {
    var onPlus: (() -> Void)?
    let onDigit: (Character) -> Void
    private let rows = ["123", "456", "789", "*0#"]

    var body: some View {
        VStack(spacing: 12) {
            ForEach(rows, id: \.self) { row in
                HStack(spacing: 20) {
                    ForEach(Array(row), id: \.self) { digit in
                        // Przytrzymanie zera wstawia „+” (jak w zwykłym telefonie); mały „+” to tylko podpis.
                        let plus = digit == "0" ? onPlus : nil
                        VStack(spacing: 0) {
                            Text(String(digit)).font(.system(size: 28)).foregroundStyle(Theme.soft)
                            if plus != nil { Text("+").font(.caption2).foregroundStyle(Theme.muted) }
                        }
                        .frame(width: 72, height: 72).background(Theme.panel2, in: Circle())
                        .contentShape(Circle())
                        .onTapGesture { onDigit(digit) }
                        .onLongPressGesture(minimumDuration: 0.5) {
                            guard let plus else { return }
                            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                            plus()
                        }
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(String(digit))
                        .accessibilityAddTraits(.isButton)
                        .accessibilityAction { onDigit(digit) }
                        .accessibilityAction(named: "Wstaw plus") { plus?() }
                    }
                }
            }
        }
    }
}

private struct SipConversationsView: View {
    @ObservedObject private var phone = SipPhone.shared
    let onOpen: (String) -> Void
    @State private var target = ""
    @State private var error = ""

    private var conversations: [(peer: String, last: SipMessage)] {
        Swift.Dictionary(grouping: phone.messages, by: { (m: SipMessage) in m.peer })
            .compactMap { peer, list in list.max(by: { $0.time < $1.time }).map { (peer, $0) } }
            .sorted { $0.last.time > $1.last.time }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                TextField("Numer lub adres SIP", text: $target)
                    .textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.emailAddress)
                    .padding(10).background(Theme.panel, in: RoundedRectangle(cornerRadius: 12)).foregroundStyle(Theme.soft)
                Button("Napisz") {
                    if let peer = phone.peer(for: target) { error = ""; target = ""; onOpen(peer) }
                    else { error = phone.accountLabel == nil ? "Najpierw podłącz konto SIP w ustawieniach." : "Wpisz numer albo adres SIP." }
                }
                .bold().foregroundStyle(Theme.lime)
            }
            if !error.isEmpty { Text(error).font(.caption).foregroundStyle(Theme.error) }
            Text("Wiadomości SIP (SMS przez operatora SIP) – działa, jeśli Twój operator je obsługuje. Historia zostaje tylko na tym iPhonie.")
                .font(.caption2).foregroundStyle(Theme.muted)
            if conversations.isEmpty {
                Text("Nie masz jeszcze wiadomości SIP.").font(.footnote).foregroundStyle(Theme.muted).padding(.top, 8)
            }
            ScrollView {
                VStack(spacing: 8) {
                    ForEach(conversations, id: \.peer) { item in
                        Button { onOpen(item.peer) } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(sipPeerName(item.peer)).bold().foregroundStyle(Theme.soft).lineLimit(1)
                                    Text((item.last.outgoing ? "Ty: " : "") + item.last.text).font(.footnote).foregroundStyle(Theme.muted).lineLimit(1)
                                }
                                Spacer()
                                if phone.unread.contains(item.peer) { Circle().fill(Theme.lime).frame(width: 10, height: 10).accessibilityLabel("Nowe") }
                            }
                            .padding(14).background(Theme.panel, in: RoundedRectangle(cornerRadius: 14))
                        }
                    }
                }
            }
        }
        .frame(maxHeight: .infinity, alignment: .top)
    }
}

struct SipChatView: View {
    let peer: String
    @ObservedObject private var phone = SipPhone.shared
    @State private var draft = ""
    @State private var error = ""

    private var thread: [SipMessage] { phone.messages.filter { $0.peer == peer } }

    var body: some View {
        VStack(spacing: 0) {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(spacing: 6) {
                        ForEach(thread) { m in
                            VStack(alignment: m.outgoing ? .trailing : .leading, spacing: 2) {
                                Text(m.text).foregroundStyle(m.outgoing ? Theme.ink : Theme.soft)
                                    .padding(.horizontal, 12).padding(.vertical, 8)
                                    .background(m.outgoing ? Theme.lime : Theme.panel2, in: RoundedRectangle(cornerRadius: 16))
                                if m.failed { Text("Nie dostarczono").font(.caption2).foregroundStyle(Theme.error) }
                            }
                            .frame(maxWidth: .infinity, alignment: m.outgoing ? .trailing : .leading)
                            .id(m.id)
                        }
                    }
                    .padding(12)
                }
                .onAppear { phone.markRead(peer); proxy.scrollTo(thread.last?.id, anchor: .bottom) }
                .onChange(of: thread.count) {
                    phone.markRead(peer)
                    withAnimation { proxy.scrollTo(thread.last?.id, anchor: .bottom) }
                }
            }
            if !error.isEmpty { Text(error).font(.caption).foregroundStyle(Theme.error).padding(.horizontal) }
            HStack {
                TextField("Wiadomość SIP", text: $draft, axis: .vertical).lineLimit(1...4)
                    .padding(10).background(Theme.panel2, in: RoundedRectangle(cornerRadius: 18)).foregroundStyle(Theme.soft)
                Button {
                    error = phone.sendMessage(to: peer, text: draft) ?? ""
                    if error.isEmpty { draft = "" }
                } label: { Image(systemName: "paperplane.fill").font(.title3).foregroundStyle(draft.trimmingCharacters(in: .whitespaces).isEmpty ? Theme.muted : Theme.lime) }
                .disabled(draft.trimmingCharacters(in: .whitespaces).isEmpty)
                .accessibilityLabel("Wyślij")
            }
            .padding(10).background(Theme.panel)
        }
        .background(Theme.ink)
        .navigationTitle(sipPeerName(peer))
        .navigationBarTitleDisplayMode(.inline)
    }
}
