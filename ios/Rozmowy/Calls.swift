import SwiftUI
import AVFoundation
import WebRTC
import FirebaseFirestore

// Rozmowy głosowe i wideo – ta sama sygnalizacja co na Androidzie:
//  • 1 na 1: calls/{id} (offer/answer/status) + callerCandidates / calleeCandidates
//  • grupowe: groupCalls/{chatId} z uczestnikami + links/{sesjaA_sesjaB} (mesh do 6 osób)
// Firestore służy tylko do wymiany SDP i kandydatów ICE; dźwięk i obraz idą bezpośrednio.

let groupCallMax = 6
private let heartbeatSeconds: TimeInterval = 15
let groupCallStaleMs: Int64 = 45_000

private func nowMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

enum RTC {
    static let factory: RTCPeerConnectionFactory = {
        RTCInitializeSSL()
        return RTCPeerConnectionFactory(encoderFactory: RTCDefaultVideoEncoderFactory(), decoderFactory: RTCDefaultVideoDecoderFactory())
    }()

    static func configuration() -> RTCConfiguration {
        let config = RTCConfiguration()
        config.iceServers = [RTCIceServer(urlStrings: ["stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302"])]
        config.sdpSemantics = .unifiedPlan
        config.continualGatheringPolicy = .gatherContinually
        return config
    }

    static let constraints = RTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: nil)

    static func configureAudio(speaker: Bool) {
        let audio = RTCAudioSession.sharedInstance()
        audio.lockForConfiguration()
        try? audio.setCategory(.playAndRecord, mode: speaker ? .videoChat : .voiceChat, options: [.allowBluetooth, .allowBluetoothA2DP])
        try? audio.overrideOutputAudioPort(speaker ? .speaker : .none)
        try? audio.setActive(true)
        audio.unlockForConfiguration()
    }

    static func releaseAudio() {
        let audio = RTCAudioSession.sharedInstance()
        audio.lockForConfiguration()
        try? audio.overrideOutputAudioPort(.none)
        try? audio.setActive(false)
        audio.unlockForConfiguration()
    }

    /// Kamera przednia; zwraca nil, jeśli urządzenie (np. symulator) nie ma kamery.
    static func startCamera(source: RTCVideoSource, width: Int32, fps: Int) -> RTCCameraVideoCapturer? {
        let devices = RTCCameraVideoCapturer.captureDevices()
        guard let device = devices.first(where: { $0.position == .front }) ?? devices.first else { return nil }
        let formats = RTCCameraVideoCapturer.supportedFormats(for: device)
        let format = formats.min { a, b in
            abs(CMVideoFormatDescriptionGetDimensions(a.formatDescription).width - width) <
                abs(CMVideoFormatDescriptionGetDimensions(b.formatDescription).width - width)
        }
        guard let format else { return nil }
        let maxFps = Int(format.videoSupportedFrameRateRanges.map(\.maxFrameRate).max() ?? 30)
        let capturer = RTCCameraVideoCapturer(delegate: source)
        capturer.startCapture(with: device, format: format, fps: min(fps, maxFps))
        return capturer
    }

    static func sdpMap(_ sdp: RTCSessionDescription) -> [String: Any] {
        ["type": RTCSessionDescription.string(for: sdp.type), "sdp": sdp.sdp]
    }

    static func sdp(from map: [String: Any]?, fallback: RTCSdpType) -> RTCSessionDescription? {
        guard let text = map?["sdp"] as? String, !text.isEmpty else { return nil }
        let type = (map?["type"] as? String).map { RTCSessionDescription.type(for: $0) } ?? fallback
        return RTCSessionDescription(type: type, sdp: text)
    }

    static func candidate(from data: [String: Any]) -> RTCIceCandidate? {
        guard let sdp = data["candidate"] as? String else { return nil }
        let index = (data["sdpMLineIndex"] as? NSNumber)?.int32Value ?? 0
        return RTCIceCandidate(sdp: sdp, sdpMLineIndex: index, sdpMid: data["sdpMid"] as? String)
    }
}

/// Wyświetla ścieżkę wideo WebRTC.
struct VideoTrackView: UIViewRepresentable {
    let track: RTCVideoTrack?
    var mirror = false

    final class Coordinator { var track: RTCVideoTrack? }
    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> RTCMTLVideoView {
        let view = RTCMTLVideoView(frame: .zero)
        view.videoContentMode = .scaleAspectFill
        view.clipsToBounds = true
        view.backgroundColor = .black
        if mirror { view.transform = CGAffineTransform(scaleX: -1, y: 1) }
        return view
    }

    func updateUIView(_ view: RTCMTLVideoView, context: Context) {
        guard context.coordinator.track !== track else { return }
        context.coordinator.track?.remove(view)
        context.coordinator.track = track
        track?.add(view)
    }

