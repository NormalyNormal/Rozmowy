import SwiftUI
import VisionKit
import FirebaseFirestore

private struct PairDevice: Identifiable {
    let id: String
    let desktopUid: String
    let name: String
}

/// Ustawienia – te same sekcje co w Rozmowach na Androidzie.
struct SettingsView: View {
    @EnvironmentObject var session: Session
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var devices: [PairDevice] = []
    @State private var listener: ListenerRegistration?
    @State private var desktopAllowed = true
    @State private var scanning = false
    @State private var candidate: PairDevice?
    @State private var busy = false
    @State private var message = ""
    @State private var confirmSwitch = false
    @State private var settingPin = false

    private var profile: Profile? { session.profile }
    private var isKid: Bool { profile?.kid == true }
    private var isStudent: Bool { profile?.isStudent == true }
    private var email: String { session.user?.email ?? "" }
    private var version: String {
        let info = Bundle.main.infoDictionary
        return "\(info?["CFBundleShortVersionString"] as? String ?? "") (\(info?["CFBundleVersion"] as? String ?? ""))"
    }

    var body: some View {
        NavigationStack {
            List {
                // Profil
                Section {
                    HStack(spacing: 14) {
                        if isKid { KidsMark(size: 56) } else { Avatar(label: initials(profile?.name ?? "?"), size: 56) }
                        VStack(alignment: .leading, spacing: 3) {
                            Text(profile?.name ?? "Twoje konto").font(.title3.bold()).foregroundStyle(Theme.soft)
                            Text(RecentAccounts.label(email)).font(.subheadline).foregroundStyle(Theme.muted)
                            if isKid { Text("Rozmowy Kids").font(.caption.bold()).foregroundStyle(KidTheme.sun) }
                        }
                    }
                    .padding(.vertical, 6)
                }
                .listRowBackground(Theme.panel)

                // Dodawanie przez zbliżenie
                Section {
                    Text("Na Androidzie znajomych dodaje się, potrząsając telefonami obok siebie. Na iPhonie ta funkcja jeszcze nie działa – dodawaj znajomych przyciskiem ＋ na liście rozmów.")
                        .font(.footnote).foregroundStyle(Theme.soft)
                    if isStudent {
                        Text("Na loginie szkolnym znajomych dodajesz po loginie ze swojej szkoły.").font(.caption).foregroundStyle(Theme.muted)
                    } else if isKid {
                        Text("W Rozmowach Kids nowych znajomych zatwierdza rodzic.").font(.caption).foregroundStyle(KidTheme.sky)
                    }
                } header: { header("Dodawanie przez zbliżenie") }
                .listRowBackground(Theme.panel)

                // Moje dzieci
                if !isKid && !isStudent {
                    Section {
                        MyKidsSection().listRowInsets(EdgeInsets(top: 12, leading: 16, bottom: 12, trailing: 16))
                    }
                    .listRowBackground(Theme.panel)
                }

                // Konto
                Section {
                    Text("Zalogowano jako \(RecentAccounts.label(email))").font(.subheadline).foregroundStyle(Theme.soft)
                    Button { confirmSwitch = true } label: {
                        Label("Przeloguj na inne konto", systemImage: "arrow.triangle.2.circlepath").foregroundStyle(Theme.lime)
                    }
                } header: { header("Konto") } footer: {
                    Text(PinVault.has(email)
                         ? "Wylogujesz się z tego konta. Wrócisz na nie z listy ostatnich kont, wpisując PIN."
                         : "Wylogujesz się z tego konta. Przy logowaniu wybierzesz je z listy ostatnich kont – możesz ustawić PIN, żeby nie wpisywać hasła.")
                }
                .listRowBackground(Theme.panel)

                // Tryb szkolny
                Section {
                    if let p = profile, !p.schoolId.isEmpty {
                        Text("Login szkolny: \(p.schoolLogin) · kod szkoły \(p.schoolId)").font(.subheadline).foregroundStyle(Theme.soft)
                    }
                    if isStudent {
                        Text("Piszesz i rozmawiasz z osobami ze swojej szkoły.").font(.caption).foregroundStyle(Theme.muted)
                    } else if !isKid {
                        NavigationLink { SchoolView() } label: {
                            Label("Szkoła, klasy i loginy uczniów", systemImage: "graduationcap").foregroundStyle(Theme.lime)
                        }
                    }
                } header: { header("Tryb szkolny") } footer: {
                    if !isStudent && !isKid { Text("Załóż szkołę, dodaj klasy i wydaj uczniom loginy szkolne.") }
                }
                .listRowBackground(Theme.panel)

                // Telefon SIP z własnego konta (nie dla dzieci i uczniów)
                if !isKid && !isStudent {
                    Section {
                        NavigationLink { SipSettingsView() } label: {
                            Label("Konto SIP", systemImage: "phone.connection").foregroundStyle(Theme.lime)
                        }
                    } header: { header("Telefon (SIP)") } footer: {
                        Text(SipPhone.shared.accountLabel.map { "\($0) · \(SipPhone.shared.registration)" } ?? "Podłącz własne konto SIP od operatora i dzwoń na zwykłe numery.")
                    }
                    .listRowBackground(Theme.panel)
                }

                // Połączenie z komputerem
                if desktopAllowed {
                    Section {
                        Text("Zeskanuj kod QR wyświetlony w aplikacji na laptopie. Sprawdź nazwę komputera i zatwierdź logowanie.")
                            .font(.footnote).foregroundStyle(Theme.soft)
                        Button {
                            message = ""
                            if DataScannerViewController.isSupported && DataScannerViewController.isAvailable { scanning = true }
                            else { message = "Ten iPhone nie może teraz skanować kodów QR (sprawdź dostęp do aparatu)." }
                        } label: {
                            Label("Zeskanuj kod QR", systemImage: "qrcode.viewfinder").foregroundStyle(Theme.lime)
                        }
                        .disabled(busy)
                        if !message.isEmpty { Text(message).font(.caption).foregroundStyle(Theme.muted) }
                    } header: { header("Połączenie z komputerem") }
                    .listRowBackground(Theme.panel)

                    Section {
                        if devices.isEmpty {
                            Text("Nie połączono jeszcze żadnego komputera.").font(.footnote).foregroundStyle(Theme.muted)
                        }
                        ForEach(devices) { device in
                            HStack {
                                Image(systemName: "laptopcomputer").foregroundStyle(Theme.lime)
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(device.name).font(.subheadline.bold()).foregroundStyle(Theme.soft)
                                    Text("Zalogowano przez kod QR").font(.caption2).foregroundStyle(Theme.muted)
                                }
                                Spacer()
                                Button("Wyloguj") {
                                    session.db.collection("deviceSessions").document(device.id)
                                        .updateData(["revoked": true, "revokedAt": FieldValue.serverTimestamp()])
                                }
                                .buttonStyle(.borderless).foregroundStyle(Theme.error)
                            }
                        }
                    } header: { header("Połączone urządzenia") }
                    .listRowBackground(Theme.panel)
                } else {
                    Section {
                        Text("Logowanie na komputerze wyłączył rodzic.").font(.footnote).foregroundStyle(KidTheme.sky)
                    } header: { header("Połączenie z komputerem") }
                    .listRowBackground(Theme.panel)
                }

                // Informacje
                Section {
                    Link(destination: termsURL) {
                        Label("Regulamin i polityka prywatności", systemImage: "doc.text").foregroundStyle(Theme.lime)
                    }
                    Link(destination: URL(string: "https://rozmowy-android.web.app/")!) {
                        Label("Rozmowy w przeglądarce", systemImage: "globe").foregroundStyle(Theme.lime)
                    }
                    HStack {
                        Text("Wersja").foregroundStyle(Theme.soft)
                        Spacer()
                        Text(version).foregroundStyle(Theme.muted)
                    }
                } header: { header("Informacje") } footer: {
                    Text("Usunięcie konta: napisz na adres podany w regulaminie.")
                }
                .listRowBackground(Theme.panel)
            }
            .scrollContentBackground(.hidden)
            .background(Theme.ink)
            .frame(maxWidth: 640)
            .frame(maxWidth: .infinity)
            .background(Theme.ink)
            .navigationTitle("Ustawienia")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Gotowe") { dismiss() }.bold() } }
        }
        .sheet(isPresented: $scanning) {
            QRScannerView { code in scanning = false; handleCode(code) }
                .ignoresSafeArea()
        }
        .alert("Zalogować komputer?", isPresented: Binding(get: { candidate != nil }, set: { if !$0 && !busy { candidate = nil } }), presenting: candidate) { device in
            Button("Anuluj", role: .cancel) { candidate = nil }
            Button(busy ? "Łączenie…" : "Zatwierdź") { approve(device) }
        } message: { device in
            Text("Urządzenie „\(device.name)” uzyska dostęp do Twoich rozmów przez 30 dni. Możesz je w każdej chwili wylogować w Ustawieniach.")
        }
        .confirmationDialog("Przelogować na inne konto?", isPresented: $confirmSwitch, titleVisibility: .visible) {
            if !email.isEmpty && !PinVault.has(email) {
                Button("Ustaw PIN i przeloguj") { settingPin = true }
            }
            if PinVault.has(email) {
                Button("Usuń PIN tego konta", role: .destructive) { PinVault.remove(email) }
            }
            Button(PinVault.has(email) ? "Przeloguj (wrócisz PIN-em)" : "Przeloguj bez PIN-u", role: .destructive) { dismiss(); session.signOut() }
        } message: {
            Text("Z PIN-em wrócisz na to konto bez wpisywania hasła.")
        }
        .sheet(isPresented: $settingPin) {
            SetPinSheet(email: email) { dismiss(); session.signOut() }
        }
        .onAppear(perform: listen)
        .onDisappear { listener?.remove(); listener = nil }
    }

    private func header(_ title: String) -> some View {
        Text(title.uppercased()).font(.caption.bold()).foregroundStyle(Theme.muted)
    }

    private func listen() {
        guard listener == nil, let uid = session.user?.uid else { return }
        let db = session.db
        listener = db.collection("deviceSessions").whereField("accountUid", isEqualTo: uid).addSnapshotListener { snap, _ in
            guard let snap else { return }
            devices = snap.documents.compactMap { doc in
                guard doc.get("revoked") as? Bool != true, let desktopUid = doc.get("desktopUid") as? String else { return nil }
                return PairDevice(id: doc.documentID, desktopUid: desktopUid, name: doc.get("deviceName") as? String ?? "Komputer")
            }
        }
        // Konto dziecka: logowanie na komputerze musi włączyć rodzic.
        if isKid {
            db.collection("kidSettings").document(uid).getDocument { snap, _ in
                desktopAllowed = KidSettings(snap?.data()).desktop
            }
        }
    }

    /// Kod QR z aplikacji na komputerze: {"type":"rozmowy-pair","pairId":…,"desktopUid":…}
    private func handleCode(_ raw: String) {
        guard let data = raw.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              json["type"] as? String == "rozmowy-pair",
              let pairId = json["pairId"] as? String, !pairId.isEmpty,
              let desktopUid = json["desktopUid"] as? String, !desktopUid.isEmpty else {
            message = "Ten kod QR nie jest kodem logowania Rozmowy."; return
        }
        session.db.collection("pairRequests").document(pairId).getDocument { request, _ in
            let expiry = (request?.get("expiresAt") as? Timestamp)?.dateValue() ?? .distantPast
            guard let request, request.exists, request.get("desktopUid") as? String == desktopUid,
                  request.get("status") as? String == "pending", expiry > Date() else {
                message = "Kod wygasł lub został już wykorzystany. Wygeneruj nowy na komputerze."; return
            }
            candidate = PairDevice(id: pairId, desktopUid: desktopUid, name: request.get("deviceName") as? String ?? "Komputer")
        }
    }

    private func approve(_ device: PairDevice) {
        guard let uid = session.user?.uid else { return }
        busy = true
        let db = session.db
        let accountName = String((profile?.name ?? email).prefix(100))
        db.collection("pairRequests").document(device.id).updateData([
            "status": "approved", "accountUid": uid, "accountName": accountName, "approvedAt": FieldValue.serverTimestamp()
        ]) { error in
            if error != nil { busy = false; candidate = nil; message = "Kod wygasł albo został już zatwierdzony. Wygeneruj nowy."; return }
            db.collection("deviceSessions").document(device.desktopUid).setData([
                "accountUid": uid, "desktopUid": device.desktopUid, "pairRequestId": device.id, "deviceName": device.name,
                "accountName": accountName, "createdAt": FieldValue.serverTimestamp(),
                "expiresAt": Timestamp(date: Date().addingTimeInterval(30 * 24 * 3600)), "revoked": false
            ]) { error in
                busy = false; candidate = nil
                message = error == nil ? "Komputer został połączony." : "Nie udało się zapisać połączenia. Spróbuj ponownie."
            }
        }
    }
}

/// Skaner kodów QR z aparatu (VisionKit).
struct QRScannerView: UIViewControllerRepresentable {
    let onCode: (String) -> Void

    func makeUIViewController(context: Context) -> DataScannerViewController {
        let scanner = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])], isHighlightingEnabled: true)
        scanner.delegate = context.coordinator
        try? scanner.startScanning()
        return scanner
    }
    func updateUIViewController(_ controller: DataScannerViewController, context: Context) {}
    func makeCoordinator() -> Coordinator { Coordinator(onCode: onCode) }

    final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        let onCode: (String) -> Void
        private var done = false
        init(onCode: @escaping (String) -> Void) { self.onCode = onCode }
        func dataScanner(_ scanner: DataScannerViewController, didAdd items: [RecognizedItem], allItems: [RecognizedItem]) {
            guard !done else { return }
            for case .barcode(let code) in items {
                if let value = code.payloadStringValue { done = true; scanner.stopScanning(); onCode(value); return }
            }
        }
    }
}
