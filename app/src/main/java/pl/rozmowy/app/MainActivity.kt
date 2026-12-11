package pl.rozmowy.app

import android.Manifest
import android.os.Bundle
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ExitToApp
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.core.content.ContextCompat
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.barcode.common.Barcode
import org.json.JSONObject
import com.google.firebase.Timestamp
import java.util.concurrent.TimeUnit
import org.webrtc.SurfaceViewRenderer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Ink = Color(0xFF10130F)
private val Panel = Color(0xFF191D18)
private val Panel2 = Color(0xFF242A22)
private val Lime = Color(0xFFB7EE9D)
private val Soft = Color(0xFFE7EAE3)
private val Muted = Color(0xFF92998D)
private val Error = Color(0xFFFF9E91)

data class ChatUser(val uid: String, val name: String)
data class ChatRoom(val id: String, val title: String, val members: List<ChatUser>, val isGroup: Boolean, val serverId: String? = null, val channelId: String? = null, val createdBy: String? = null, val kind: String = "direct")
data class ChatServer(val id: String, val title: String, val members: List<ChatUser>, val ownerUid: String)
data class ChatChannel(val id: String, val name: String, val server: ChatServer)
data class TextStory(val id: String, val ownerUid: String, val ownerName: String, val text: String, val expiresAt: Long)
data class ChatMessage(val id: String, val senderId: String, val text: String, val sentAt: Long, val replyToText: String? = null, val replyToSender: String? = null, val reactions: Map<String, String> = emptyMap())
data class CallRoute(val id: String, val peerUid: String, val peerName: String, val incoming: Boolean, val video: Boolean)
const val TERMS_VERSION = "2026-12-06"
const val TERMS_URL = "https://rozmowy-android.web.app/regulamin.html"
data class GroupCallRoute(val chatId: String, val title: String, val members: List<ChatUser>, val video: Boolean)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val firebaseReady = runCatching {
            FirebaseApp.getApps(this).isNotEmpty() || FirebaseApp.initializeApp(this) != null
        }.getOrDefault(false)
        setContent {
            // Treść pod paskiem stanu i nad paskiem nawigacji – nic nie chowa się pod zegarem.
            Box(Modifier.fillMaxSize().background(Ink).systemBarsPadding()) { RozmowyApp(firebaseReady) }
        }
    }
}

@Composable
private fun RozmowyApp(firebaseReady: Boolean) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Lime, background = Ink, surface = Panel, onBackground = Soft, onSurface = Soft)) {
        if (!firebaseReady) {
            FirebaseSetupScreen()
            return@MaterialTheme
        }

        val auth = remember { FirebaseAuth.getInstance() }
        val db = remember { FirebaseFirestore.getInstance() }
        var currentUser by remember { mutableStateOf(auth.currentUser) }
        var activeChat by remember { mutableStateOf<ChatRoom?>(null) }
        var activeServer by remember { mutableStateOf<ChatServer?>(null) }
        var activeChannel by remember { mutableStateOf<ChatChannel?>(null) }
        var activeCall by remember { mutableStateOf<CallRoute?>(null) }
        var showSettings by remember { mutableStateOf(false) }
        var showMap by remember { mutableStateOf(false) }
        var showSchool by remember { mutableStateOf(false) }
        var showSip by remember { mutableStateOf(false) }
        var showSipSettings by remember { mutableStateOf(false) }
        var isStudent by remember { mutableStateOf(false) }
        var schoolId by remember { mutableStateOf("") }
        var schoolLogin by remember { mutableStateOf("") }
        var mustChangePassword by remember { mutableStateOf(false) }
        var activeGroupCall by remember { mutableStateOf<GroupCallRoute?>(null) }
        var groupInvite by remember { mutableStateOf<Pair<GroupCallRoute, String>?>(null) }
        val dismissedInvites = remember { mutableStateMapOf<String, Long>() }
        val latestCall by rememberUpdatedState(activeCall)
        val latestGroupCall by rememberUpdatedState(activeGroupCall)
        val appContext = androidx.compose.ui.platform.LocalContext.current
        var sharingLocation by remember { mutableStateOf(LocationPrefs.isSharing(appContext)) }
        var sharingVersion by remember { mutableIntStateOf(0) }
        var myDisplayName by remember { mutableStateOf("") }
        var nearbyEnabled by remember { mutableStateOf(NearbyPrefs.enabled(appContext)) }
        var nearbyStatus by remember { mutableStateOf("") }
        var needsTerms by remember { mutableStateOf(false) }
        var isKid by remember { mutableStateOf(false) }
        var indexedEmail by remember(currentUser?.uid) { mutableStateOf(false) }
        var kidContacts by remember { mutableStateOf(emptySet<String>()) }
        var kidSettings by remember { mutableStateOf(KidSettings()) }
        var kidParentUid by remember { mutableStateOf<String?>(null) }
        val latestKid by rememberUpdatedState(isKid)
        val latestKidSettings by rememberUpdatedState(kidSettings)
        val latestKidContacts by rememberUpdatedState(kidContacts)

        DisposableEffect(auth) {
            val listener = FirebaseAuth.AuthStateListener { a ->
                currentUser = a.currentUser
                a.currentUser?.takeIf { !it.isAnonymous }?.email?.let { RecentAccounts.add(appContext, it) }
            }
            auth.addAuthStateListener(listener)
            onDispose { auth.removeAuthStateListener(listener) }
        }

        DisposableEffect(currentUser?.uid) {
            val user = currentUser
            if (user == null) return@DisposableEffect onDispose { }
            val incomingListener = db.collection("calls")
                .whereEqualTo("calleeUid", user.uid)
                .addSnapshotListener { snapshot, _ ->
                    val call = snapshot?.documents?.firstOrNull { it.getString("status") == "ringing" } ?: return@addSnapshotListener
                    if (latestCall == null) activeCall = CallRoute(
                        id = call.id,
                        peerUid = call.getString("callerUid") ?: return@addSnapshotListener,
                        peerName = call.getString("callerName") ?: "Nieznany rozmówca",
                        incoming = true,
                        video = call.getString("callType") == "video"
                    )
                }
            onDispose { incomingListener.remove() }
        }

        DisposableEffect(currentUser?.uid) {
            val user = currentUser
            if (user == null) return@DisposableEffect onDispose { }
            val profileListener = db.collection("users").document(user.uid).addSnapshotListener { profile, _ ->
                if (profile == null) return@addSnapshotListener
                myDisplayName = profile.getString("displayName") ?: ""
                needsTerms = profile.exists() && profile.getString("termsVersion") != TERMS_VERSION
                isKid = profile.getBoolean("kid") == true
                isStudent = profile.getString("schoolRole") == "student"
                schoolId = profile.getString("schoolId") ?: ""
                schoolLogin = profile.getString("schoolLogin") ?: ""
                mustChangePassword = profile.getBoolean("mustChangePassword") == true
                if (profile.exists()) AppIcon.setKids(appContext, isKid)
                // Pozwala znajomym znaleźć to konto po adresie e-mail (dokładny adres, bez przeglądania listy).
                val email = user.email?.lowercase(Locale.ROOT)
                if (profile.exists() && !email.isNullOrBlank() && !indexedEmail) {
                    indexedEmail = true
                    db.collection("emailIndex").document(email).set(mapOf("uid" to user.uid))
                }
            }
            // Dla konta dziecka: lista zatwierdzonych przez rodzica kontaktów (filtr zaproszeń do rozmów grupowych).
            val contactsListener = db.collection("users").document(user.uid).collection("contacts").addSnapshotListener { snapshot, _ ->
                if (snapshot != null) kidContacts = snapshot.documents.map { it.id }.toSet()
            }
            val listener = db.collection("groupCalls").whereArrayContains("members", user.uid)
                .addSnapshotListener { snapshot, _ ->
                    if (snapshot == null || latestGroupCall != null || latestCall != null) return@addSnapshotListener
                    snapshot.documents.forEach { doc ->
                        val inCall = activeGroupCallParticipants(doc.data, user.uid)
                        val mine = (doc.get("participants") as? Map<*, *>)?.containsKey(user.uid) == true
                        val startedAt = doc.getLong("startedAt") ?: 0L
                        if (inCall.isEmpty() || mine || dismissedInvites[doc.id] == startedAt) return@forEach
                        if (latestKid && (!latestKidSettings.calls || doc.getString("startedBy") !in latestKidContacts)) return@forEach
                        val members = (doc.get("members") as? List<*>)?.filterIsInstance<String>().orEmpty().map { ChatUser(it, "") }
                        groupInvite = GroupCallRoute(doc.id, doc.getString("title") ?: "Grupa", members, doc.getBoolean("video") == true) to
                            "${doc.getString("startedByName") ?: inCall.first()} · w rozmowie: ${inCall.joinToString()}"
                        dismissedInvites[doc.id] = startedAt
                    }
                }
            onDispose { listener.remove(); profileListener.remove(); contactsListener.remove() }
        }

        // Rozmowy Kids: kontrola rodzicielska ustawiona przez rodzica i jego uid.
        DisposableEffect(currentUser?.uid, isKid) {
            val user = currentUser
            if (user == null || !isKid) { kidSettings = KidSettings(); kidParentUid = null; return@DisposableEffect onDispose { } }
            val settingsListener = db.collection("kidSettings").document(user.uid).addSnapshotListener { doc, _ ->
                kidSettings = KidSettings.from(doc) ?: KidSettings()
            }
            val linkListener = db.collection("kidLinks").document(user.uid).addSnapshotListener { doc, _ ->
                kidParentUid = doc?.takeIf { it.getString("status") == "approved" }?.getString("parentUid")
            }
            onDispose { settingsListener.remove(); linkListener.remove() }
        }

        DisposableEffect(currentUser?.uid, nearbyEnabled, isKid, isStudent) {
            val user = currentUser
            if (user == null || !nearbyEnabled || isKid || isStudent || !hasNearbyPermissions(appContext)) return@DisposableEffect onDispose { }
            val adder = NearbyAdder(appContext, db, user,
                myName = { myDisplayName.ifBlank { user.displayName ?: "Znajomy" } },
                onStatus = { nearbyStatus = it; Toast.makeText(appContext, it, Toast.LENGTH_SHORT).show() },
                onAdded = { name -> nearbyStatus = "Dodano $name do kontaktów."; Toast.makeText(appContext, "Dodano $name do kontaktów", Toast.LENGTH_LONG).show() })
            adder.start()
            onDispose { adder.stop() }
        }

        val kidLocation = if (isKid) kidSettings.location else "friends"
        DisposableEffect(currentUser?.uid, sharingLocation, sharingVersion, kidLocation, kidParentUid) {
            val user = currentUser
            if (user == null || !sharingLocation || !hasLocationPermission(appContext)) return@DisposableEffect onDispose { }
            if (kidLocation == "off" || (kidLocation == "parent" && kidParentUid == null)) {
                stopSharingLocation(db, user)
                return@DisposableEffect onDispose { }
            }
            val onlyParent = if (kidLocation == "parent") kidParentUid else null
            val publisher = LocationPublisher(appContext, db, user, viewerFilter = { viewers -> if (onlyParent == null) viewers else viewers.filter { it == onlyParent } }) { myDisplayName.ifBlank { user.displayName ?: user.email ?: "Znajomy" } }
            publisher.start()
            onDispose { publisher.stop() }
        }

        // Telefon SIP z własnego konta – tylko dla dorosłych (nie dla Rozmów Kids ani loginów szkolnych).
        val sipAllowed = currentUser != null && !isKid && !isStudent
        LaunchedEffect(currentUser?.uid, sipAllowed) { if (sipAllowed) runCatching { SipPhone.start(appContext) } }

        when {
            currentUser == null -> AuthScreen(auth, db)
            mustChangePassword -> SetPasswordScreen(db, currentUser!!, onSignOut = { auth.signOut() })
            sipAllowed && SipPhone.call != null && !showSipSettings -> SipDialerScreen(onBack = { showSip = false }, onOpenSettings = { showSipSettings = true })
            sipAllowed && showSipSettings -> SipSettingsScreen(onBack = { showSipSettings = false })
            sipAllowed && showSip -> SipDialerScreen(onBack = { showSip = false }, onOpenSettings = { showSipSettings = true })
            showSchool -> SchoolScreen(db, currentUser!!, myDisplayName.ifBlank { currentUser!!.displayName ?: "Nauczyciel" }, onBack = { showSchool = false })
            activeGroupCall != null -> GroupCallScreen(
                db = db,
                currentUser = currentUser!!,
                myName = myDisplayName.ifBlank { currentUser!!.displayName ?: "Ja" },
                route = activeGroupCall!!,
                onLeave = { activeGroupCall = null }
            )
            showSettings -> SettingsScreen(db, currentUser!!, isKid = isKid, isStudent = isStudent,
                schoolLabel = if (schoolId.isNotBlank()) "$schoolLogin · kod szkoły $schoolId" else "",
                onOpenSchool = { showSettings = false; showSchool = true },
                onOpenSip = { showSettings = false; showSipSettings = true },
                onSwitchAccount = { showSettings = false; auth.signOut() }, desktopAllowed = !isKid || kidSettings.desktop, onBack = { showSettings = false }, nearbyEnabled = nearbyEnabled, nearbyStatus = nearbyStatus, onNearbyChanged = { nearbyEnabled = it; nearbyStatus = "" })
            showMap -> FriendsMapScreen(db, currentUser!!, onBack = { showMap = false }, onSharingChanged = { on -> sharingLocation = on; sharingVersion++ },
                kidNote = when {
                    !isKid -> null
                    kidSettings.location == "off" -> "Rodzic wyłączył udostępnianie położenia."
                    kidSettings.location == "parent" -> "Twoje położenie widzi tylko rodzic."
                    else -> "Położenie widzą Twoi znajomi zatwierdzeni przez rodzica."
                },
                sharingAllowed = !isKid || kidSettings.location != "off")
            activeCall != null -> CallScreen(
                db = db,
                currentUser = currentUser!!,
                route = activeCall!!,
                onHangup = { activeCall = null }
            )
            activeChat != null -> DirectChatScreen(
                db = db,
                room = activeChat!!,
                currentUser = currentUser!!,
                callsAllowed = !isKid || kidSettings.calls,
                onBack = { activeChat = null },
                onStartCall = { video ->
                    val room = activeChat!!
                    if (room.isGroup) {
                        activeGroupCall = GroupCallRoute(room.id, room.title, room.members, video)
                        return@DirectChatScreen
                    }
                    val person = room.members.firstOrNull { it.uid != currentUser!!.uid }
                    if (person == null) return@DirectChatScreen
                    val id = java.util.UUID.randomUUID().toString()
                    activeCall = CallRoute(id, person.uid, person.name, incoming = false, video = video)
                }
            )
            activeChannel != null -> {
                val channel = activeChannel!!
                DirectChatScreen(
                    db = db,
                    room = ChatRoom("${channel.server.id}_${channel.id}", "# ${channel.name}", channel.server.members, true, channel.server.id, channel.id),
                    currentUser = currentUser!!,
                    onBack = { activeChannel = null },
                    onStartCall = { }
                )
            }
            activeServer != null -> ServerChannelsScreen(
                db = db,
                server = activeServer!!,
                currentUser = currentUser!!,
                onBack = { activeServer = null },
                onOpenChannel = { activeChannel = it }
            )
            else -> ContactsScreen(
                db = db,
                currentUser = currentUser!!,
                isKid = isKid,
                isStudent = isStudent,
                schoolId = schoolId,
                kidSettings = kidSettings,
                onLogout = { auth.signOut() },
                onOpenChat = { person ->
                    val members = listOf(currentUser!!.uid, person.uid).sorted()
                    val chatId = members.joinToString("_")
                    db.collection("chats").document(chatId).set(
                        mapOf("members" to members, "updatedAt" to FieldValue.serverTimestamp()),
                        SetOptions.merge()
                    ).addOnSuccessListener {
                        activeChat = ChatRoom(chatId, person.name, listOf(ChatUser(currentUser!!.uid, currentUser!!.displayName ?: "Ty"), person), false)
                    }
                },
                onOpenGroup = { room -> activeChat = room },
                onOpenServer = { server -> activeServer = server },
                onOpenSettings = { showSettings = true },
                onOpenMap = { showMap = true },
                onOpenPhone = if (sipAllowed) ({ showSip = true }) else null
            )
        }
        if (currentUser != null && needsTerms) {
            AlertDialog(
                onDismissRequest = { },
                title = { Text("Regulamin i prywatność") },
                text = {
                    Column {
                        Text("Aby dalej korzystać z Rozmów, zaakceptuj regulamin i politykę prywatności. Opisują, jakie dane zbiera aplikacja i jakie masz prawa (RODO).")
                        Text("Przeczytaj regulamin", color = Lime, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 10.dp).clickable { appContext.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(TERMS_URL))) })
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        db.collection("users").document(currentUser!!.uid).set(
                            mapOf("termsVersion" to TERMS_VERSION, "termsAcceptedAt" to FieldValue.serverTimestamp()), SetOptions.merge()
                        ).addOnFailureListener { Toast.makeText(appContext, "Nie udało się zapisać zgody. Sprawdź internet.", Toast.LENGTH_LONG).show() }
                    }, colors = ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Ink)) { Text("Akceptuję") }
                },
                dismissButton = { TextButton(onClick = { auth.signOut() }) { Text("Nie akceptuję – wyloguj") } }
            )
        }
        groupInvite?.let { (route, who) ->
            AlertDialog(
                onDismissRequest = { groupInvite = null },
                title = { Text("Rozmowa grupowa: ${route.title}") },
                text = { Text(who) },
                confirmButton = {
                    Button(onClick = { groupInvite = null; activeGroupCall = route }, colors = ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Ink)) { Text("Dołącz") }
                },
                dismissButton = { TextButton(onClick = { groupInvite = null }) { Text("Nie teraz") } }
            )
        }
    }
}