    static func dismantleUIView(_ view: RTCMTLVideoView, coordinator: Coordinator) {
        coordinator.track?.remove(view)
    }
}

// MARK: - Rozmowa 1 na 1

struct CallRoute: Identifiable, Equatable {
    let id: String
    let peerUid: String
    let peerName: String
    let incoming: Bool
    let video: Bool
}

final class OneToOneCall: NSObject, ObservableObject, Identifiable, RTCPeerConnectionDelegate {
    let route: CallRoute
    @Published var status: String
    @Published var accepted: Bool
    @Published var ended = false
    @Published var remoteVideo: RTCVideoTrack?
    @Published var localVideo: RTCVideoTrack?
    @Published var muted = false
    @Published var cameraOn: Bool
    @Published var speaker: Bool

    private let db: Firestore
    private let me: String
    private let myName: String
    private var peer: RTCPeerConnection?
    private var audioTrack: RTCAudioTrack?
    private var capturer: RTCCameraVideoCapturer?
    private var callListener: ListenerRegistration?
    private var candidateListener: ListenerRegistration?
    private var seenCandidates = Set<String>()
    private var closed = false
    private var callRef: DocumentReference { db.collection("calls").document(route.id) }
    private var ownSide: String { route.incoming ? "calleeCandidates" : "callerCandidates" }
    private var remoteSide: String { route.incoming ? "callerCandidates" : "calleeCandidates" }

    init(route: CallRoute, db: Firestore, me: String, myName: String) {
        self.route = route; self.db = db; self.me = me; self.myName = myName
        status = route.incoming ? "Połączenie przychodzące" : "Przygotowuję rozmowę…"
        accepted = !route.incoming
        cameraOn = route.video
        speaker = route.video
        super.init()
        if route.incoming {
            // Rozmówca może się rozłączyć, zanim odbierzemy.
            callListener = callRef.addSnapshotListener { [weak self] snap, _ in
                guard let self, let status = snap?.get("status") as? String else { return }
                if status == "ended" || status == "declined" { self.finish("Rozmowa zakończona") }
            }
        }
    }

    func startOutgoing() {
        requestPermissions { [weak self] ok in
            guard let self else { return }
            guard ok else { self.status = "Zezwól na mikrofon\(self.route.video ? " i kamerę" : "") w Ustawieniach iPhone'a."; return }
            self.callRef.setData([
                "callerUid": self.me, "calleeUid": self.route.peerUid,
                "callerName": self.myName, "calleeName": self.route.peerName,
                "callType": self.route.video ? "video" : "audio", "status": "ringing", "createdAt": nowMs()
            ]) { error in
                if let error { self.status = "Nie udało się rozpocząć połączenia: \(error.localizedDescription)"; return }
                self.preparePeer()
                self.callListener = self.callRef.addSnapshotListener { [weak self] snap, _ in
                    guard let self, let snap, !self.closed else { return }
                    switch snap.get("status") as? String {
                    case "accepted": self.status = "Łączenie…"
                    case "declined": self.finish("Rozmówca odrzucił połączenie"); return
                    case "ended": self.finish("Rozmowa zakończona"); return
                    default: break
                    }
                    if let peer = self.peer, peer.remoteDescription == nil,
                       let answer = RTC.sdp(from: snap.get("answer") as? [String: Any], fallback: .answer) {
                        peer.setRemoteDescription(answer) { [weak self] error in
                            DispatchQueue.main.async { if error == nil { self?.listenForCandidates() } }
                        }
                    }
                }
                self.peer?.offer(for: RTC.constraints) { [weak self] sdp, _ in
                    guard let self, let sdp else { return }
                    self.peer?.setLocalDescription(sdp) { error in
                        DispatchQueue.main.async {
                            guard error == nil else { self.status = "Błąd połączenia."; return }
                            self.callRef.updateData(["offer": RTC.sdpMap(sdp)])
                            self.status = "Dzwonienie…"
                        }
                    }
                }
            }
        }
    }

