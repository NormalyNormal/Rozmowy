package pl.rozmowy.app

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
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
import java.util.UUID

const val GROUP_CALL_MAX = 6
private const val HEARTBEAT_MS = 15_000L
const val GROUP_CALL_STALE_MS = 45_000L

data class GroupCallPeer(val uid: String, val name: String, val video: VideoTrack?, val state: String)

/**
 * Rozmowa grupowa w topologii „każdy z każdym” (mesh) – do 6 osób.
 * Dokument groupCalls/{chatId} trzyma listę uczestników: { uid: {session, name, seen} }.
 * Dla każdej pary sesji powstaje dokument links/{sesjaA_sesjaB}; ofertę wysyła sesja o mniejszym id.
 */
class GroupCall(
    context: Context,
    private val db: FirebaseFirestore,
    private val chatId: String,
    private val title: String,
    private val members: List<ChatUser>,
    private val me: FirebaseUser,
    private val myName: String,
    val video: Boolean,
    private val onPeers: (List<GroupCallPeer>) -> Unit,
    private val onStatus: (String) -> Unit
) {
    private val appContext = context.applicationContext
    val egl: EglBase = EglBase.create()
    private val factory: PeerConnectionFactory
    private val session = UUID.randomUUID().toString().replace("-", "").take(20)
    private val callRef: DocumentReference = db.collection("groupCalls").document(chatId)
    private val links = callRef.collection("links")
    private val handler = Handler(Looper.getMainLooper())

    private class PeerState(val uid: String, val name: String, val remoteSession: String, val linkId: String, val iAmOfferer: Boolean, val pc: PeerConnection) {
        var video: VideoTrack? = null
        var state: String = "Łączenie…"
        var remoteSet = false
        var answerApplied = false
        val pendingCandidates = mutableListOf<IceCandidate>()
        val listeners = mutableListOf<ListenerRegistration>()
    }

    private val peers = mutableMapOf<String, PeerState>() // klucz: sesja zdalna
    private var callListener: ListenerRegistration? = null
    private var incomingListener: ListenerRegistration? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var videoSource: VideoSource? = null
    var localVideo: VideoTrack? = null
        private set
    private var capturer: CameraVideoCapturer? = null
    private var textureHelper: SurfaceTextureHelper? = null
    private var closed = false
    private var speaker = true

    private val heartbeat = object : Runnable {
        override fun run() {
            if (closed) return
            callRef.update("participants.${me.uid}.seen", System.currentTimeMillis(), "updatedAt", FieldValue.serverTimestamp())
            handler.postDelayed(this, HEARTBEAT_MS)
        }
    }

    init {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(appContext).createInitializationOptions())
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
    }

    fun join() {
        onStatus("Dołączanie…")
        audioSource = factory.createAudioSource(MediaConstraints())
        audioTrack = factory.createAudioTrack("audio-$session", audioSource)
        if (video) startCamera()
        (appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager).apply {
            mode = AudioManager.MODE_IN_COMMUNICATION
            isSpeakerphoneOn = speaker
        }
        val memberIds = members.map { it.uid }
        db.runTransaction { tx ->
            val snapshot = tx.get(callRef)
            val now = System.currentTimeMillis()
            val active = (snapshot.get("participants") as? Map<*, *>).orEmpty().filter { (uid, value) ->
                uid != me.uid && ((value as? Map<*, *>)?.get("seen") as? Number)?.toLong()?.let { now - it < GROUP_CALL_STALE_MS } == true
            }
            if (active.size >= GROUP_CALL_MAX) throw IllegalStateException("full")
            val mine = mapOf("session" to session, "name" to myName.take(32), "seen" to now)
            if (!snapshot.exists() || active.isEmpty()) {
                tx.set(callRef, mapOf(
                    "chatId" to chatId, "title" to title.take(40), "members" to memberIds, "video" to video,
                    "status" to "active", "startedBy" to me.uid, "startedByName" to myName.take(32),
                    "startedAt" to now, "participants" to mapOf(me.uid to mine), "updatedAt" to FieldValue.serverTimestamp()
                ))
            } else {
                tx.update(callRef, mapOf("participants.${me.uid}" to mine, "updatedAt" to FieldValue.serverTimestamp()))
            }
            null
        }.addOnSuccessListener {
            if (closed) return@addOnSuccessListener
            onStatus("Połączono z rozmową")
            handler.postDelayed(heartbeat, HEARTBEAT_MS)
            listenForParticipants()
            listenForIncomingLinks()
        }.addOnFailureListener { error ->
            onStatus(if (error.message == "full" || error.cause?.message == "full") "Rozmowa jest pełna (maks. $GROUP_CALL_MAX osób)." else "Nie udało się dołączyć: ${error.localizedMessage ?: "błąd sieci"}")
        }
    }

    private fun listenForParticipants() {
        callListener = callRef.addSnapshotListener { snapshot, _ ->
            if (closed || snapshot == null) return@addSnapshotListener
            val now = System.currentTimeMillis()
            val participants = (snapshot.get("participants") as? Map<*, *>).orEmpty().mapNotNull { (uid, value) ->
                val data = value as? Map<*, *> ?: return@mapNotNull null
                val remoteSession = data["session"] as? String ?: return@mapNotNull null
                val seen = (data["seen"] as? Number)?.toLong() ?: 0L
                if (uid !is String || uid == me.uid || now - seen > GROUP_CALL_STALE_MS) null
                else Triple(uid, remoteSession, data["name"] as? String ?: "Uczestnik")
            }
            val activeSessions = participants.map { it.second }.toSet()
            // Usuń osoby, które wyszły albo zmieniły sesję.
            peers.keys.filter { it !in activeSessions }.forEach { removePeer(it) }
            // Z każdą nową sesją o większym identyfikatorze to my inicjujemy połączenie.
            participants.forEach { (uid, remoteSession, name) ->
                if (session < remoteSession && remoteSession !in peers) createOffer(uid, name, remoteSession)
            }
            publishPeers()
        }
    }

    private fun listenForIncomingLinks() {
        incomingListener = links.whereEqualTo("toUid", me.uid).whereEqualTo("toSession", session)
            .addSnapshotListener { snapshot, _ ->
                if (closed || snapshot == null) return@addSnapshotListener
                snapshot.documents.forEach { doc ->
                    val fromSession = doc.getString("fromSession") ?: return@forEach
                    if (fromSession in peers) return@forEach
                    val offer = doc.get("offer") as? Map<*, *> ?: return@forEach
                    val sdp = offer["sdp"] as? String ?: return@forEach
                    val fromUid = doc.getString("fromUid") ?: return@forEach
                    val peer = newPeer(fromUid, doc.getString("fromName") ?: "Uczestnik", fromSession, doc.id, iAmOfferer = false) ?: return@forEach
                    peer.pc.setRemoteDescription(sdpObserver(onSuccess = {
                        markRemoteSet(peer)
                        peer.pc.createAnswer(sdpObserver(onCreate = { answer ->
                            peer.pc.setLocalDescription(sdpObserver(onSuccess = {
                                links.document(doc.id).update("answer", mapOf("type" to answer.type.canonicalForm(), "sdp" to answer.description))
                            }), answer)
                        }), MediaConstraints())
                    }), SessionDescription(SessionDescription.Type.OFFER, sdp))
                    listenRemoteCandidates(peer, "fromCandidates")
                }
            }
    }

    private fun createOffer(uid: String, name: String, remoteSession: String) {
        val linkId = "${session}_$remoteSession"
        val peer = newPeer(uid, name, remoteSession, linkId, iAmOfferer = true) ?: return
        peer.pc.createOffer(sdpObserver(onCreate = { offer ->
            peer.pc.setLocalDescription(sdpObserver(onSuccess = {
                links.document(linkId).set(mapOf(
                    "fromUid" to me.uid, "fromName" to myName.take(32), "fromSession" to session,
                    "toUid" to uid, "toSession" to remoteSession,
                    "offer" to mapOf("type" to offer.type.canonicalForm(), "sdp" to offer.description),
                    "createdAt" to FieldValue.serverTimestamp()
                )).addOnSuccessListener {
                    peer.listeners += links.document(linkId).addSnapshotListener { link, _ ->
                        val answer = link?.get("answer") as? Map<*, *> ?: return@addSnapshotListener
                        if (peer.answerApplied || closed) return@addSnapshotListener
                        val sdp = answer["sdp"] as? String ?: return@addSnapshotListener
                        peer.answerApplied = true
                        peer.pc.setRemoteDescription(sdpObserver(onSuccess = { markRemoteSet(peer) }), SessionDescription(SessionDescription.Type.ANSWER, sdp))
                    }
                    listenRemoteCandidates(peer, "toCandidates")
                }
            }), offer)
        }), MediaConstraints())
    }

    private fun newPeer(uid: String, name: String, remoteSession: String, linkId: String, iAmOfferer: Boolean): PeerState? {
        val config = PeerConnection.RTCConfiguration(listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
        )).apply { sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN }
        var state: PeerState? = null
        val ownSide = if (iAmOfferer) "fromCandidates" else "toCandidates"
        val pc = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(s: PeerConnection.SignalingState) = Unit
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) {
                handler.post {
                    val peer = state ?: return@post
                    peer.state = when (s) {
                        PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED -> "Połączono"
                        PeerConnection.IceConnectionState.DISCONNECTED -> "Słaby sygnał…"
                        PeerConnection.IceConnectionState.FAILED -> "Brak połączenia"
                        else -> peer.state
                    }
                    publishPeers()
                }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) = Unit
            override fun onIceCandidate(candidate: IceCandidate) {
                links.document(linkId).collection(ownSide).add(mapOf(
                    "sdpMid" to candidate.sdpMid, "sdpMLineIndex" to candidate.sdpMLineIndex, "candidate" to candidate.sdp, "uid" to me.uid
                ))
            }
            override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) = Unit
            override fun onAddStream(stream: org.webrtc.MediaStream) = Unit
            override fun onRemoveStream(stream: org.webrtc.MediaStream) = Unit
            override fun onDataChannel(channel: org.webrtc.DataChannel) = Unit
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<out org.webrtc.MediaStream>) {
                val track = receiver.track() as? VideoTrack ?: return
                handler.post { state?.video = track; publishPeers() }
            }
        }) ?: run { onStatus("Nie udało się uruchomić WebRTC."); return null }
        audioTrack?.let { pc.addTrack(it, listOf("s-$session")) }
        localVideo?.let { pc.addTrack(it, listOf("s-$session")) }
        state = PeerState(uid, name, remoteSession, linkId, iAmOfferer, pc)
        peers[remoteSession] = state
        publishPeers()
        return state
    }

    private fun markRemoteSet(peer: PeerState) {
        peer.remoteSet = true
        peer.pendingCandidates.forEach { peer.pc.addIceCandidate(it) }
        peer.pendingCandidates.clear()
    }

    private fun listenRemoteCandidates(peer: PeerState, side: String) {
        peer.listeners += links.document(peer.linkId).collection(side).addSnapshotListener { snapshot, _ ->
            snapshot?.documentChanges?.forEach { change ->
                if (change.type != com.google.firebase.firestore.DocumentChange.Type.ADDED) return@forEach
                val doc = change.document
                val candidate = IceCandidate(doc.getString("sdpMid"), (doc.getLong("sdpMLineIndex") ?: 0L).toInt(), doc.getString("candidate") ?: return@forEach)
                if (peer.remoteSet) peer.pc.addIceCandidate(candidate) else peer.pendingCandidates += candidate
            }
        }
    }

    private fun removePeer(remoteSession: String) {
        val peer = peers.remove(remoteSession) ?: return
        peer.listeners.forEach { it.remove() }
        runCatching { peer.pc.close(); peer.pc.dispose() }
    }

    private fun publishPeers() {
        onPeers(peers.values.map { GroupCallPeer(it.uid, it.name, it.video, it.state) }.sortedBy { it.name })
    }

    private fun startCamera() {
        val enumerator = Camera2Enumerator(appContext)
        val device = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) } ?: enumerator.deviceNames.firstOrNull() ?: return
        capturer = enumerator.createCapturer(device, null)
        val source = factory.createVideoSource(false)
        videoSource = source
        textureHelper = SurfaceTextureHelper.create("RozmowyGroupCamera", egl.eglBaseContext)
        capturer?.initialize(textureHelper, appContext, source.capturerObserver)
        runCatching { capturer?.startCapture(480, 360, 20) }
        localVideo = factory.createVideoTrack("video-$session", source)
    }

    fun setMuted(muted: Boolean) { audioTrack?.setEnabled(!muted) }
    fun setCamera(on: Boolean) { localVideo?.setEnabled(on) }
    fun toggleSpeaker(): Boolean {
        speaker = !speaker
        (appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager).isSpeakerphoneOn = speaker
        return speaker
    }

    fun leave() {
        if (closed) return
        closed = true
        handler.removeCallbacksAndMessages(null)
        callRef.update(mapOf("participants.${me.uid}" to FieldValue.delete(), "updatedAt" to FieldValue.serverTimestamp()))
        callListener?.remove()
        incomingListener?.remove()
        peers.keys.toList().forEach { removePeer(it) }
        runCatching { capturer?.stopCapture() }
        capturer?.dispose()
        textureHelper?.dispose()
        localVideo?.dispose()
        videoSource?.dispose()
        audioTrack?.dispose()
        audioSource?.dispose()
        factory.dispose()
        egl.release()
        (appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager).apply {
            isSpeakerphoneOn = false
            mode = AudioManager.MODE_NORMAL
        }
    }

    private fun sdpObserver(onCreate: (SessionDescription) -> Unit = {}, onSuccess: () -> Unit = {}) = object : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = onCreate(description)
        override fun onSetSuccess() { handler.post(onSuccess) }
        override fun onCreateFailure(error: String) { handler.post { onStatus("Błąd przygotowania połączenia: $error") } }
        override fun onSetFailure(error: String) { handler.post { onStatus("Błąd połączenia: $error") } }
    }
}

/** Czy dokument rozmowy grupowej ma kogoś aktywnego (poza mną). */
fun activeGroupCallParticipants(data: Map<String, Any>?, exceptUid: String): List<String> {
    val now = System.currentTimeMillis()
    return (data?.get("participants") as? Map<*, *>).orEmpty().mapNotNull { (uid, value) ->
        val info = value as? Map<*, *> ?: return@mapNotNull null
        val seen = (info["seen"] as? Number)?.toLong() ?: 0L
        if (uid is String && uid != exceptUid && now - seen < GROUP_CALL_STALE_MS) info["name"] as? String ?: "Uczestnik" else null
    }
}