private data class PairDevice(val id: String, val desktopUid: String, val name: String)

@Composable
private fun SettingsScreen(db: FirebaseFirestore, currentUser: FirebaseUser, isKid: Boolean, isStudent: Boolean, schoolLabel: String, onOpenSchool: () -> Unit, onOpenSip: () -> Unit, onSwitchAccount: () -> Unit, desktopAllowed: Boolean, onBack: () -> Unit, nearbyEnabled: Boolean, nearbyStatus: String, onNearbyChanged: (Boolean) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var devices by remember { mutableStateOf(emptyList<PairDevice>()) }
    var pairCandidate by remember { mutableStateOf<PairDevice?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    DisposableEffect(currentUser.uid) {
        val listener = db.collection("deviceSessions").whereEqualTo("accountUid", currentUser.uid)
            .addSnapshotListener { snapshot, _ ->
                if (snapshot != null) devices = snapshot.documents.mapNotNull { doc ->
                    if (doc.getBoolean("revoked") == true) return@mapNotNull null
                    val desktopUid = doc.getString("desktopUid") ?: return@mapNotNull null
                    PairDevice(doc.id, desktopUid, doc.getString("deviceName") ?: "Komputer")
                }
            }
        onDispose { listener.remove() }
    }
    val nearbyPermissionLauncher = rememberLauncherForActivityResult(RequestMultiplePermissions()) {
        if (hasNearbyPermissions(context)) { NearbyPrefs.setEnabled(context, true); onNearbyChanged(true) }
        else message = "Bez zgody na urządzenia w pobliżu dodawanie przez zbliżenie nie zadziała."
    }
    val options = remember { GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build() }
    Column(Modifier.fillMaxSize().background(Ink)) {
        Row(Modifier.fillMaxWidth().background(Panel).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Wróć", tint = Lime) }
            Text("Ustawienia", color = Soft, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
            Text("KONTO", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(currentUser.email ?: currentUser.displayName ?: "Twoje konto", color = Soft)
            Spacer(Modifier.height(20.dp))
            Text("DODAWANIE PRZEZ ZBLIŻENIE", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text("Zbliż telefony na ok. metr i potrząśnijcie nimi – dodacie się do kontaktów. Znajomy też musi to włączyć. Działa przy otwartej aplikacji i włączonym Bluetooth.", color = Soft, fontSize = 13.sp, modifier = Modifier.padding(vertical = 10.dp))
            if (isStudent) {
                Text("Na loginie szkolnym znajomych dodajesz po loginie ze swojej szkoły.", color = Muted, fontSize = 12.sp)
            } else if (isKid) {
                Text("W Rozmowach Kids nowych znajomych zatwierdza rodzic, więc dodawanie przez zbliżenie jest wyłączone.", color = KidSky, fontSize = 12.sp)
            } else if (nearbyEnabled) {
                Text("● Włączone – potrząśnij telefonem obok znajomego", color = Lime, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 8.dp))
                FilledTonalButton(onClick = { NearbyPrefs.setEnabled(context, false); onNearbyChanged(false) }, colors = ButtonDefaults.filledTonalButtonColors(containerColor = Panel2, contentColor = Lime)) { Text("Wyłącz dodawanie przez zbliżenie") }
            } else {
                Button(onClick = {
                    if (hasNearbyPermissions(context)) { NearbyPrefs.setEnabled(context, true); onNearbyChanged(true) }
                    else nearbyPermissionLauncher.launch(nearbyPermissions())
                }, colors = ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Ink)) { Text("Włącz dodawanie przez zbliżenie") }
            }
            if (nearbyStatus.isNotBlank()) Text(nearbyStatus, color = Muted, fontSize = 12.sp)
            Spacer(Modifier.height(20.dp))
            if (!isKid && !isStudent) {
                MyKidsSection(db, currentUser.uid)
                Spacer(Modifier.height(20.dp))
            }
            Text("KONTO", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text("Zalogowano jako ${RecentAccounts.label(currentUser.email ?: "")}", color = Soft, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
            var askSwitch by remember { mutableStateOf(false) }
            if (askSwitch) SwitchAccountDialog(currentUser, onDismiss = { askSwitch = false }, onSwitch = { askSwitch = false; onSwitchAccount() })
            FilledTonalButton(onClick = { askSwitch = true }, modifier = Modifier.padding(top = 8.dp),
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = Panel2, contentColor = Lime)) { Text("🔄  Przeloguj na inne konto") }
            Text("Wylogujesz się z tego konta. Wrócisz na nie z listy ostatnich kont – hasłem albo PIN-em, jeśli go ustawisz.", color = Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(20.dp))
            Text("TRYB SZKOLNY", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            if (schoolLabel.isNotBlank()) Text("Login szkolny: $schoolLabel", color = Soft, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
            if (isStudent) Text("Piszesz i rozmawiasz z osobami ze swojej szkoły.", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            else if (!isKid) FilledTonalButton(onClick = onOpenSchool, modifier = Modifier.padding(top = 8.dp),
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = Panel2, contentColor = Lime)) { Text("🎓  Szkoła, klasy i loginy uczniów") }
            Spacer(Modifier.height(20.dp))
            if (!isKid && !isStudent) {
                Text("TELEFON (SIP)", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(SipPhone.accountLabel?.let { "$it · ${SipPhone.registration}" } ?: "Podłącz własne konto SIP od operatora i dzwoń na zwykłe numery.",
                    color = if (SipPhone.registered) Lime else Soft, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                FilledTonalButton(onClick = onOpenSip, modifier = Modifier.padding(top = 8.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = Panel2, contentColor = Lime)) { Text("☎️  Konto SIP") }
                Spacer(Modifier.height(20.dp))
            }
            if (!desktopAllowed) Text("Logowanie na komputerze wyłączył rodzic.", color = KidSky, fontSize = 12.sp)
            if (desktopAllowed) {
            Text("POŁĄCZENIE Z KOMPUTEREM", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text("Zeskanuj kod QR wyświetlony w aplikacji na laptopie. Sprawdź nazwę komputera i zatwierdź logowanie.", color = Soft, fontSize = 13.sp, modifier = Modifier.padding(vertical = 10.dp))
            Button(onClick = {
                message = ""
                GmsBarcodeScanning.getClient(context, options).startScan()
                    .addOnSuccessListener { barcode ->
                        val raw = barcode.rawValue
                        val parsed = runCatching { JSONObject(raw ?: "") }.getOrNull()
                        if (parsed == null || parsed.optString("type") != "rozmowy-pair" || parsed.optString("pairId").isBlank() || parsed.optString("desktopUid").isBlank()) {
                            message = "Ten kod QR nie jest kodem logowania Rozmowy."
                        } else {
                            val requestId = parsed.getString("pairId")
                            db.collection("pairRequests").document(requestId).get()
                                .addOnSuccessListener { request ->
                                    val expiry = request.getTimestamp("expiresAt")?.toDate()?.time ?: 0L
                                    if (!request.exists() || request.getString("desktopUid") != parsed.getString("desktopUid") || request.getString("status") != "pending" || expiry <= System.currentTimeMillis()) {
                                        message = "Kod wygasł lub został już wykorzystany. Wygeneruj nowy na komputerze."
                                    } else {
                                        pairCandidate = PairDevice(requestId, parsed.getString("desktopUid"), request.getString("deviceName") ?: "Komputer")
                                    }
                                }.addOnFailureListener { message = "Nie udało się sprawdzić kodu. Spróbuj ponownie." }
                        }
                    }
                    .addOnFailureListener { message = "Nie udało się uruchomić skanera QR." }
            }, colors = ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Ink), enabled = !busy) { Text("Zeskanuj kod QR") }
            if (message.isNotBlank()) Text(message, color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(26.dp))
            Text("POŁĄCZONE URZĄDZENIA", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            if (devices.isEmpty()) Text("Nie połączono jeszcze żadnego komputera.", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
            devices.forEach { device ->
                Surface(color = Panel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(top = 9.dp)) {
                    Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text(device.name, color = Soft, fontWeight = FontWeight.SemiBold); Text("Zalogowano przez kod QR", color = Muted, fontSize = 11.sp) }
                        TextButton(onClick = { db.collection("deviceSessions").document(device.id).update("revoked", true, "revokedAt", FieldValue.serverTimestamp()) }) { Text("Wyloguj", color = Error) }
                    }
                }
            }
            }
            Spacer(Modifier.height(24.dp))
            TextButton(onClick = {
                context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://rozmowy-android.web.app/regulamin.html")))
            }, contentPadding = PaddingValues(0.dp)) { Text("Regulamin i polityka prywatności", color = Lime) }
            Text("Usunięcie konta: napisz na adres podany w regulaminie.", color = Muted, fontSize = 11.sp)
            Spacer(Modifier.height(10.dp))
            Text("Wersja ${BuildConfig.VERSION_NAME}", color = Muted, fontSize = 12.sp)
        }
    }
    pairCandidate?.let { device ->
        AlertDialog(
            onDismissRequest = { if (!busy) pairCandidate = null },
            title = { Text("Zalogować komputer?") },
            text = { Text("Urządzenie „${device.name}” uzyska dostęp do Twoich rozmów przez 30 dni. Możesz je w każdej chwili wylogować w Ustawieniach.") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    val requestRef = db.collection("pairRequests").document(device.id)
                    val expiry = Timestamp(java.util.Date(System.currentTimeMillis() + TimeUnit.DAYS.toMillis(30)))
                    requestRef.update(mapOf("status" to "approved", "accountUid" to currentUser.uid, "accountName" to (currentUser.displayName ?: currentUser.email ?: "Użytkownik"), "approvedAt" to FieldValue.serverTimestamp()))
                        .addOnSuccessListener {
                            db.collection("deviceSessions").document(device.desktopUid).set(mapOf(
                                "accountUid" to currentUser.uid, "desktopUid" to device.desktopUid, "pairRequestId" to device.id,
                                "deviceName" to device.name, "accountName" to (currentUser.displayName ?: currentUser.email ?: "Użytkownik"), "createdAt" to FieldValue.serverTimestamp(), "expiresAt" to expiry, "revoked" to false
                            )).addOnSuccessListener { busy = false; pairCandidate = null; message = "Komputer został połączony." }
                                .addOnFailureListener { busy = false; message = "Nie udało się zapisać połączenia. Spróbuj ponownie." }
                        }.addOnFailureListener { busy = false; message = "Kod wygasł albo został już zatwierdzony. Wygeneruj nowy." }
                }) { Text(if (busy) "Łączenie…" else "Zatwierdź", color = Lime) }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { pairCandidate = null }) { Text("Anuluj") } }
        )
    }
}

@Composable
private fun FirebaseSetupScreen() {
    Column(
        Modifier.fillMaxSize().background(Ink).padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        BrandMark()
        Spacer(Modifier.height(20.dp))
        Text("Jeszcze jeden krok", color = Soft, fontSize = 23.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Text(
            "Dodaj plik app/google-services.json z projektu Firebase i włącz logowanie e-mail oraz bazę Cloud Firestore. Szczegóły są w README projektu.",
            color = Muted, fontSize = 14.sp, lineHeight = 21.sp
        )
    }
}

@Composable
private fun AuthScreen(auth: FirebaseAuth, db: FirebaseFirestore) {
    var registering by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var termsAccepted by remember { mutableStateOf(false) }
    var kidSignup by remember { mutableStateOf(false) }
    var schoolSignIn by remember { mutableStateOf(false) }
    var schoolPrefill by remember { mutableStateOf<Pair<String, String>?>(null) }
    val recentContext = androidx.compose.ui.platform.LocalContext.current
    var recent by remember { mutableStateOf(RecentAccounts.list(recentContext)) }
    var pinAccount by remember { mutableStateOf<String?>(null) }
    if (schoolSignIn) { SchoolLoginScreen(auth, prefill = schoolPrefill, onBack = { schoolSignIn = false; schoolPrefill = null }); return }
    if (kidSignup) { KidSignupScreen(auth, db, onBack = { kidSignup = false }); return }
    val authContext = androidx.compose.ui.platform.LocalContext.current
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    Column(
        Modifier.fillMaxSize().background(Ink).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.Center
    ) {
        BrandMark()
        Spacer(Modifier.height(24.dp))
        Text(if (registering) "Załóż konto" else "Witaj ponownie", color = Soft, fontSize = 27.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(if (registering) "Konto pozwoli rozmawiać z dowolnego miejsca." else "Zaloguj się, aby otworzyć swoje rozmowy.", color = Muted, fontSize = 13.sp)
        Spacer(Modifier.height(24.dp))
        if (!registering && recent.isNotEmpty()) {
            Text("OSTATNIO UŻYWANE KONTA", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            recent.forEach { account ->
                val hasPin = PinVault.has(recentContext, account)
                Surface(onClick = {
                    if (hasPin) { message = ""; pinAccount = account; return@Surface }
                    val school = RecentAccounts.schoolParts(account)
                    if (school != null) { schoolPrefill = school; schoolSignIn = true } else { email = account; password = "" }
                    message = ""
                }, color = if (email == account) Panel2 else Panel, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Row(Modifier.padding(start = 14.dp, top = 4.dp, bottom = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(RecentAccounts.label(account), color = Soft, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        if (hasPin) Text("🔒 PIN", color = Lime, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        IconButton(onClick = { RecentAccounts.remove(recentContext, account); PinVault.remove(recentContext, account); recent = RecentAccounts.list(recentContext) }) {
                            Text("✕", color = Muted)
                        }
                    }
                }
            }
            pinAccount?.let { account ->
                PinLoginDialog(auth, account, onDismiss = { pinAccount = null; recent = RecentAccounts.list(recentContext) }, onPasswordInstead = {
                    val school = RecentAccounts.schoolParts(account)
                    if (school != null) { schoolPrefill = school; schoolSignIn = true } else { email = account; password = "" }
                })
            }
            Text("Wybierz konto i wpisz hasło (albo PIN 🔒) lub zaloguj się na inne poniżej.", color = Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp, bottom = 16.dp))
        }
        if (registering) {
            OutlinedTextField(value = name, onValueChange = { name = it.take(32) }, modifier = Modifier.fillMaxWidth(), label = { Text("Nazwa wyświetlana") }, singleLine = true)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(value = phone, onValueChange = { phone = it.take(24) }, modifier = Modifier.fillMaxWidth(), label = { Text("Numer telefonu z kierunkowym, np. +48…") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), singleLine = true)
            Text("Numer pozwala innym osobom znaleźć Cię w swoich kontaktach.", color = Muted, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(10.dp))
        }
        OutlinedTextField(value = email, onValueChange = { email = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Adres e-mail") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), singleLine = true)
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(value = password, onValueChange = { password = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Hasło (min. 6 znaków)") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true)
        if (registering) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = termsAccepted, onCheckedChange = { termsAccepted = it }, colors = CheckboxDefaults.colors(checkedColor = Lime, checkmarkColor = Ink))
                Column(Modifier.weight(1f)) {
                    Text("Akceptuję regulamin i politykę prywatności oraz mam co najmniej 16 lat", color = Soft, fontSize = 12.sp)
                    Text("Przeczytaj regulamin", color = Lime, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 2.dp).clickable { authContext.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(TERMS_URL))) })
                }
            }
        } else {
            Text("Logując się, akceptujesz regulamin i politykę prywatności.", color = Muted, fontSize = 11.sp,
                modifier = Modifier.padding(top = 8.dp).clickable { authContext.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(TERMS_URL))) })
        }
        if (message.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(message, color = Error, fontSize = 12.sp)
        }
        Spacer(Modifier.height(18.dp))
        Button(
            onClick = {
                if (registering && !termsAccepted) {
                    message = "Aby założyć konto, zaakceptuj regulamin i politykę prywatności."
                } else if (registering && name.trim().length < 2) {
                    message = "Wpisz nazwę (co najmniej 2 znaki)."
                } else if (registering && normalizePhone(phone).length < 8) {
                    message = "Wpisz numer telefonu z numerem kierunkowym kraju."
                } else if (email.isBlank() || password.length < 6) {
                    message = "Wpisz poprawny e-mail i hasło długości co najmniej 6 znaków."
                } else {
                    busy = true; message = ""
                    val task = if (registering) auth.createUserWithEmailAndPassword(email.trim(), password) else auth.signInWithEmailAndPassword(email.trim(), password)
                    task.addOnCompleteListener { result ->
                        if (!result.isSuccessful) {
                            busy = false
                            message = friendlyAuthError(result.exception?.message)
                        } else if (registering) {
                            val uid = result.result.user?.uid
                            if (uid == null) { busy = false; message = "Nie udało się utworzyć konta." }
                            else db.collection("users").document(uid).set(
                                mapOf("displayName" to name.trim(), "phoneNumber" to normalizePhone(phone), "createdAt" to FieldValue.serverTimestamp(),
                                    "termsVersion" to TERMS_VERSION, "termsAcceptedAt" to FieldValue.serverTimestamp())
                            ).addOnCompleteListener { profile ->
                                busy = false
                                if (!profile.isSuccessful) message = "Konto utworzono, ale nie zapisano profilu. Sprawdź reguły Firestore."
                            }
                        } else busy = false
                    }
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Ink)
        ) { Text(if (busy) "Chwila…" else if (registering) "Utwórz konto" else "Zaloguj się", fontWeight = FontWeight.Bold) }
        TextButton(onClick = { registering = !registering; message = "" }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text(if (registering) "Mam już konto · Zaloguj się" else "Nie masz konta? Zarejestruj się", color = Lime)
        }
        TextButton(onClick = { kidSignup = true; message = "" }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("✦ Załóż konto dla dziecka", color = KidSun, fontWeight = FontWeight.SemiBold)
        }
        OutlinedButton(onClick = { schoolSignIn = true; message = "" }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(48.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF8FC8FF))) {
            Text("🎓 Zaloguj się loginem szkolnym", color = Color(0xFF8FC8FF), fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ContactsScreen(db: FirebaseFirestore, currentUser: FirebaseUser, isKid: Boolean, isStudent: Boolean, schoolId: String, kidSettings: KidSettings, onLogout: () -> Unit, onOpenChat: (ChatUser) -> Unit, onOpenGroup: (ChatRoom) -> Unit, onOpenServer: (ChatServer) -> Unit, onOpenSettings: () -> Unit, onOpenMap: () -> Unit, onOpenPhone: (() -> Unit)? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var contacts by remember { mutableStateOf(emptyList<ChatUser>()) }
    var groups by remember { mutableStateOf(emptyList<ChatRoom>()) }
    var servers by remember { mutableStateOf(emptyList<ChatServer>()) }
    var stories by remember { mutableStateOf(emptyList<TextStory>()) }
    var currentName by remember { mutableStateOf(currentUser.displayName ?: "Ja") }
    var showCreateGroup by remember { mutableStateOf(false) }
    var showCreateServer by remember { mutableStateOf(false) }
    var showWriteStory by remember { mutableStateOf(false) }
    var showAddByEmail by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var opening by remember { mutableStateOf(false) }
    var contactLookup by remember { mutableStateOf("") }
    var pendingUpdate by remember { mutableStateOf<AppUpdate?>(null) }
    var updateStatus by remember { mutableStateOf("") }
    var checkingUpdates by remember { mutableStateOf(false) }
    fun checkUpdates() {
        checkingUpdates = true
        checkForAppUpdate { update, message ->
            checkingUpdates = false
            updateStatus = message
            if (update != null) pendingUpdate = update
            else Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(Unit) { checkUpdates() }
    // Wspólne dla wyszukiwania po numerze i po e-mailu: dodaje osobę (dziecko prosi rodzica o zgodę).
    fun addFoundPerson(uid: String, displayName: String, ownLabel: String) {
        if (uid == currentUser.uid) { contactLookup = ownLabel; return }
        if (contacts.any { it.uid == uid }) { contactLookup = "$displayName już jest wśród Twoich znajomych."; return }
        if (isKid) { requestKidContact(db, currentUser.uid, currentName, ChatUser(uid, displayName)) { contactLookup = it }; return }
        val person = ChatUser(uid, displayName)
        db.collection("users").document(currentUser.uid).collection("contacts").document(uid)
            .set(mapOf("createdAt" to FieldValue.serverTimestamp()))
            .addOnSuccessListener {
                contactLookup = "Dodano ${displayName}. Otwieram czat…"
                onOpenChat(person)
            }
            .addOnFailureListener { contactLookup = "Nie udało się dodać kontaktu. Sprawdź połączenie." }
    }
    fun addByEmail(email: String) {
        // Uczeń wpisuje sam login kolegi – zamieniamy go na adres loginu szkolnego tej samej szkoły.
        val key = if (isStudent && '@' !in email) schoolEmail(email, schoolId) else email.trim().lowercase(Locale.ROOT)
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(key).matches()) { contactLookup = "Wpisz poprawny adres e-mail."; return }
        contactLookup = "Szukam $key…"
        db.collection("emailIndex").document(key).get()
            .addOnSuccessListener { entry ->
                val uid = entry.getString("uid")
                if (uid == null) { contactLookup = "Nie ma konta z tym adresem e-mail (albo ta osoba nie otworzyła jeszcze nowej wersji Rozmów)."; return@addOnSuccessListener }
                db.collection("users").document(uid).get().addOnSuccessListener { profile ->
                    val displayName = profile.getString("displayName")
                    if (displayName == null) contactLookup = "Ta osoba nie dokończyła zakładania konta."
                    else addFoundPerson(uid, displayName, "To Twój własny adres e-mail.")
                }.addOnFailureListener { contactLookup = "Nie udało się wyszukać kontaktu. Sprawdź połączenie." }
            }
            .addOnFailureListener { contactLookup = "Nie udało się wyszukać kontaktu. Sprawdź połączenie." }
    }
    val contactPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        val columns = arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER)
        val number = runCatching {
            context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        val normalized = normalizePhone(number.orEmpty())
        if (normalized.length < 8) {
            contactLookup = "Nie udało się odczytać numeru. Wybierz kontakt z zapisanym telefonem."
        } else {
            contactLookup = "Szukam ${number}…"
            db.collection("users").whereEqualTo("phoneNumber", normalized).limit(1).get()
                .addOnSuccessListener { snapshot ->
                    val doc = snapshot.documents.firstOrNull()
                    val displayName = doc?.getString("displayName")
                    if (doc == null || displayName == null) contactLookup = "Ta osoba nie ma jeszcze konta w Rozmowach."
                    else addFoundPerson(doc.id, displayName, "To Twój własny numer.")
                }
                .addOnFailureListener { contactLookup = "Nie udało się wyszukać kontaktu. Sprawdź połączenie." }
        }
    }

    DisposableEffect(currentUser.uid) {
        db.collection("users").document(currentUser.uid).get().addOnSuccessListener { profile ->
            currentName = profile.getString("displayName") ?: currentName
        }
        val listener = db.collection("users").document(currentUser.uid).collection("contacts")
            .addSnapshotListener { snapshot, exception ->
                if (exception != null) error = "Nie można pobrać kontaktów. Sprawdź połączenie i reguły Firestore."
                else if (snapshot != null) {
                    val ids = snapshot.documents.map { it.id }.filter { it != currentUser.uid }.toSet()
                    contacts = contacts.filter { it.uid in ids }
                    ids.forEach { uid ->
                        db.collection("users").document(uid).get().addOnSuccessListener { profile ->
                            val displayName = profile.getString("displayName") ?: return@addOnSuccessListener
                            contacts = (contacts.filterNot { it.uid == uid } + ChatUser(uid, displayName))
                                .sortedBy { it.name.lowercase(Locale.forLanguageTag("pl-PL")) }
                        }
                    }
                    error = ""
                }
            }
        onDispose { listener.remove() }
    }

    DisposableEffect(currentUser.uid) {
        val listener = db.collection("servers").whereArrayContains("members", currentUser.uid)
            .addSnapshotListener { snapshot, exception ->
                if (exception != null) error = "Nie można pobrać przestrzeni."
                else if (snapshot != null) servers = snapshot.documents.mapNotNull { doc ->
                    val membersRaw = doc.get("members") as? List<*> ?: return@mapNotNull null
                    val names = (doc.get("memberNames") as? Map<*, *>)?.mapNotNull { (key, value) -> if (key is String && value is String) key to value else null }?.toMap().orEmpty()
                    val members = membersRaw.filterIsInstance<String>().map { uid -> ChatUser(uid, names[uid] ?: "Użytkownik") }
                    ChatServer(doc.id, doc.getString("name") ?: "Przestrzeń", members, doc.getString("ownerUid") ?: "")
                }.sortedBy { it.title.lowercase(Locale.forLanguageTag("pl-PL")) }
            }
        onDispose { listener.remove() }
    }

    DisposableEffect(currentUser.uid) {
        val listener = db.collection("stories").whereGreaterThan("expiresAt", com.google.firebase.Timestamp(java.util.Date(System.currentTimeMillis() + 5 * 60 * 1000L)))
            .addSnapshotListener { snapshot, _ ->
                if (snapshot != null) stories = snapshot.documents.mapNotNull { doc ->
                    val text = doc.getString("text") ?: return@mapNotNull null
                    TextStory(doc.id, doc.getString("ownerUid") ?: "", doc.getString("ownerName") ?: "Użytkownik", text,
                        doc.getTimestamp("expiresAt")?.toDate()?.time ?: 0L)
                }.sortedByDescending { it.expiresAt }
            }
        onDispose { listener.remove() }
    }

    DisposableEffect(currentUser.uid) {
        val listener = db.collection("chats").whereArrayContains("members", currentUser.uid)
            .addSnapshotListener { snapshot, exception ->
                if (exception != null) error = "Nie można pobrać grup. Sprawdź połączenie."
                else if (snapshot != null) groups = snapshot.documents.mapNotNull { doc ->
                    val type = doc.getString("type")
                    if (type != "group" && type != "class" && type != "news") return@mapNotNull null
                    val names = (doc.get("memberNames") as? Map<*, *>)?.mapNotNull { (key, value) ->
                        if (key is String && value is String) key to value else null
                    }?.toMap().orEmpty()
                    val members = (doc.get("members") as? List<*>)?.filterIsInstance<String>()?.map { uid -> ChatUser(uid, names[uid] ?: "Użytkownik") }.orEmpty()
                    ChatRoom(doc.id, doc.getString("title") ?: "Grupa", members, true, createdBy = doc.getString("createdBy"), kind = type)
                }.sortedBy { it.title.lowercase(Locale.forLanguageTag("pl-PL")) }
            }
        onDispose { listener.remove() }
    }

    // Rozmowy Kids: dziecko widzi tylko to, co pochodzi od zatwierdzonych przez rodzica znajomych.
    val allowedUids = contacts.map { it.uid }.toSet() + currentUser.uid
    // Uczeń (login szkolny) widzi tylko to, co pochodzi od osób z jego kontaktów; czaty klas zawsze.
    val visibleStories = when { isKid -> if (kidSettings.stories) stories.filter { it.ownerUid in allowedUids } else emptyList(); isStudent -> stories.filter { it.ownerUid in allowedUids }; else -> stories }
    val visibleServers = when { isKid -> if (kidSettings.groups) servers.filter { it.ownerUid in allowedUids } else emptyList(); isStudent -> servers.filter { it.ownerUid in allowedUids }; else -> servers }
    val visibleGroups = groups.filter { room ->
        room.kind == "class" || room.kind == "news" || when { isKid -> kidSettings.groups && room.createdBy in allowedUids; isStudent -> room.createdBy in allowedUids; else -> true }
    }.sortedBy { if (it.kind == "news") 0 else if (it.kind == "class") 1 else 2 }
    Column(Modifier.fillMaxSize().background(Ink)) {
        Row(Modifier.fillMaxWidth().background(if (isKid) Color(0xFF16222E) else Panel).padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (isKid) KidsMark(36) else BrandMark(size = 36)
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                if (isKid) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Rozmowy", color = Soft, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(" Kids", color = KidSun, fontSize = 18.sp, fontWeight = FontWeight.Black)
                } else Text("Rozmowy", color = Soft, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(currentUser.email ?: "Konto", color = Muted, fontSize = 11.sp)
            }
            IconButton(onClick = { if (!checkingUpdates) checkUpdates() }, enabled = !checkingUpdates) {
                Icon(Icons.Default.SystemUpdateAlt, contentDescription = "Sprawdź aktualizacje", tint = if (checkingUpdates) Muted else Lime)
            }
            if (onOpenPhone != null) IconButton(onClick = onOpenPhone) {
                BadgedBox(badge = { if (SipPhone.unread.isNotEmpty()) Badge(containerColor = Lime) }) {
                    Icon(Icons.Default.Dialpad, contentDescription = if (SipPhone.unread.isEmpty()) "Telefon (SIP)" else "Telefon (SIP), nowe wiadomości", tint = Lime)
                }
            }
            IconButton(onClick = onOpenMap) { Icon(Icons.Default.Map, contentDescription = "Mapa znajomych", tint = Lime) }
            IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, contentDescription = "Ustawienia", tint = Lime) }
            IconButton(onClick = onLogout) { Icon(Icons.Default.ExitToApp, contentDescription = "Wyloguj", tint = Muted) }
        }
        if (isKid) Text("Poproś o dodanie znajomego – rodzic to zatwierdzi", color = KidSky, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 20.dp, top = 10.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val accent = if (isKid) KidSky else Lime
            FilledTonalButton(
                onClick = {
                    contactLookup = ""
                    contactPicker.launch(Intent(Intent.ACTION_PICK).apply { type = ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE })
                },
                modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp),
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = Panel2, contentColor = accent)
            ) { Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Z kontaktów", fontSize = 13.sp) }
            FilledTonalButton(
                onClick = { contactLookup = ""; showAddByEmail = true },
                modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp),
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = Panel2, contentColor = accent)
            ) { Text("@", fontWeight = FontWeight.Bold); Spacer(Modifier.width(6.dp)); Text("Przez e-mail", fontSize = 13.sp) }
        }
        if (!isKid || kidSettings.groups) FilledTonalButton(
            onClick = { showCreateGroup = true },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            colors = ButtonDefaults.filledTonalButtonColors(containerColor = Panel2, contentColor = Lime)
        ) { Text("＋  Utwórz grupę") }
        if (isKid) KidStatusCard(db, currentUser.uid, currentName) else ParentRequestsCard(db, currentUser.uid)
        if (!isKid && !isStudent) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { showWriteStory = true }, modifier = Modifier.weight(1f), colors = ButtonDefaults.filledTonalButtonColors(containerColor = Panel2, contentColor = Lime)) { Text("＋ Relacja") }
            FilledTonalButton(onClick = { showCreateServer = true }, modifier = Modifier.weight(1f), colors = ButtonDefaults.filledTonalButtonColors(containerColor = Panel2, contentColor = Lime)) { Text("＋ Przestrzeń") }
        }
        if (visibleStories.isNotEmpty()) {
            Text("RELACJE · znikają po 24 h", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
            LazyColumn(Modifier.heightIn(max = 125.dp), contentPadding = PaddingValues(horizontal = 14.dp)) {
                items(visibleStories, key = { it.id }) { story ->
                    Surface(color = Panel, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Column(Modifier.padding(10.dp)) {
                            Text(story.ownerName, color = Lime, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            Text(story.text, color = Soft, fontSize = 13.sp, maxLines = 3)
                        }
                    }
                }
            }
        }
        if (visibleServers.isNotEmpty()) {
            Text("PRZESTRZENIE", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
            LazyColumn(Modifier.heightIn(max = 150.dp), contentPadding = PaddingValues(horizontal = 14.dp)) {
                items(visibleServers, key = { it.id }) { server ->
                    Surface(onClick = { onOpenServer(server) }, color = Panel, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            GroupAvatar(server.title)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(server.title, color = Soft, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                Text("${server.members.size} członków · kanały tekstowe", color = Muted, fontSize = 10.sp)
                            }
                            Text("›", color = Lime, fontSize = 23.sp)
                        }
                    }
                }
            }
        }
        if (contactLookup.isNotBlank()) Text(contactLookup, color = Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        if (visibleGroups.isNotEmpty()) {
            Text("GRUPY", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp, modifier = Modifier.padding(start = 20.dp, top = 18.dp, bottom = 7.dp))
            LazyColumn(Modifier.heightIn(max = 230.dp), contentPadding = PaddingValues(horizontal = 14.dp)) {
                items(visibleGroups, key = { it.id }) { group ->
                    Surface(onClick = { onOpenGroup(group) }, color = Panel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (group.kind == "class" || group.kind == "news") Box(Modifier.size(44.dp).clip(RoundedCornerShape(13.dp)).background(Panel2), contentAlignment = Alignment.Center) {
                                Text(if (group.kind == "news") "📣" else "📚", fontSize = 22.sp)
                            } else GroupAvatar(group.title)
                            Spacer(Modifier.width(11.dp))
                            Column(Modifier.weight(1f)) {
                                Text(group.title, color = Soft, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text(when (group.kind) { "news" -> "Ogłoszenia klasy"; "class" -> "Czat klasy · ${group.members.size} osób"; else -> "${group.members.size} uczestników" }, color = Muted, fontSize = 11.sp)
                            }
                            Text("›", color = Lime, fontSize = 24.sp)
                        }
                    }
                }
            }
        }
        Text("OSOBY", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp, modifier = Modifier.padding(start = 20.dp, top = 23.dp, bottom = 10.dp))
        if (error.isNotBlank()) Text(error, color = Error, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp))
        if (contacts.isEmpty() && error.isBlank()) {
            Column(Modifier.fillMaxWidth().weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(Icons.Default.PersonAdd, contentDescription = null, tint = Lime, modifier = Modifier.size(32.dp))
                Spacer(Modifier.height(12.dp))
                Text(if (isKid) "Tu pojawią się Twoi znajomi" else "Tu pojawią się inni użytkownicy", color = Soft, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(5.dp))
                Text(if (isKid) "Poproś o dodanie znajomego – rodzic zatwierdzi to w swoim telefonie." else "Załóż drugie konto na innym telefonie, aby przetestować czat.", color = Muted, fontSize = 12.sp)
            }
        } else {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)) {
                items(contacts, key = { it.uid }) { person ->
                    Surface(
                        onClick = { if (!opening) { opening = true; onOpenChat(person); opening = false } },
                        color = Panel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)
                    ) {
                        Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                            UserAvatar(person.name)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(person.name, color = Soft, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text("Rozpocznij prywatną rozmowę", color = Muted, fontSize = 11.sp)
                            }
                            Text("›", color = Lime, fontSize = 24.sp)
                        }
                    }
                }
            }
        }
        Text("Wiadomości synchronizują się przez Internet", color = Muted, fontSize = 10.sp, modifier = Modifier.align(Alignment.CenterHorizontally).padding(14.dp))
    }
    pendingUpdate?.let { available ->
        AlertDialog(
            onDismissRequest = { pendingUpdate = null },
            title = { Text("Dostępna aktualizacja ${available.versionName}") },
            text = { Text(listOf(available.releaseNotes, updateStatus).filter { it.isNotBlank() }.joinToString("\n\n")) },
            confirmButton = {
                Button(onClick = { downloadAndInstallUpdate(context, available) { updateStatus = it } }, colors = ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Ink)) {
                    Text(if (updateStatus.startsWith("Pobieram")) "Pobieranie…" else "Pobierz i zainstaluj")
                }
            },
            dismissButton = { TextButton(onClick = { pendingUpdate = null }) { Text("Później") } }
        )
    }
    if (showCreateGroup) CreateGroupDialog(
        contacts = contacts,
        currentUser = currentUser,
        currentName = currentName,
        db = db,
        onDismiss = { showCreateGroup = false },
        onCreated = { room -> showCreateGroup = false; onOpenGroup(room) }
    )
    if (showCreateServer) CreateServerDialog(
        contacts, currentUser, currentName, db,
        onDismiss = { showCreateServer = false },
        onCreated = { server -> showCreateServer = false; onOpenServer(server) }
    )
    if (showAddByEmail) {
        var email by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddByEmail = false },
            title = { Text(if (isKid) "Poproś o znajomego" else if (isStudent) "Dodaj kogoś ze szkoły" else "Dodaj przez e-mail") },
            text = {
                Column {
                    Text(if (isKid) "Wpisz e-mail kolegi lub koleżanki. Rodzic dostanie prośbę o zgodę."
                        else if (isStudent) "Wpisz login szkolny kolegi lub nauczyciela, np. jan.kowalski."
                        else "Wpisz adres e-mail, którym ta osoba loguje się do Rozmów.", color = Muted, fontSize = 12.sp)
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(value = email, onValueChange = { email = it.take(100) }, singleLine = true, label = { Text(if (isStudent) "Login szkolny" else "Adres e-mail") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = email.isNotBlank(), onClick = { showAddByEmail = false; addByEmail(email) }) {
                    Text(if (isKid) "Wyślij prośbę" else "Dodaj", color = Lime)
                }
            },
            dismissButton = { TextButton(onClick = { showAddByEmail = false }) { Text("Anuluj") } }
        )
    }
    if (showWriteStory) WriteStoryDialog(
        currentUser, currentName, db,
        onDismiss = { showWriteStory = false },
        onCreated = { showWriteStory = false }
    )
}