    func accept() {
        requestPermissions { [weak self] ok in
            guard let self else { return }
            guard ok else { self.status = "Zezwól na mikrofon\(self.route.video ? " i kamerę" : "") w Ustawieniach iPhone'a."; return }
            self.accepted = true
            self.status = "Łączenie…"
            self.callRef.getDocument { snap, _ in
                guard let offer = RTC.sdp(from: snap?.get("offer") as? [String: Any], fallback: .offer) else {
                    self.status = "Nie znaleziono sygnału połączenia. Spróbuj ponownie."; return
                }
                self.preparePeer()
                self.peer?.setRemoteDescription(offer) { error in
                    DispatchQueue.main.async {
                        guard error == nil else { self.status = "Błąd połączenia."; return }
                        self.listenForCandidates()
                        self.peer?.answer(for: RTC.constraints) { sdp, _ in
                            guard let sdp else { return }
                            self.peer?.setLocalDescription(sdp) { error in
                                DispatchQueue.main.async {
                                    guard error == nil else { return }
                                    self.callRef.updateData(["answer": RTC.sdpMap(sdp), "status": "accepted"])
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    func decline() {
        callRef.updateData(["status": "declined"])
        finish("Odrzucono")
    }

    func hangup() {
        callRef.updateData(["status": "ended", "endedAt": nowMs()])
        finish("Rozmowa zakończona")
    }

    func toggleMute() { muted.toggle(); audioTrack?.isEnabled = !muted }
    func toggleCamera() { cameraOn.toggle(); localVideo?.isEnabled = cameraOn }
    func toggleSpeaker() { speaker.toggle(); RTC.configureAudio(speaker: speaker) }

    private func requestPermissions(_ done: @escaping (Bool) -> Void) {
        AVCaptureDevice.requestAccess(for: .audio) { mic in
            guard mic else { DispatchQueue.main.async { done(false) }; return }
            guard self.route.video else { DispatchQueue.main.async { done(true) }; return }
            AVCaptureDevice.requestAccess(for: .video) { _ in DispatchQueue.main.async { done(true) } }
        }
    }

    private func preparePeer() {
        guard peer == nil else { return }
        RTC.configureAudio(speaker: speaker)
        guard let pc = RTC.factory.peerConnection(with: RTC.configuration(), constraints: RTC.constraints, delegate: self) else {
            status = "Nie udało się uruchomić połączenia."; return
        }
        peer = pc
        let audio = RTC.factory.audioTrack(with: RTC.factory.audioSource(with: RTC.constraints), trackId: "audio-\(route.id)")
        audioTrack = audio
        pc.add(audio, streamIds: ["s-\(route.id)"])
        if route.video {
            let source = RTC.factory.videoSource()
            capturer = RTC.startCamera(source: source, width: 640, fps: 24)
            if capturer == nil { status = "Brak kamery – rozmowa będzie głosowa z Twojej strony." }
            let track = RTC.factory.videoTrack(with: source, trackId: "video-\(route.id)")
            localVideo = track
            pc.add(track, streamIds: ["s-\(route.id)"])
        }
    }

    private func listenForCandidates() {
        candidateListener?.remove()
        candidateListener = callRef.collection(remoteSide).addSnapshotListener { [weak self] snap, _ in
            guard let self, let snap else { return }
            for doc in snap.documents where !self.seenCandidates.contains(doc.documentID) {
                self.seenCandidates.insert(doc.documentID)
                if let candidate = RTC.candidate(from: doc.data()) { self.peer?.add(candidate) { _ in } }
            }
        }
    }

    private func finish(_ text: String) {
        guard !closed else { return }
        closed = true
        status = text
        callListener?.remove(); candidateListener?.remove()
        capturer?.stopCapture()
        peer?.close(); peer = nil
        remoteVideo = nil
        RTC.releaseAudio()
        ended = true
    }

    // RTCPeerConnectionDelegate
    func peerConnection(_ peerConnection: RTCPeerConnection, didChange stateChanged: RTCSignalingState) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didAdd stream: RTCMediaStream) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didRemove stream: RTCMediaStream) {}
    func peerConnectionShouldNegotiate(_ peerConnection: RTCPeerConnection) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceGatheringState) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didRemove candidates: [RTCIceCandidate]) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didOpen dataChannel: RTCDataChannel) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceConnectionState) {
        DispatchQueue.main.async {
            switch newState {
            case .connected, .completed: self.status = "Połączono"
            case .disconnected: self.status = "Ponowne łączenie…"
            case .failed: self.status = "Nie udało się połączyć. Sieć może wymagać serwera pośredniczącego."
            default: break
            }
        }
    }
    func peerConnection(_ peerConnection: RTCPeerConnection, didGenerate candidate: RTCIceCandidate) {
        let data: [String: Any] = ["sdpMid": candidate.sdpMid ?? "", "sdpMLineIndex": candidate.sdpMLineIndex, "candidate": candidate.sdp]
        DispatchQueue.main.async { self.callRef.collection(self.ownSide).addDocument(data: data) }
    }
    func peerConnection(_ peerConnection: RTCPeerConnection, didAdd rtpReceiver: RTCRtpReceiver, streams mediaStreams: [RTCMediaStream]) {
        guard let track = rtpReceiver.track as? RTCVideoTrack else { return }
        DispatchQueue.main.async { self.remoteVideo = track }
    }
}

struct CallScreen: View {
    @ObservedObject var call: OneToOneCall
    let onClose: () -> Void

    var body: some View {
        ZStack {
            Theme.ink.ignoresSafeArea()
            if call.route.video && call.accepted {
                if let remote = call.remoteVideo {
                    VideoTrackView(track: remote).ignoresSafeArea()
                }
                if let local = call.localVideo, call.cameraOn {
                    VideoTrackView(track: local, mirror: true)
                        .frame(width: 110, height: 160)
                        .clipShape(RoundedRectangle(cornerRadius: 16))
                        .overlay(RoundedRectangle(cornerRadius: 16).stroke(Theme.lime, lineWidth: 1.5))
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                        .padding(.top, 70).padding(.trailing, 16)
                }
            }
            VStack(spacing: 14) {
                if !(call.route.video && call.remoteVideo != nil) {
                    Spacer()
                    Avatar(label: initials(call.route.peerName), size: 110)
                }
                Text(call.route.peerName).font(.title.bold()).foregroundStyle(Theme.soft).shadow(radius: 4)
                Text("\(call.route.video ? "Rozmowa wideo" : "Rozmowa głosowa") · \(call.status)")
                    .font(.subheadline).foregroundStyle(Theme.soft.opacity(0.8)).multilineTextAlignment(.center).shadow(radius: 4)
                Spacer()
                controls
            }
            .padding(24)
        }
        .onChange(of: call.ended) { _, ended in
            if ended { DispatchQueue.main.asyncAfter(deadline: .now() + 1.2) { onClose() } }
        }
        .onAppear {
            UIApplication.shared.isIdleTimerDisabled = true
            if !call.route.incoming { call.startOutgoing() }
        }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
    }

    @ViewBuilder private var controls: some View {
        if call.ended {
            EmptyView()
        } else if call.route.incoming && !call.accepted {
            HStack(spacing: 60) {
                roundButton("phone.down.fill", "Odrzuć", Theme.error) { call.decline() }
                roundButton(call.route.video ? "video.fill" : "phone.fill", "Odbierz", Theme.lime) { call.accept() }
            }
        } else {
            HStack(spacing: 22) {
                toggleButton(call.muted ? "mic.slash.fill" : "mic.fill", call.muted ? "Wyciszony" : "Mikrofon", call.muted) { call.toggleMute() }
                if call.route.video {
                    toggleButton(call.cameraOn ? "video.fill" : "video.slash.fill", "Kamera", !call.cameraOn) { call.toggleCamera() }
                }
                toggleButton("speaker.wave.2.fill", "Głośnik", call.speaker) { call.toggleSpeaker() }
                roundButton("phone.down.fill", "Rozłącz", Theme.error) { call.hangup() }
            }
        }
    }
}

private func roundButton(_ icon: String, _ label: String, _ color: Color, action: @escaping () -> Void) -> some View {
    Button(action: action) {
        VStack(spacing: 6) {
            Image(systemName: icon).font(.title2).foregroundStyle(color == Theme.lime ? Theme.ink : .white)
                .frame(width: 68, height: 68).background(color, in: Circle())
            Text(label).font(.caption).foregroundStyle(Theme.soft)
        }
    }
    .accessibilityLabel(label)
}

private func toggleButton(_ icon: String, _ label: String, _ active: Bool, action: @escaping () -> Void) -> some View {
    Button(action: action) {
        VStack(spacing: 6) {
            Image(systemName: icon).font(.title3).foregroundStyle(active ? Theme.ink : Theme.soft)
                .frame(width: 56, height: 56).background(active ? Theme.soft : Theme.panel2, in: Circle())
            Text(label).font(.caption2).foregroundStyle(Theme.soft)
        }
    }
    .accessibilityLabel(label)
}

// MARK: - Rozmowa grupowa

struct GroupCallRoute: Identifiable, Equatable {
    let chatId: String
    let title: String
    let members: [String]
    let video: Bool
    var id: String { chatId }
}

struct GroupPeer: Identifiable {
    let id: String   // sesja zdalna
    let uid: String
    let name: String
    let video: RTCVideoTrack?
    let state: String
}

final class GroupCallSession: NSObject, ObservableObject, Identifiable {
    let route: GroupCallRoute
    @Published var peers: [GroupPeer] = []
    @Published var status = "Dołączanie…"
    @Published var localVideo: RTCVideoTrack?
    @Published var muted = false
    @Published var cameraOn: Bool
    @Published var speaker = true
    @Published var left = false

    fileprivate final class PeerState: NSObject, RTCPeerConnectionDelegate {
        let uid: String, name: String, remoteSession: String, linkId: String, iAmOfferer: Bool
        var pc: RTCPeerConnection!
        var video: RTCVideoTrack?
        var state = "Łączenie…"
        var remoteSet = false
        var answerApplied = false
        var pending: [RTCIceCandidate] = []
        var listeners: [ListenerRegistration] = []
        weak var owner: GroupCallSession?
        init(uid: String, name: String, remoteSession: String, linkId: String, iAmOfferer: Bool) {
            self.uid = uid; self.name = name; self.remoteSession = remoteSession; self.linkId = linkId; self.iAmOfferer = iAmOfferer
        }
        func peerConnection(_ peerConnection: RTCPeerConnection, didChange stateChanged: RTCSignalingState) {}
        func peerConnection(_ peerConnection: RTCPeerConnection, didAdd stream: RTCMediaStream) {}
        func peerConnection(_ peerConnection: RTCPeerConnection, didRemove stream: RTCMediaStream) {}
        func peerConnectionShouldNegotiate(_ peerConnection: RTCPeerConnection) {}
        func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceGatheringState) {}
        func peerConnection(_ peerConnection: RTCPeerConnection, didRemove candidates: [RTCIceCandidate]) {}
        func peerConnection(_ peerConnection: RTCPeerConnection, didOpen dataChannel: RTCDataChannel) {}
        func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceConnectionState) {
            DispatchQueue.main.async {
                switch newState {
                case .connected, .completed: self.state = "Połączono"
                case .disconnected: self.state = "Słaby sygnał…"
                case .failed: self.state = "Brak połączenia"
                default: break
                }
                self.owner?.publish()
            }
        }
        func peerConnection(_ peerConnection: RTCPeerConnection, didGenerate candidate: RTCIceCandidate) {
            let data: [String: Any] = ["sdpMid": candidate.sdpMid ?? "", "sdpMLineIndex": candidate.sdpMLineIndex, "candidate": candidate.sdp]
            DispatchQueue.main.async { self.owner?.sendCandidate(data, peer: self) }
        }
        func peerConnection(_ peerConnection: RTCPeerConnection, didAdd rtpReceiver: RTCRtpReceiver, streams mediaStreams: [RTCMediaStream]) {
            guard let track = rtpReceiver.track as? RTCVideoTrack else { return }
            DispatchQueue.main.async { self.video = track; self.owner?.publish() }
        }
    }

