package pl.rozmowy.app

import android.content.Context
import android.media.AudioManager
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration

/** P2P audio/video call; Firestore is used only to exchange SDP and ICE candidates. */
class WebRtcCall(
    context: Context,
    private val db: FirebaseFirestore,
    private val route: CallRoute,
    private val currentUser: com.google.firebase.auth.FirebaseUser,
    private val onState: (String) -> Unit,
    private val onRemoteVideo: (VideoTrack?) -> Unit
) {
    private val appContext = context.applicationContext
    val egl = EglBase.create()
    private val factory: PeerConnectionFactory
    private var peer: PeerConnection? = null
    private var callRef: DocumentReference = db.collection("calls").document(route.id)
    private var candidateListener: ListenerRegistration? = null
    private var callListener: ListenerRegistration? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var capturer: CameraVideoCapturer? = null
    private var textureHelper: SurfaceTextureHelper? = null
    private var cameraEnabled = route.video
    private var speakerEnabled = route.video
    private var closed = false
    private val candidateSide = if (route.incoming) "calleeCandidates" else "callerCandidates"
    private val remoteCandidateSide = if (route.incoming) "callerCandidates" else "calleeCandidates"

    init {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(appContext).createInitializationOptions()
        )
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
    }

    fun localVideoTrack(): VideoTrack? = videoTrack

    fun startOutgoing() {
        val now = System.currentTimeMillis()
        callRef.set(mapOf(
            "callerUid" to currentUser.uid,
            "calleeUid" to route.peerUid,
            "callerName" to (currentUser.displayName ?: currentUser.email ?: "Użytkownik"),
            "calleeName" to route.peerName,
            "callType" to if (route.video) "video" else "audio",
            "status" to "ringing",
            "createdAt" to now
        )).addOnSuccessListener {
            preparePeer()
            callListener = callRef.addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null || closed) return@addSnapshotListener
                when (snapshot.getString("status")) {
                    "accepted" -> onState("Połączono")
                    "ended", "declined" -> onState("Rozmowa zakończona")
                }
                val answer = snapshot.get("answer") as? Map<*, *>
                if (answer != null && peer?.remoteDescription == null) {
                    val sdp = answer["sdp"] as? String ?: return@addSnapshotListener
                    val type = SessionDescription.Type.fromCanonicalForm(answer["type"] as? String ?: "answer")
                    peer?.setRemoteDescription(observer(onSuccess = {
                        listenForRemoteCandidates()
                        onState("Łączenie…")
                    }), SessionDescription(type, sdp))
                }
            }
            peer?.createOffer(observer(onCreate = { description ->
                peer?.setLocalDescription(observer(onSuccess = {
                    callRef.update("offer", description.toMap())
                    onState("Dzwonienie…")
                }), description)
            }), MediaConstraints())
        }.addOnFailureListener { onState("Nie udało się rozpocząć połączenia: ${it.localizedMessage ?: "błąd Firebase"}") }
    }

    fun acceptIncoming() {
        callRef.get().addOnSuccessListener { snapshot ->
            val offer = snapshot.get("offer") as? Map<*, *>
            val sdp = offer?.get("sdp") as? String
            if (sdp.isNullOrBlank()) {
                onState("Nie znaleziono sygnału połączenia. Spróbuj ponownie.")
                return@addOnSuccessListener
            }
            callListener?.remove()
            callListener = callRef.addSnapshotListener { current, error ->
                if (error == null && current?.getString("status") in listOf("ended", "declined")) {
                    onState("Rozmowa zakończona przez rozmówcę")
                }
            }
            preparePeer()
            val type = SessionDescription.Type.fromCanonicalForm(offer["type"] as? String ?: "offer")
            peer?.setRemoteDescription(observer(onSuccess = {
                listenForRemoteCandidates()
                peer?.createAnswer(observer(onCreate = { answer ->
                    peer?.setLocalDescription(observer(onSuccess = {
                        callRef.update(mapOf("answer" to answer.toMap(), "status" to "accepted"))
                        onState("Łączenie…")
                    }), answer)
                }), MediaConstraints())
            }), SessionDescription(type, sdp))
        }.addOnFailureListener { onState("Nie udało się odebrać: ${it.localizedMessage ?: "błąd Firebase"}") }
    }

    fun decline() {
        callRef.update("status", "declined")
        close()
    }

    fun toggleSpeaker(): Boolean {
        speakerEnabled = !speakerEnabled
        (appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager).apply {
            mode = AudioManager.MODE_IN_COMMUNICATION
            isSpeakerphoneOn = speakerEnabled
        }
        return speakerEnabled
    }

    fun toggleCamera(): Boolean {
        cameraEnabled = !cameraEnabled
        videoTrack?.setEnabled(cameraEnabled)
        return cameraEnabled
    }

    fun setMuted(muted: Boolean) {
        audioTrack?.setEnabled(!muted)
    }

    fun hangup() {
        callRef.update(mapOf("status" to "ended", "endedAt" to System.currentTimeMillis()))
        close()
    }

    private fun preparePeer() {
        if (peer != null) return
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        audioManager.isSpeakerphoneOn = speakerEnabled
        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
        )
        val config = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        peer = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED -> onState("Połączono")
                    PeerConnection.IceConnectionState.DISCONNECTED -> onState("Ponowne łączenie…")
                    PeerConnection.IceConnectionState.FAILED -> onState("Nie udało się połączyć. Sieć może wymagać serwera pośredniczącego.")
                    else -> Unit
                }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
            override fun onIceCandidate(candidate: IceCandidate) {
                callRef.collection(candidateSide).add(candidate.toMap())
            }
            override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) = Unit
            override fun onAddStream(stream: org.webrtc.MediaStream) {
                stream.videoTracks.firstOrNull()?.let(onRemoteVideo)
            }
            override fun onRemoveStream(stream: org.webrtc.MediaStream) = Unit
            override fun onDataChannel(channel: org.webrtc.DataChannel) = Unit
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<out org.webrtc.MediaStream>) {
                (receiver.track() as? VideoTrack)?.let(onRemoteVideo)
            }
        })
        if (peer == null) {
            onState("Nie udało się uruchomić połączenia WebRTC.")
            return
        }
        audioSource = factory.createAudioSource(MediaConstraints())
        audioTrack = factory.createAudioTrack("audio-${route.id}", audioSource)
        peer?.addTrack(audioTrack)
        if (route.video) startCamera()
        onState(if (route.incoming) "Połączenie przychodzące" else "Przygotowuję połączenie…")
    }

    private fun startCamera() {
        val enumerator = Camera2Enumerator(appContext)
        val deviceName = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
            ?: enumerator.deviceNames.firstOrNull()
        if (deviceName == null) {
            onState("Brak dostępnej kamery. Możesz kontynuować rozmowę głosową.")
            return
        }
        capturer = enumerator.createCapturer(deviceName, null)
        val source = factory.createVideoSource(false)
        videoSource = source
        textureHelper = SurfaceTextureHelper.create("RozmowyCamera", egl.eglBaseContext)
        capturer?.initialize(textureHelper, appContext, source.capturerObserver)
        runCatching { capturer?.startCapture(640, 480, 24) }
        videoTrack = factory.createVideoTrack("video-${route.id}", source)
        peer?.addTrack(videoTrack)
    }

    private fun listenForRemoteCandidates() {
        candidateListener?.remove()
        candidateListener = callRef.collection(remoteCandidateSide).addSnapshotListener { snapshot, _ ->
            snapshot?.documents?.forEach { document ->
                val candidate = document.getString("candidate") ?: return@forEach
                val mid = document.getString("sdpMid")
                val line = (document.getLong("sdpMLineIndex") ?: 0L).toInt()
                peer?.addIceCandidate(IceCandidate(mid, line, candidate))
            }
        }
    }

    private fun observer(onCreate: (SessionDescription) -> Unit = {}, onSuccess: () -> Unit = {}): SdpObserver = object : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = onCreate(description)
        override fun onSetSuccess() = onSuccess()
        override fun onCreateFailure(error: String) { onState("Nie udało się przygotować rozmowy: $error") }
        override fun onSetFailure(error: String) { onState("Błąd połączenia: $error") }
    }

    private fun SessionDescription.toMap() = mapOf("type" to type.canonicalForm(), "sdp" to description)
    private fun IceCandidate.toMap() = mapOf("sdpMid" to sdpMid, "sdpMLineIndex" to sdpMLineIndex, "candidate" to sdp)

    private fun close() {
        if (closed) return
        closed = true
        candidateListener?.remove()
        callListener?.remove()
        runCatching { capturer?.stopCapture() }
        capturer?.dispose()
        textureHelper?.dispose()
        videoTrack?.dispose()
        videoSource?.dispose()
        audioTrack?.dispose()
        audioSource?.dispose()
        peer?.close()
        peer?.dispose()
        factory.dispose()
        egl.release()
        (appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager).apply {
            isSpeakerphoneOn = false
            mode = AudioManager.MODE_NORMAL
        }
        onRemoteVideo(null)
    }
}