@Composable
private fun WriteStoryDialog(currentUser: FirebaseUser, currentName: String, db: FirebaseFirestore, onDismiss: () -> Unit, onCreated: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Nowa relacja") },
        text = {
            Column {
                OutlinedTextField(text, { text = it.take(500) }, label = { Text("Co u Ciebie?") }, minLines = 3, maxLines = 5, modifier = Modifier.fillMaxWidth())
                Text("Relacja tekstowa widoczna dla użytkowników aplikacji. Znika po 24 godzinach.", color = Muted, fontSize = 11.sp)
                if (error.isNotBlank()) Text(error, color = Error, fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && text.isNotBlank(), onClick = {
                busy = true
                val expiry = com.google.firebase.Timestamp(java.util.Date(System.currentTimeMillis() + 24 * 60 * 60 * 1000L))
                db.collection("stories").add(mapOf(
                    "ownerUid" to currentUser.uid,
                    "ownerName" to currentName,
                    "text" to text.trim(),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "expiresAt" to expiry
                )).addOnSuccessListener { onCreated() }.addOnFailureListener {
                    busy = false
                    error = "Nie udało się opublikować relacji. Sprawdź połączenie."
                }
            }) { Text(if (busy) "Publikowanie…" else "Opublikuj", color = Lime) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Anuluj") } }
    )
}

@Composable
private fun CreateServerDialog(contacts: List<ChatUser>, currentUser: FirebaseUser, currentName: String, db: FirebaseFirestore, onDismiss: () -> Unit, onCreated: (ChatServer) -> Unit) {
    var title by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Nowa przestrzeń") },
        text = {
            Column {
                OutlinedTextField(title, { title = it.take(50) }, label = { Text("Nazwa przestrzeni") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Członkowie", color = Muted, fontSize = 12.sp)
                Column(Modifier.heightIn(max = 230.dp).verticalScroll(rememberScrollState())) {
                    contacts.forEach { person -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(person.uid in selected, { checked -> selected = if (checked) selected + person.uid else selected - person.uid })
                        Text(person.name, color = Soft)
                    } }
                }
                if (error.isNotBlank()) Text(error, color = Error, fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && title.isNotBlank() && selected.isNotEmpty(), onClick = {
                busy = true
                val members = (listOf(ChatUser(currentUser.uid, currentName)) + contacts.filter { it.uid in selected }).distinctBy { it.uid }
                val names = members.associate { it.uid to it.name }
                val ref = db.collection("servers").document()
                ref.set(mapOf("name" to title.trim(), "ownerUid" to currentUser.uid, "members" to members.map { it.uid }, "memberNames" to names, "createdAt" to FieldValue.serverTimestamp()))
                    .addOnSuccessListener {
                        ref.collection("channels").document("general").set(mapOf("name" to "ogólny", "createdBy" to currentUser.uid, "createdAt" to FieldValue.serverTimestamp()))
                            .addOnSuccessListener { onCreated(ChatServer(ref.id, title.trim(), members, currentUser.uid)) }
                            .addOnFailureListener { busy = false; error = "Przestrzeń jest utworzona, ale nie udało się dodać kanału." }
                    }
                    .addOnFailureListener { busy = false; error = "Nie udało się utworzyć przestrzeni. Sprawdź reguły bazy." }
            }) { Text(if (busy) "Tworzenie…" else "Utwórz", color = Lime) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Anuluj") } }
    )
}

@Composable
private fun ServerChannelsScreen(db: FirebaseFirestore, server: ChatServer, currentUser: FirebaseUser, onBack: () -> Unit, onOpenChannel: (ChatChannel) -> Unit) {
    var channels by remember(server.id) { mutableStateOf(emptyList<ChatChannel>()) }
    var showCreate by remember { mutableStateOf(false) }
    DisposableEffect(server.id) {
        val listener = db.collection("servers").document(server.id).collection("channels")
            .addSnapshotListener { snapshot, _ ->
                if (snapshot != null) channels = snapshot.documents.mapNotNull { doc ->
                    val name = doc.getString("name") ?: return@mapNotNull null
                    ChatChannel(doc.id, name, server)
                }.sortedBy { it.name }
            }
        onDispose { listener.remove() }
    }
    Column(Modifier.fillMaxSize().background(Ink)) {
        Row(Modifier.fillMaxWidth().background(Panel).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Wróć", tint = Soft) }
            Column(Modifier.weight(1f)) {
                Text(server.title, color = Soft, fontWeight = FontWeight.Bold)
                Text("Przestrzeń · ${server.members.size} członków", color = Muted, fontSize = 11.sp)
            }
            if (server.ownerUid == currentUser.uid) TextButton(onClick = { showCreate = true }) { Text("＋ Kanał", color = Lime) }
        }
        Text("KANAŁY TEKSTOWE", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(18.dp))
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp)) {
            items(channels, key = { it.id }) { channel ->
                Surface(onClick = { onOpenChannel(channel) }, color = Panel, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text("#  ${channel.name}", color = Soft, modifier = Modifier.padding(15.dp), fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Text("Członkowie: ${server.members.joinToString { it.name }}", color = Muted, fontSize = 11.sp, modifier = Modifier.padding(16.dp))
    }
    if (showCreate) {
        var channelName by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!busy) showCreate = false },
            title = { Text("Dodaj kanał") },
            text = { OutlinedTextField(channelName, { channelName = it.take(32).lowercase().replace(" ", "-") }, label = { Text("Nazwa kanału") }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = channelName.isNotBlank() && !busy, onClick = {
                    busy = true
                    db.collection("servers").document(server.id).collection("channels").add(mapOf("name" to channelName.trim(), "createdBy" to currentUser.uid, "createdAt" to FieldValue.serverTimestamp()))
                        .addOnSuccessListener { showCreate = false }.addOnFailureListener { busy = false }
                }) { Text("Utwórz", color = Lime) }
            },
            dismissButton = { TextButton(onClick = { showCreate = false }) { Text("Anuluj") } }
        )
    }
}

@Composable
private fun CreateGroupDialog(
    contacts: List<ChatUser>,
    currentUser: FirebaseUser,
    currentName: String,
    db: FirebaseFirestore,
    onDismiss: () -> Unit,
    onCreated: (ChatRoom) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Nowa grupa") },
        text = {
            Column {
                OutlinedTextField(value = title, onValueChange = { title = it.take(40) }, label = { Text("Nazwa grupy") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Text("Wybierz osoby", color = Muted, fontSize = 12.sp)
                Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                    contacts.forEach { person ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = person.uid in selected, onCheckedChange = { checked ->
                                selected = if (checked) selected + person.uid else selected - person.uid
                            })
                            Text(person.name, color = Soft, modifier = Modifier.weight(1f))
                        }
                    }
                }
                if (error.isNotBlank()) Text(error, color = Error, fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && title.trim().isNotEmpty() && selected.isNotEmpty(), onClick = {
                busy = true
                error = ""
                val me = ChatUser(currentUser.uid, currentName)
                val members = (listOf(me) + contacts.filter { it.uid in selected }).distinctBy { it.uid }
                val names = members.associate { it.uid to it.name }
                val chatRef = db.collection("chats").document()
                chatRef.set(mapOf(
                    "type" to "group",
                    "title" to title.trim(),
                    "members" to members.map { it.uid },
                    "memberNames" to names,
                    "createdBy" to currentUser.uid,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )).addOnSuccessListener {
                    onCreated(ChatRoom(chatRef.id, title.trim(), members, true))
                }.addOnFailureListener {
                    busy = false
                    error = "Nie udało się utworzyć grupy. Sprawdź połączenie i reguły bazy."
                }
            }) { Text(if (busy) "Tworzenie…" else "Utwórz", color = Lime) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Anuluj") } }
    )
}

@Composable
private fun DirectChatScreen(db: FirebaseFirestore, room: ChatRoom, currentUser: FirebaseUser, callsAllowed: Boolean = true, onBack: () -> Unit, onStartCall: (Boolean) -> Unit) {
    val chatId = room.id
    val messageCollection = remember(room.id, room.serverId, room.channelId) {
        if (room.serverId != null && room.channelId != null) db.collection("servers").document(room.serverId).collection("channels").document(room.channelId).collection("messages")
        else db.collection("chats").document(room.id).collection("messages")
    }
    val otherUser = room.members.firstOrNull { it.uid != currentUser.uid } ?: ChatUser("", room.title)
    var messages by remember(chatId) { mutableStateOf(emptyList<ChatMessage>()) }
    var draft by remember { mutableStateOf("") }
    var replyingTo by remember { mutableStateOf<ChatMessage?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val schoolChat = room.kind == "class" || room.kind == "news"
    var teachers by remember(chatId) { mutableStateOf(emptyList<String>()) }
    var muted by remember(chatId) { mutableStateOf(emptyList<String>()) }
    DisposableEffect(chatId, schoolChat) {
        if (!schoolChat) return@DisposableEffect onDispose { }
        val listener = db.collection("chats").document(chatId).addSnapshotListener { doc, _ ->
            teachers = (doc?.get("teachers") as? List<*>)?.filterIsInstance<String>().orEmpty()
            muted = (doc?.get("muted") as? List<*>)?.filterIsInstance<String>().orEmpty()
        }
        onDispose { listener.remove() }
    }
    val amTeacher = currentUser.uid in teachers
    val blockedNote = when {
        room.kind == "news" && !amTeacher -> "W ogłoszeniach piszą tylko nauczyciele."
        schoolChat && currentUser.uid in muted -> "Nauczyciel wyciszył Cię w tym czacie – możesz czytać, ale nie pisać."
        else -> null
    }

    DisposableEffect(chatId) {
        val listener = messageCollection
            .orderBy("createdAt", Query.Direction.ASCENDING).limitToLast(100)
            .addSnapshotListener { snapshot, exception ->
                if (exception != null) status = "Nie można pobrać wiadomości. Sprawdź reguły Firestore."
                else if (snapshot != null) {
                    messages = snapshot.documents.mapNotNull { doc ->
                        val text = doc.getString("text") ?: return@mapNotNull null
                        val reactions = (doc.get("reactions") as? Map<*, *>)?.mapNotNull { (uid, emoji) ->
                            if (uid is String && emoji is String) uid to emoji else null
                        }?.toMap().orEmpty()
                        ChatMessage(doc.id, doc.getString("senderId") ?: "", text, doc.getTimestamp("createdAt")?.toDate()?.time ?: System.currentTimeMillis(), doc.getString("replyToText"), doc.getString("replyToSender"), reactions)
                    }
                    status = ""
                }
            }
        onDispose { listener.remove() }
    }

    Column(Modifier.fillMaxSize().background(Ink).imePadding()) {
        Row(Modifier.fillMaxWidth().background(Panel).padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Wróć", tint = Soft) }
            if (room.isGroup) GroupAvatar(room.title, 36) else UserAvatar(otherUser.name, size = 36)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(room.title, color = Soft, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(when { room.kind == "news" -> "Ogłoszenia klasy"; room.kind == "class" -> "Czat klasy"; room.isGroup -> "Grupa · ${room.members.size} uczestników"; else -> "Prywatna rozmowa" }, color = Muted, fontSize = 10.sp)
            }
            if (room.serverId == null && callsAllowed && !schoolChat) {
                IconButton(onClick = { onStartCall(false) }) { Icon(Icons.Default.Call, contentDescription = "Rozmowa głosowa", tint = Lime) }
                IconButton(onClick = { onStartCall(true) }) { Icon(Icons.Default.Videocam, contentDescription = "Rozmowa wideo", tint = Lime) }
            }
        }
        if (status.isNotBlank()) Text(status, color = Error, fontSize = 11.sp, modifier = Modifier.padding(12.dp))
        if (messages.isEmpty() && status.isBlank()) {
            Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text("To początek rozmowy z ${otherUser.name}.", color = Muted, fontSize = 13.sp)
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp), reverseLayout = false) {
                items(messages, key = { it.id }) { message ->
                    val author = room.members.firstOrNull { it.uid == message.senderId }?.name ?: "Użytkownik"
                    MessageBubble(
                        message,
                        mine = message.senderId == currentUser.uid,
                        ownName = if (message.senderId == currentUser.uid) "Ty" else author,
                        myReaction = message.reactions[currentUser.uid],
                        onReply = { replyingTo = it },
                        onDelete = if (schoolChat && amTeacher) { m -> messageCollection.document(m.id).delete().addOnFailureListener { status = "Nie udało się usunąć wiadomości." } } else null,
                        onReact = { emoji ->
                            val updated = message.reactions.toMutableMap()
                            if (updated[currentUser.uid] == emoji) updated.remove(currentUser.uid) else updated[currentUser.uid] = emoji
                            messageCollection.document(message.id)
                                .update("reactions", updated)
                        }
                    )
                }
            }
        }
        if (blockedNote != null) Text(blockedNote, color = Muted, fontSize = 12.sp, modifier = Modifier.fillMaxWidth().background(Panel).padding(16.dp))
        else Column(Modifier.fillMaxWidth().background(Panel).padding(10.dp)) {
            replyingTo?.let { reply ->
                Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Odpowiedź dla ${room.members.firstOrNull { it.uid == reply.senderId }?.name ?: "Użytkownika"}", color = Lime, fontSize = 11.sp)
                        Text(reply.text.take(100), color = Muted, fontSize = 11.sp, maxLines = 1)
                    }
                    TextButton(onClick = { replyingTo = null }) { Text("Anuluj", color = Muted) }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = draft, onValueChange = { draft = it.take(2000) }, modifier = Modifier.weight(1f),
                placeholder = { Text("Napisz wiadomość…", color = Muted) }, maxLines = 4,
                shape = RoundedCornerShape(14.dp)
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = {
                    val text = draft.trim()
                    if (text.isNotEmpty() && !busy) {
                        busy = true; status = ""
                        val payload = mutableMapOf<String, Any>(
                            "senderId" to currentUser.uid,
                            "text" to text,
                            "createdAt" to FieldValue.serverTimestamp()
                        )
                        replyingTo?.let { reply ->
                            payload["replyToText"] = reply.text.take(200)
                            payload["replyToSender"] = room.members.firstOrNull { it.uid == reply.senderId }?.name ?: "Użytkownik"
                        }
                        messageCollection.add(payload).addOnSuccessListener {
                            draft = ""
                            replyingTo = null
                            if (room.serverId == null) db.collection("chats").document(chatId).set(mapOf("updatedAt" to FieldValue.serverTimestamp()), SetOptions.merge())
                            busy = false
                        }.addOnFailureListener { error ->
                            status = "Nie wysłano wiadomości: ${error.localizedMessage ?: "sprawdź połączenie"}"
                            busy = false
                        }
                    }
                },
                enabled = draft.isNotBlank() && !busy,
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Lime, contentColor = Ink)
            ) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Wyślij") }
            }
        }
    }
}

@Composable
private fun CallScreen(db: FirebaseFirestore, currentUser: FirebaseUser, route: CallRoute, onHangup: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var status by remember(route.id) { mutableStateOf(if (route.incoming) "Połączenie przychodzące" else "Przygotowuję rozmowę…") }
    var accepted by remember(route.id) { mutableStateOf(!route.incoming) }
    var localVideo by remember(route.id) { mutableStateOf<org.webrtc.VideoTrack?>(null) }
    var remoteVideo by remember(route.id) { mutableStateOf<org.webrtc.VideoTrack?>(null) }
    var muted by remember(route.id) { mutableStateOf(false) }
    var speaker by remember(route.id) { mutableStateOf(route.video) }
    var cameraOn by remember(route.id) { mutableStateOf(true) }
    val call = remember(route.id) {
        WebRtcCall(context, db, route, currentUser,
            onState = { status = it; if (it.startsWith("Rozmowa zakończona przez rozmówcę")) onHangup() },
            onRemoteVideo = { remoteVideo = it })
    }
    val permissionLauncher = rememberLauncherForActivityResult(RequestMultiplePermissions()) { result ->
        val required = if (route.video) listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA) else listOf(Manifest.permission.RECORD_AUDIO)
        if (required.all { result[it] == true || ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) {
            if (route.incoming) call.acceptIncoming() else call.startOutgoing()
            accepted = true
        } else status = "Zezwól na mikrofon${if (route.video) " i kamerę" else ""}, aby rozpocząć rozmowę."
    }
    fun requestAndStart() {
        val permissions = if (route.video) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA) else arrayOf(Manifest.permission.RECORD_AUDIO)
        val missing = permissions.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) {
            if (route.incoming) call.acceptIncoming() else call.startOutgoing()
            accepted = true
        } else permissionLauncher.launch(missing.toTypedArray())
    }

    LaunchedEffect(route.id) {
        if (!route.incoming) requestAndStart()
    }
    DisposableEffect(route.id) {
        onDispose { call.hangup() }
    }

    Column(Modifier.fillMaxSize().background(Ink), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().background(Panel).padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (route.video) "Rozmowa wideo" else "Rozmowa głosowa", color = Soft, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(route.peerName, color = Muted, fontSize = 12.sp)
            }
            if (route.video) Icon(Icons.Default.Videocam, contentDescription = null, tint = Lime)
            else Icon(Icons.Default.Call, contentDescription = null, tint = Lime)
        }
        if (route.video && accepted) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(18.dp)).background(Panel2)) {
                if (remoteVideo != null) {
                    VideoTrackView(remoteVideo!!, call.egl.eglBaseContext, Modifier.fillMaxSize())
                } else Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    UserAvatar(route.peerName, 76)
                    Spacer(Modifier.height(12.dp))
                    Text(status, color = Soft)
                }
                if (localVideo != null) {
                    VideoTrackView(localVideo!!, call.egl.eglBaseContext, Modifier.align(Alignment.TopEnd).padding(12.dp).size(width = 116.dp, height = 172.dp).clip(RoundedCornerShape(14.dp)))
                }
            }
        } else {
            Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                UserAvatar(route.peerName, 90)
                Spacer(Modifier.height(18.dp))
                Text(route.peerName, color = Soft, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(status, color = Muted, fontSize = 14.sp)
            }
        }
        Row(Modifier.fillMaxWidth().background(Panel).padding(18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            if (route.incoming && !accepted) {
                FilledTonalButton(onClick = { call.decline(); onHangup() }) { Text("Odrzuć") }
                Button(onClick = { requestAndStart() }, colors = ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Ink)) { Text("Odbierz") }
            } else {
                FilledTonalButton(onClick = { muted = !muted; call.setMuted(muted) }) { Text(if (muted) "Włącz mikrofon" else "Wycisz") }
                FilledTonalButton(onClick = { speaker = call.toggleSpeaker() }) { Text(if (speaker) "Głośnik wł." else "Głośnik") }
                if (route.video) FilledTonalButton(onClick = { cameraOn = call.toggleCamera() }) { Text(if (cameraOn) "Kamera wł." else "Kamera") }
                Button(onClick = { call.hangup(); onHangup() }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB63F39), contentColor = Color.White)) { Text("Zakończ") }
            }
        }
    }
    LaunchedEffect(status, accepted) { if (accepted) localVideo = call.localVideoTrack() }
}