    private let db: Firestore
    private let me: String
    private let myName: String
    private let session = String(UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased().prefix(20))
    private var states: [String: PeerState] = [:]
    private var audioTrack: RTCAudioTrack?
    private var capturer: RTCCameraVideoCapturer?
    private var callListener: ListenerRegistration?
    private var incomingListener: ListenerRegistration?
    private var heartbeat: Timer?
    private var closed = false
    private var callRef: DocumentReference { db.collection("groupCalls").document(route.chatId) }
    private var links: CollectionReference { callRef.collection("links") }

    init(route: GroupCallRoute, db: Firestore, me: String, myName: String) {
        self.route = route; self.db = db; self.me = me; self.myName = String(myName.prefix(32))
        cameraOn = route.video
        super.init()
    }

    func join() {
        AVCaptureDevice.requestAccess(for: .audio) { mic in
            DispatchQueue.main.async {
                guard mic else { self.status = "Zezwól na mikrofon w Ustawieniach iPhone'a, aby dołączyć."; return }
                if self.route.video { AVCaptureDevice.requestAccess(for: .video) { _ in DispatchQueue.main.async { self.start() } } } else { self.start() }
            }
        }
    }

    private func start() {
        RTC.configureAudio(speaker: speaker)
        audioTrack = RTC.factory.audioTrack(with: RTC.factory.audioSource(with: RTC.constraints), trackId: "audio-\(session)")
        if route.video {
            let source = RTC.factory.videoSource()
            capturer = RTC.startCamera(source: source, width: 480, fps: 20)
            localVideo = RTC.factory.videoTrack(with: source, trackId: "video-\(session)")
        }
        let mine: [String: Any] = ["session": session, "name": myName, "seen": nowMs()]
        let me = me, myName = myName, route = route, ref = callRef
        db.runTransaction({ tx, errorPointer -> Any? in
            let snap = try? tx.getDocument(ref)
            let now = nowMs()
            let participants = snap?.get("participants") as? [String: Any] ?? [:]
            let active = participants.filter { uid, value in
                guard uid != me, let seen = ((value as? [String: Any])?["seen"] as? NSNumber)?.int64Value else { return false }
                return now - seen < groupCallStaleMs
            }
            if active.count >= groupCallMax {
                errorPointer?.pointee = NSError(domain: "rozmowy", code: 1, userInfo: [NSLocalizedDescriptionKey: "full"])
                return nil
            }
            if snap?.exists != true || active.isEmpty {
                tx.setData(["chatId": route.chatId, "title": String(route.title.prefix(40)), "members": route.members, "video": route.video,
                            "status": "active", "startedBy": me, "startedByName": myName, "startedAt": now,
                            "participants": [me: mine], "updatedAt": FieldValue.serverTimestamp()], forDocument: ref)
            } else {
                tx.updateData(["participants.\(me)": mine, "updatedAt": FieldValue.serverTimestamp()], forDocument: ref)
            }
            return nil
        }) { [weak self] _, error in
            guard let self, !self.closed else { return }
            if let error {
                self.status = error.localizedDescription == "full" ? "Rozmowa jest pełna (maks. \(groupCallMax) osób)." : "Nie udało się dołączyć: \(error.localizedDescription)"
                return
            }
            self.status = "Połączono z rozmową"
            self.heartbeat = Timer.scheduledTimer(withTimeInterval: heartbeatSeconds, repeats: true) { [weak self] _ in
                guard let self, !self.closed else { return }
                self.callRef.updateData(["participants.\(self.me).seen": nowMs(), "updatedAt": FieldValue.serverTimestamp()])
            }
            self.listenForParticipants()
            self.listenForIncomingLinks()
        }
    }

