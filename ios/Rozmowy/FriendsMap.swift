import SwiftUI
import MapKit
import CoreLocation
import FirebaseFirestore

// Mapa znajomych – te same dane co na Androidzie: locations/{uid} z listą viewers.

struct FriendLocation: Identifiable {
    let id: String
    let name: String
    let coordinate: CLLocationCoordinate2D
    let battery: Int
    let updatedAt: Date
}

/// Wysyła położenie do bazy, gdy udostępnianie jest włączone i aplikacja jest otwarta.
final class LocationSharer: NSObject, ObservableObject, CLLocationManagerDelegate {
    static let shared = LocationSharer()
    @Published var myLocation: CLLocation?
    @Published var authorization: CLAuthorizationStatus = .notDetermined
    @Published var sharing = UserDefaults.standard.bool(forKey: "locationSharing")

    private let manager = CLLocationManager()
    private var lastSent: CLLocation?
    private var lastSentAt = Date.distantPast
    private var db: Firestore?
    private var uid = ""
    private var name: () -> String = { "Znajomy" }
    /// Dziecko: komu wolno pokazać położenie (nil = wszystkim znajomym, [] = nikomu).
    private var allowedViewers: (([String], @escaping ([String]?) -> Void) -> Void)?

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
        manager.distanceFilter = 25
        authorization = manager.authorizationStatus
    }

    func configure(db: Firestore, uid: String, name: @escaping () -> String, viewers: (([String], @escaping ([String]?) -> Void) -> Void)? = nil) {
        self.db = db; self.uid = uid; self.name = name; self.allowedViewers = viewers
        lastSent = nil
        if sharing { start() }
    }

    func start() {
        if manager.authorizationStatus == .notDetermined { manager.requestWhenInUseAuthorization() }
        manager.startUpdatingLocation()
    }

    func setSharing(_ on: Bool) {
        sharing = on
        UserDefaults.standard.set(on, forKey: "locationSharing")
        if on {
            lastSent = nil
            start()
            if let myLocation { publish(myLocation) }
        } else if let db, !uid.isEmpty {
            db.collection("locations").document(uid).delete()
        }
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        authorization = manager.authorizationStatus
        if authorization == .authorizedWhenInUse || authorization == .authorizedAlways { manager.startUpdatingLocation() }
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let location = locations.last else { return }
        myLocation = location
        if sharing { publish(location) }
    }

    private func publish(_ location: CLLocation) {
        guard let db, !uid.isEmpty else { return }
        let moved = lastSent.map { location.distance(from: $0) } ?? .greatestFiniteMagnitude
        if moved < 25 && Date().timeIntervalSince(lastSentAt) < 120 { return }
        lastSent = location; lastSentAt = Date()
        let uid = uid
        let hidden = Set(UserDefaults.standard.stringArray(forKey: "locationHidden") ?? [])
        db.collection("users").document(uid).collection("contacts").getDocuments { [weak self] snap, _ in
            guard let self, let snap else { return }
            let contacts = snap.documents.map(\.documentID).filter { $0 != uid && !hidden.contains($0) }
            let send: ([String]?) -> Void = { viewers in
                guard let viewers else { return }
                UIDevice.current.isBatteryMonitoringEnabled = true
                let battery = Int((UIDevice.current.batteryLevel < 0 ? 1 : UIDevice.current.batteryLevel) * 100)
                db.collection("locations").document(uid).setData([
                    "name": String(self.name().prefix(32)),
                    "lat": location.coordinate.latitude, "lng": location.coordinate.longitude,
                    "accuracy": location.horizontalAccuracy, "battery": min(100, max(0, battery)),
                    "viewers": Array(viewers.prefix(200)), "updatedAt": FieldValue.serverTimestamp()
                ])
            }
            if let allowedViewers { allowedViewers(contacts, send) } else { send(contacts) }
        }
    }
}

struct FriendsMapView: View {
    @EnvironmentObject var session: Session
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var sharer = LocationSharer.shared
    let contacts: [String]
    @State private var friends: [FriendLocation] = []
    @State private var listener: ListenerRegistration?
    @State private var camera: MapCameraPosition = .userLocation(fallback: .automatic)
    @State private var kidLocation = "friends"
    @State private var showPrivacy = false

    private var isKid: Bool { session.profile?.kid == true }
    private var sharingAllowed: Bool { !isKid || kidLocation != "off" }