@Composable
private fun GroupCallScreen(db: FirebaseFirestore, currentUser: FirebaseUser, myName: String, route: GroupCallRoute, onLeave: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var status by remember(route.chatId) { mutableStateOf("Przygotowuję rozmowę…") }
    var peers by remember(route.chatId) { mutableStateOf(emptyList<GroupCallPeer>()) }
    var started by remember(route.chatId) { mutableStateOf(false) }
    var muted by remember { mutableStateOf(false) }
    var cameraOn by remember { mutableStateOf(true) }
    var speaker by remember { mutableStateOf(true) }
    val call = remember(route.chatId) {
        GroupCall(context, db, route.chatId, route.title, route.members, currentUser, myName, route.video,
            onPeers = { peers = it }, onStatus = { status = it })
    }
    val permissions = if (route.video) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA) else arrayOf(Manifest.permission.RECORD_AUDIO)
    val launcher = rememberLauncherForActivityResult(RequestMultiplePermissions()) { result ->
        if (permissions.all { result[it] == true || ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) { started = true; call.join() }
        else status = "Zezwól na mikrofon${if (route.video) " i kamerę" else ""}, aby dołączyć."
    }
    LaunchedEffect(route.chatId) {
        val missing = permissions.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) { started = true; call.join() } else launcher.launch(missing.toTypedArray())
    }
    DisposableEffect(route.chatId) { onDispose { call.leave() } }

    Column(Modifier.fillMaxSize().background(Ink)) {
        Row(Modifier.fillMaxWidth().background(Panel).padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(route.title, color = Soft, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text("${if (route.video) "Wideo" else "Głosowa"} · ${peers.size + 1} os. · $status", color = Muted, fontSize = 12.sp, maxLines = 1)
            }
            GroupAvatar(route.title, 36)
        }
        val tiles = listOf<GroupCallPeer?>(null) + peers
        val columns = if (tiles.size <= 2) 1 else 2
        Column(Modifier.weight(1f).fillMaxWidth().padding(8.dp)) {
            tiles.chunked(columns).forEach { row ->
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    row.forEach { peer ->
                        Box(Modifier.weight(1f).fillMaxHeight().padding(4.dp).clip(RoundedCornerShape(16.dp)).background(Panel2)) {
                            val track = if (peer == null) call.localVideo.takeIf { started && route.video && cameraOn } else peer.video
                            if (track != null) VideoTrackView(track, call.egl.eglBaseContext, Modifier.fillMaxSize())
                            else Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                                UserAvatar(peer?.name ?: myName, 64)
                            }
                            Text(
                                if (peer == null) "Ty${if (muted) " · wyciszony" else ""}" else "${peer.name} · ${peer.state}",
                                color = Soft, fontSize = 11.sp,
                                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Ink.copy(alpha = 0.7f)).padding(horizontal = 7.dp, vertical = 3.dp)
                            )
                        }
                    }
                    if (row.size < columns) Spacer(Modifier.weight(1f))
                }
            }
        }
        if (peers.isEmpty() && started) Text("Czekamy, aż ktoś dołączy… Pozostali dostaną zaproszenie w aplikacji.", color = Muted, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally).padding(8.dp))
        Row(Modifier.fillMaxWidth().background(Panel).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
            FilledTonalButton(onClick = { muted = !muted; call.setMuted(muted) }) { Text(if (muted) "Włącz mikr." else "Wycisz") }
            FilledTonalButton(onClick = { speaker = call.toggleSpeaker() }) { Text(if (speaker) "Głośnik wł." else "Głośnik") }
            if (route.video) FilledTonalButton(onClick = { cameraOn = !cameraOn; call.setCamera(cameraOn) }) { Text(if (cameraOn) "Kamera wł." else "Kamera") }
            Button(onClick = { onLeave() }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB63F39), contentColor = Color.White)) { Text("Rozłącz") }
        }
    }
}