    private func listenForParticipants() {
        callListener = callRef.addSnapshotListener { [weak self] snap, _ in
            guard let self, !self.closed, let snap else { return }
            let now = nowMs()
            let participants = (snap.get("participants") as? [String: Any] ?? [:]).compactMap { uid, value -> (String, String, String)? in
                guard let data = value as? [String: Any], let remote = data["session"] as? String else { return nil }
                let seen = (data["seen"] as? NSNumber)?.int64Value ?? 0
                if uid == self.me || now - seen > groupCallStaleMs { return nil }
                return (uid, remote, data["name"] as? String ?? "Uczestnik")
            }
            let active = Set(participants.map(\.1))
            for key in self.states.keys where !active.contains(key) { self.removePeer(key) }
            for (uid, remote, name) in participants where self.session < remote && self.states[remote] == nil {
                self.createOffer(uid: uid, name: name, remoteSession: remote)
            }
            self.publish()
        }
    }

    private func listenForIncomingLinks() {
        incomingListener = links.whereField("toUid", isEqualTo: me).whereField("toSession", isEqualTo: session).addSnapshotListener { [weak self] snap, _ in
            guard let self, !self.closed, let snap else { return }
            for doc in snap.documents {
                guard let fromSession = doc.get("fromSession") as? String, self.states[fromSession] == nil,
                      let fromUid = doc.get("fromUid") as? String,
                      let offer = RTC.sdp(from: doc.get("offer") as? [String: Any], fallback: .offer),
                      let peer = self.newPeer(uid: fromUid, name: doc.get("fromName") as? String ?? "Uczestnik", remoteSession: fromSession, linkId: doc.documentID, iAmOfferer: false)
                else { continue }
                peer.pc.setRemoteDescription(offer) { [weak self] error in
                    DispatchQueue.main.async {
                        guard let self, error == nil else { return }
                        self.markRemoteSet(peer)
                        peer.pc.answer(for: RTC.constraints) { sdp, _ in
                            guard let sdp else { return }
                            peer.pc.setLocalDescription(sdp) { error in
                                DispatchQueue.main.async {
                                    if error == nil { self.links.document(doc.documentID).updateData(["answer": RTC.sdpMap(sdp)]) }
                                }
                            }
                        }
                    }
                }
                self.listenRemoteCandidates(peer, side: "fromCandidates")
            }
        }
    }