    var body: some View {
        NavigationStack {
            ZStack(alignment: .bottom) {
                Map(position: $camera) {
                    UserAnnotation()
                    ForEach(friends) { friend in
                        Annotation(friend.name, coordinate: friend.coordinate) {
                            Text(initials(friend.name)).font(.caption.bold()).foregroundStyle(Theme.ink)
                                .frame(width: 36, height: 36)
                                .background(Theme.lime, in: Circle())
                                .overlay(Circle().stroke(Theme.ink, lineWidth: 2))
                        }
                    }
                }
                .mapStyle(.standard(elevation: .flat, pointsOfInterest: .excludingAll))
                .mapControls { MapCompass(); MapUserLocationButton() }

                panel
            }
            .navigationTitle("Mapa znajomych")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Zamknij") { dismiss() } }
                ToolbarItem(placement: .topBarTrailing) {
                    Button { showPrivacy = true } label: { Image(systemName: "eye.slash") }.disabled(!sharingAllowed)
                }
            }
        }
        .sheet(isPresented: $showPrivacy) { LocationPrivacySheet(contacts: contacts) }
        .onAppear(perform: listen)
        .onDisappear { listener?.remove(); listener = nil }
    }

    private var panel: some View {
        VStack(alignment: .leading, spacing: 10) {
            Toggle(isOn: Binding(get: { sharer.sharing && sharingAllowed }, set: { sharer.setSharing($0) })) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Udostępniaj moje położenie").font(.subheadline.bold()).foregroundStyle(Theme.soft)
                    Text(sharer.sharing && sharingAllowed ? "Znajomi widzą, gdzie jesteś" : "Tryb ducha – nikt Cię nie widzi")
                        .font(.caption).foregroundStyle(sharer.sharing && sharingAllowed ? Theme.lime : Theme.muted)
                }
            }
            .tint(Theme.lime)
            .disabled(!sharingAllowed)
            if isKid {
                Text(kidLocation == "off" ? "Rodzic wyłączył udostępnianie położenia." :
                     kidLocation == "parent" ? "Twoje położenie widzi tylko rodzic." : "Twoje położenie widzą znajomi zatwierdzeni przez rodzica.")
                    .font(.caption).foregroundStyle(KidTheme.sky)
            }
            if sharer.authorization == .denied || sharer.authorization == .restricted {
                Text("Rozmowy nie mają dostępu do lokalizacji. Włącz go w Ustawieniach iPhone'a → Rozmowy → Lokalizacja.")
                    .font(.caption).foregroundStyle(Theme.error)
            }
            if friends.isEmpty {
                Text("Nikt ze znajomych nie udostępnia teraz położenia.").font(.caption).foregroundStyle(Theme.muted)
            } else {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 10) {
                        ForEach(friends) { friend in
                            Button {
                                withAnimation { camera = .region(MKCoordinateRegion(center: friend.coordinate, latitudinalMeters: 800, longitudinalMeters: 800)) }
                            } label: {
                                HStack(spacing: 8) {
                                    Avatar(label: initials(friend.name), size: 32)
                                    VStack(alignment: .leading, spacing: 1) {
                                        Text(friend.name).font(.caption.bold()).foregroundStyle(Theme.soft)
                                        Text(details(friend)).font(.caption2).foregroundStyle(Theme.muted)
                                    }
                                }
                                .padding(8)
                                .background(Theme.panel2, in: RoundedRectangle(cornerRadius: 12))
                            }
                        }
                    }
                }
            }
        }
        .padding(16)
        .background(Theme.panel.opacity(0.96), in: RoundedRectangle(cornerRadius: 20))
        .padding(12)
        .frame(maxWidth: 560)
    }

    private func details(_ friend: FriendLocation) -> String {
        var parts: [String] = []
        if let me = sharer.myLocation {
            let meters = me.distance(from: CLLocation(latitude: friend.coordinate.latitude, longitude: friend.coordinate.longitude))
            parts.append(meters < 1000 ? "\(Int(meters)) m" : String(format: "%.1f km", meters / 1000))
        }
        let minutes = Int(Date().timeIntervalSince(friend.updatedAt) / 60)
        parts.append(minutes < 1 ? "przed chwilą" : minutes < 60 ? "\(minutes) min temu" : "\(minutes / 60) h temu")
        parts.append("🔋 \(friend.battery)%")
        return parts.joined(separator: " · ")
    }

    private func listen() {
        guard listener == nil, let uid = session.user?.uid else { return }
        sharer.start()
        listener = session.db.collection("locations").whereField("viewers", arrayContains: uid).addSnapshotListener { snap, _ in
            guard let snap else { return }
            friends = snap.documents.compactMap { doc in
                guard let lat = doc.get("lat") as? Double, let lng = doc.get("lng") as? Double else { return nil }
                return FriendLocation(id: doc.documentID, name: doc.get("name") as? String ?? "Znajomy",
                                      coordinate: CLLocationCoordinate2D(latitude: lat, longitude: lng),
                                      battery: doc.get("battery") as? Int ?? 0,
                                      updatedAt: (doc.get("updatedAt") as? Timestamp)?.dateValue() ?? Date())
            }.sorted { $0.updatedAt > $1.updatedAt }
        }
        if isKid {
            session.db.collection("kidSettings").document(uid).getDocument { snap, _ in kidLocation = KidSettings(snap?.data()).location }
        }
    }
}

/// Wybór znajomych, przed którymi ukrywasz położenie.
struct LocationPrivacySheet: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var names = Names.shared
    let contacts: [String]
    @State private var hidden = Set(UserDefaults.standard.stringArray(forKey: "locationHidden") ?? [])

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(contacts, id: \.self) { uid in
                        Toggle(isOn: Binding(get: { !hidden.contains(uid) }, set: { if $0 { hidden.remove(uid) } else { hidden.insert(uid) } })) {
                            Text(names.byUid[uid] ?? "…").foregroundStyle(Theme.soft)
                        }
                        .tint(Theme.lime)
                    }
                } footer: { Text("Wyłączeni znajomi nie zobaczą Cię na mapie.") }
                .listRowBackground(Theme.panel)
            }
            .scrollContentBackground(.hidden)
            .background(Theme.ink)
            .navigationTitle("Kto widzi moje położenie")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Gotowe") {
                        UserDefaults.standard.set(Array(hidden), forKey: "locationHidden")
                        LocationSharer.shared.setSharing(LocationSharer.shared.sharing)
                        dismiss()
                    }.bold()
                }
            }
        }
    }
}