@Composable
private fun VideoTrackView(track: org.webrtc.VideoTrack, eglContext: org.webrtc.EglBase.Context, modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { view -> SurfaceViewRenderer(view).apply { init(eglContext, null); setEnableHardwareScaler(true); track.addSink(this) } },
        update = { view -> track.addSink(view) },
        onRelease = { view -> track.removeSink(view); view.release() }
    )
}

@Composable
private fun MessageBubble(message: ChatMessage, mine: Boolean, ownName: String, myReaction: String?, onReply: (ChatMessage) -> Unit, onReact: (String) -> Unit, onDelete: ((ChatMessage) -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        Column(Modifier.widthIn(max = 300.dp), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(ownName, color = if (mine) Lime else Soft, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(7.dp))
                Text(formatTime(message.sentAt), color = Muted, fontSize = 9.sp)
            }
            Spacer(Modifier.height(3.dp))
            if (message.replyToText != null) {
                Column(Modifier.widthIn(max = 280.dp).clip(RoundedCornerShape(8.dp)).background(if (mine) Color(0xFF9CD584) else Panel2).padding(horizontal = 9.dp, vertical = 6.dp)) {
                    Text("${message.replyToSender ?: "Odpowiedź"}", color = if (mine) Ink else Lime, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    Text(message.replyToText, color = if (mine) Ink else Muted, fontSize = 11.sp, maxLines = 2)
                }
                Spacer(Modifier.height(3.dp))
            }
            Text(
                message.text, color = if (mine) Color(0xFF172015) else Soft, fontSize = 14.sp, lineHeight = 20.sp,
                modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(if (mine) Lime else Panel).padding(horizontal = 13.dp, vertical = 10.dp)
            )
            Row {
                TextButton(onClick = { onReply(message) }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp), modifier = Modifier.height(26.dp)) {
                    Text("Odpowiedz", color = Muted, fontSize = 10.sp)
                }
                if (onDelete != null) TextButton(onClick = { onDelete(message) }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp), modifier = Modifier.height(26.dp)) {
                    Text("Usuń", color = Error, fontSize = 10.sp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                listOf("👍", "❤️", "😂", "😮").forEach { emoji ->
                    val count = message.reactions.values.count { it == emoji }
                    TextButton(
                        onClick = { onReact(emoji) },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp),
                        colors = if (myReaction == emoji) ButtonDefaults.textButtonColors(containerColor = Panel2) else ButtonDefaults.textButtonColors()
                    ) { Text(if (count > 0) "$emoji $count" else emoji, fontSize = 11.sp) }
                }
            }
        }
    }
}