    private func createOffer(uid: String, name: String, remoteSession: String) {
        let linkId = "\(session)_\(remoteSession)"
        guard let peer = newPeer(uid: uid, name: name, remoteSession: remoteSession, linkId: linkId, iAmOfferer: true) else { return }
        peer.pc.offer(for: RTC.constraints) { [weak self] sdp, _ in
            guard let self, let sdp else { return }
            peer.pc.setLocalDescription(sdp) { error in
                DispatchQueue.main.async {
                    guard error == nil, !self.closed else { return }
                    self.links.document(linkId).setData([
                        "fromUid": self.me, "fromName": self.myName, "fromSession": self.session,
                        "toUid": uid, "toSession": remoteSession, "offer": RTC.sdpMap(sdp), "createdAt": FieldValue.serverTimestamp()
                    ]) { error in
                        guard error == nil else { return }
                        peer.listeners.append(self.links.document(linkId).addSnapshotListener { [weak self] link, _ in
                            guard let self, !self.closed, !peer.answerApplied,
                                  let answer = RTC.sdp(from: link?.get("answer") as? [String: Any], fallback: .answer) else { return }
                            peer.answerApplied = true
                            peer.pc.setRemoteDescription(answer) { error in
                                DispatchQueue.main.async { if error == nil { self.markRemoteSet(peer) } }
                            }
                        })
                        self.listenRemoteCandidates(peer, side: "toCandidates")
                    }
                }
            }
        }
    }

    private func newPeer(uid: String, name: String, remoteSession: String, linkId: String, iAmOfferer: Bool) -> PeerState? {
        let state = PeerState(uid: uid, name: name, remoteSession: remoteSession, linkId: linkId, iAmOfferer: iAmOfferer)
        state.owner = self
        guard let pc = RTC.factory.peerConnection(with: RTC.configuration(), constraints: RTC.constraints, delegate: state) else {
            status = "Nie udało się uruchomić WebRTC."; return nil
        }
        state.pc = pc
        if let audioTrack { pc.add(audioTrack, streamIds: ["s-\(session)"]) }
        if let localVideo { pc.add(localVideo, streamIds: ["s-\(session)"]) }
        states[remoteSession] = state
        publish()
        return state
    }

    fileprivate func sendCandidate(_ data: [String: Any], peer: PeerState) {
        guard !closed else { return }
        var payload = data
        payload["uid"] = me
        links.document(peer.linkId).collection(peer.iAmOfferer ? "fromCandidates" : "toCandidates").addDocument(data: payload)
    }

    private func markRemoteSet(_ peer: PeerState) {
        peer.remoteSet = true
        peer.pending.forEach { peer.pc.add($0) { _ in } }
        peer.pending.removeAll()
    }

    private func listenRemoteCandidates(_ peer: PeerState, side: String) {
        peer.listeners.append(links.document(peer.linkId).collection(side).addSnapshotListener { snap, _ in
            for change in snap?.documentChanges ?? [] where change.type == .added {
                guard let candidate = RTC.candidate(from: change.document.data()) else { continue }
                if peer.remoteSet { peer.pc.add(candidate) { _ in } } else { peer.pending.append(candidate) }
            }
        })
    }

    private func removePeer(_ remoteSession: String) {
        guard let peer = states.removeValue(forKey: remoteSession) else { return }
        peer.listeners.forEach { $0.remove() }
        peer.pc.close()
    }

    fileprivate func publish() {
        peers = states.values.map { GroupPeer(id: $0.remoteSession, uid: $0.uid, name: $0.name, video: $0.video, state: $0.state) }
            .sorted { $0.name < $1.name }
    }

    func toggleMute() { muted.toggle(); audioTrack?.isEnabled = !muted }
    func toggleCamera() { cameraOn.toggle(); localVideo?.isEnabled = cameraOn }
    func toggleSpeaker() { speaker.toggle(); RTC.configureAudio(speaker: speaker) }

    func leave() {
        guard !closed else { return }
        closed = true
        heartbeat?.invalidate()
        callRef.updateData(["participants.\(me)": FieldValue.delete(), "updatedAt": FieldValue.serverTimestamp()])
        callListener?.remove(); incomingListener?.remove()
        states.keys.forEach { removePeer($0) }
        capturer?.stopCapture()
        localVideo = nil
        RTC.releaseAudio()
        left = true
    }
}

/// Aktywni uczestnicy rozmowy grupowej (poza mną).
func activeGroupCallParticipants(_ data: [String: Any]?, except uid: String) -> [String] {
    let now = nowMs()
    return (data?["participants"] as? [String: Any] ?? [:]).compactMap { key, value in
        guard key != uid, let info = value as? [String: Any] else { return nil }
        let seen = (info["seen"] as? NSNumber)?.int64Value ?? 0
        return now - seen < groupCallStaleMs ? (info["name"] as? String ?? "Uczestnik") : nil
    }
}

struct GroupCallScreen: View {
    @ObservedObject var call: GroupCallSession
    let onClose: () -> Void