@Composable
private fun BrandMark(size: Int = 44) {
    Box(Modifier.size(size.dp).clip(RoundedCornerShape(13.dp)).background(Lime), contentAlignment = Alignment.Center) {
        Text("r.", color = Ink, fontSize = (size / 1.8).sp, fontWeight = FontWeight.ExtraBold)
    }
}

@Composable
private fun UserAvatar(name: String, size: Int = 44) {
    val palette = listOf(Color(0xFF806B5D), Color(0xFF627C8B), Color(0xFF776488), Color(0xFF67806B), Color(0xFF8C784F))
    val color = palette[(name.firstOrNull()?.code ?: 0) % palette.size]
    Box(Modifier.size(size.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
        Text(name.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size / 2.8).sp)
    }
}

@Composable
private fun GroupAvatar(name: String, size: Int = 44) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(Color(0xFF435A43)), contentAlignment = Alignment.Center) {
        Text("👥", fontSize = (size / 2.8).sp)
    }
}

private fun formatTime(time: Long): String = SimpleDateFormat("HH:mm", Locale.forLanguageTag("pl-PL")).format(Date(time))

internal fun normalizePhone(value: String): String {
    val trimmed = value.trim()
    val digits = trimmed.filter(Char::isDigit)
    return when {
        trimmed.startsWith("+") -> "+$digits"
        digits.length == 9 -> "+48$digits"
        digits.startsWith("48") && digits.length == 11 -> "+$digits"
        digits.startsWith("0048") && digits.length == 13 -> "+${digits.drop(2)}"
        else -> digits
    }
}

internal fun friendlyAuthError(message: String?): String {
    val text = message?.lowercase(Locale.ROOT).orEmpty()
    return when {
        "no user record" in text || "user not found" in text -> "Nie znaleziono konta z tym adresem e-mail."
        "password is invalid" in text || "wrong password" in text || "invalid credential" in text -> "E-mail lub hasło są nieprawidłowe."
        "email address is already in use" in text -> "Konto z tym adresem już istnieje. Zaloguj się."
        "badly formatted" in text || "invalid email" in text -> "Wpisz poprawny adres e-mail."
        "network" in text -> "Brak połączenia z Internetem."
        else -> message ?: "Nie udało się zalogować. Spróbuj ponownie."
    }
}