    var body: some View {
        VStack(spacing: 12) {
            VStack(spacing: 2) {
                Text(call.route.title).font(.title3.bold()).foregroundStyle(Theme.soft)
                Text("\(call.route.video ? "Wideo" : "Głosowa") · \(call.peers.count + 1) os. · \(call.status)")
                    .font(.caption).foregroundStyle(Theme.muted).lineLimit(1)
            }
            .padding(.top, 8)
            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 10) {
                tile(name: "Ty", track: call.cameraOn ? call.localVideo : nil, state: call.muted ? "Wyciszony" : "", mirror: true)
                ForEach(call.peers) { peer in tile(name: peer.name, track: peer.video, state: peer.state, mirror: false) }
            }
            .padding(.horizontal, 12)
            Spacer()
            if call.peers.isEmpty {
                Text("Czekamy, aż ktoś z grupy dołączy…").font(.footnote).foregroundStyle(Theme.muted)
            }
            HStack(spacing: 22) {
                toggleButton(call.muted ? "mic.slash.fill" : "mic.fill", call.muted ? "Wyciszony" : "Mikrofon", call.muted) { call.toggleMute() }
                if call.route.video {
                    toggleButton(call.cameraOn ? "video.fill" : "video.slash.fill", "Kamera", !call.cameraOn) { call.toggleCamera() }
                }
                toggleButton("speaker.wave.2.fill", "Głośnik", call.speaker) { call.toggleSpeaker() }
                roundButton("phone.down.fill", "Wyjdź", Theme.error) { call.leave() }
            }
            .padding(.bottom, 20)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Theme.ink.ignoresSafeArea())
        .onAppear { UIApplication.shared.isIdleTimerDisabled = true; call.join() }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false; call.leave() }
        .onChange(of: call.left) { _, left in if left { onClose() } }
    }

    private func tile(name: String, track: RTCVideoTrack?, state: String, mirror: Bool) -> some View {
        ZStack(alignment: .bottomLeading) {
            RoundedRectangle(cornerRadius: 16).fill(Theme.panel)
            if let track { VideoTrackView(track: track, mirror: mirror).clipShape(RoundedRectangle(cornerRadius: 16)) }
            else { Avatar(label: initials(name), size: 64).frame(maxWidth: .infinity, maxHeight: .infinity) }
            VStack(alignment: .leading, spacing: 0) {
                Text(name).font(.caption.bold()).foregroundStyle(Theme.soft)
                if !state.isEmpty { Text(state).font(.caption2).foregroundStyle(Theme.muted) }
            }
            .padding(8)
        }
        .frame(height: 190)
    }
}

// MARK: - Centrum rozmów: połączenia przychodzące i zaproszenia do rozmów grupowych

final class CallCenter: ObservableObject {
    static let shared = CallCenter()
    @Published var call: OneToOneCall?
    @Published var groupCall: GroupCallSession?
    @Published var invite: (route: GroupCallRoute, text: String)?
    /// Dziecko: czy rodzic pozwolił na rozmowy.
    @Published var callsAllowed = true
    /// Znajomi (dziecko widzi zaproszenia tylko od nich).
    var contacts = Set<String>()
    private var listeners: [ListenerRegistration] = []
    private var dismissedInvites: [String: Int64] = [:]
    private var uid = ""

    func start(db: Firestore, uid: String, name: @escaping () -> String, isKid: Bool, kidAllows: @escaping (String) -> Bool) {
        guard self.uid != uid else { return }
        stop()
        self.uid = uid
        listeners.append(db.collection("calls").whereField("calleeUid", isEqualTo: uid).addSnapshotListener { [weak self] snap, _ in
            guard let self, self.call == nil, self.groupCall == nil else { return }
            guard let doc = snap?.documents.first(where: { $0.get("status") as? String == "ringing" }),
                  let caller = doc.get("callerUid") as? String else { return }
            // Pomijamy stare, nigdy nie zakończone połączenia (starsze niż 2 minuty).
            let created = (doc.get("createdAt") as? NSNumber)?.int64Value ?? nowMs()
            guard nowMs() - created < 120_000 else { return }
            let route = CallRoute(id: doc.documentID, peerUid: caller, peerName: doc.get("callerName") as? String ?? "Nieznany rozmówca",
                                  incoming: true, video: doc.get("callType") as? String == "video")
            self.call = OneToOneCall(route: route, db: db, me: uid, myName: name())
        })
        listeners.append(db.collection("groupCalls").whereField("members", arrayContains: uid).addSnapshotListener { [weak self] snap, _ in
            guard let self, let snap, self.call == nil, self.groupCall == nil else { return }
            for doc in snap.documents {
                let data = doc.data()
                let inCall = activeGroupCallParticipants(data, except: uid)
                let mine = (data["participants"] as? [String: Any])?[uid] != nil
                let startedAt = (data["startedAt"] as? NSNumber)?.int64Value ?? 0
                if inCall.isEmpty || mine || self.dismissedInvites[doc.documentID] == startedAt { continue }
                if isKid && !kidAllows(data["startedBy"] as? String ?? "") { continue }
                let route = GroupCallRoute(chatId: doc.documentID, title: data["title"] as? String ?? "Grupa",
                                           members: data["members"] as? [String] ?? [], video: data["video"] as? Bool == true)
                self.invite = (route, "\(data["startedByName"] as? String ?? inCall[0]) · w rozmowie: \(inCall.joined(separator: ", "))")
                self.dismissedInvites[doc.documentID] = startedAt
            }
        })
    }

    func stop() {
        listeners.forEach { $0.remove() }
        listeners = []
        uid = ""
    }
}
