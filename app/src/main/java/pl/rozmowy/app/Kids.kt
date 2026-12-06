package pl.rozmowy.app

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore

/*
 * Rozmowy Kids – konto dla dziecka z kontrolą rodzicielską.
 *
 * Zakładanie: rodzic loguje się swoim kontem Rozmowy (w osobnej, tymczasowej sesji Firebase),
 * ustawia kontrolę rodzicielską i od razu zatwierdza konto dziecka.
 *
 * kidLinks/{kidUid}      – powiązanie dziecka z rodzicem (zatwierdza rodzic)
 * kidSettings/{kidUid}   – kontrola rodzicielska (zmienia tylko rodzic)
 * kidRequests/{kid_uid}  – prośba dziecka o dodanie znajomego (decyduje rodzic)
 * Reguły Firestore pilnują, żeby dziecko nie dodało nikogo samo, a obcy nie mogli do niego pisać ani dzwonić.
 */

internal val KidSky = Color(0xFF8FD3FF)
internal val KidSun = Color(0xFFFFD66B)
private val KidPink = Color(0xFFFF7EB9)
private val KidViolet = Color(0xFF9B7BFF)
private val KidPanel = Color(0xFF1A2430)
private val KidPanel2 = Color(0xFF243243)
private val KidText = Color(0xFFE9F2FA)
private val KidMuted = Color(0xFF9DB0C2)
private val KidInk = Color(0xFF0E1620)
private val KidError = Color(0xFFFF9E91)

data class KidLink(val kidUid: String, val kidName: String, val parentUid: String, val parentName: String, val status: String)
data class KidRequest(val id: String, val kidUid: String, val kidName: String, val targetUid: String, val targetName: String, val status: String)

/** Kontrola rodzicielska. Nowych znajomych zawsze zatwierdza rodzic – tego nie da się wyłączyć. */
data class KidSettings(
    val calls: Boolean = true,
    val groups: Boolean = true,
    val stories: Boolean = true,
    val desktop: Boolean = false,
    val location: String = "parent" // off | parent | friends
) {
    fun toMap() = mapOf("calls" to calls, "groups" to groups, "stories" to stories, "desktop" to desktop, "location" to location, "updatedAt" to FieldValue.serverTimestamp())
    companion object {
        fun from(doc: DocumentSnapshot?): KidSettings? = if (doc == null || !doc.exists()) null else KidSettings(
            calls = doc.getBoolean("calls") ?: true,
            groups = doc.getBoolean("groups") ?: true,
            stories = doc.getBoolean("stories") ?: true,
            desktop = doc.getBoolean("desktop") ?: false,
            location = doc.getString("location")?.takeIf { it in listOf("off", "parent", "friends") } ?: "parent"
        )
    }
}

private fun FirebaseFirestore.kidLink(kidUid: String) = collection("kidLinks").document(kidUid)
private fun FirebaseFirestore.kidSettings(kidUid: String) = collection("kidSettings").document(kidUid)

// ---------- Logo „r.” w wersji Kids ----------

@Composable
fun KidsMark(size: Int = 44) {
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape((size * 0.3).dp))
            .background(Brush.linearGradient(listOf(Color(0xFF5EC8FF), KidViolet, KidPink))),
        contentAlignment = Alignment.Center
    ) {
        Text(buildAnnotatedString {
            withStyle(SpanStyle(color = Color.White)) { append("r") }
            withStyle(SpanStyle(color = KidSun)) { append(".") }
        }, fontSize = (size / 1.7).sp, fontWeight = FontWeight.Black)
        Text("✦", color = Color(0xFFFFF3B0), fontSize = (size / 4.5).sp, modifier = Modifier.align(Alignment.TopEnd).padding(top = (size / 10).dp, end = (size / 9).dp))
    }
}

// ---------- Tymczasowa sesja rodzica ----------

class ParentSession(val auth: FirebaseAuth, val db: FirebaseFirestore, val uid: String, val name: String) {
    fun signOut() = auth.signOut()
}

/** Loguje rodzica w osobnej instancji Firebase, więc nie wylogowuje nikogo na tym telefonie. */
fun parentSignIn(context: Context, email: String, password: String, onResult: (ParentSession?, String) -> Unit) {
    val app = FirebaseApp.getApps(context).firstOrNull { it.name == "rozmowy-parent" }
        ?: FirebaseApp.initializeApp(context, FirebaseApp.getInstance().options, "rozmowy-parent")
    val auth = FirebaseAuth.getInstance(app)
    val db = FirebaseFirestore.getInstance(app)
    auth.signInWithEmailAndPassword(email.trim(), password).addOnCompleteListener { result ->
        val uid = result.result?.user?.uid
        if (!result.isSuccessful || uid == null) { onResult(null, friendlyAuthError(result.exception?.message)); return@addOnCompleteListener }
        db.collection("users").document(uid).get().addOnSuccessListener { profile ->
            when {
                !profile.exists() -> { auth.signOut(); onResult(null, "To konto nie ma jeszcze profilu w Rozmowach.") }
                profile.getBoolean("kid") == true -> { auth.signOut(); onResult(null, "To jest konto dziecka. Zaloguj się kontem rodzica.") }
                else -> onResult(ParentSession(auth, db, uid, profile.getString("displayName") ?: "Rodzic"), "")
            }
        }.addOnFailureListener { auth.signOut(); onResult(null, "Nie udało się sprawdzić konta rodzica. Sprawdź internet.") }
    }
}

/** Rodzic (w swojej sesji) zatwierdza czekające powiązanie, zapisuje kontrolę rodzicielską i dodaje się z dzieckiem do kontaktów. */
private fun approveAsParent(parent: ParentSession, kidUid: String, settings: KidSettings, onResult: (Boolean) -> Unit) {
    val db = parent.db
    val now = FieldValue.serverTimestamp()
    db.runBatch { batch ->
        batch.update(db.kidLink(kidUid), mapOf("status" to "approved", "approvedAt" to now))
        batch.set(db.kidSettings(kidUid), settings.toMap())
        batch.set(db.collection("users").document(kidUid).collection("contacts").document(parent.uid), mapOf("createdAt" to now))
        batch.set(db.collection("users").document(parent.uid).collection("contacts").document(kidUid), mapOf("createdAt" to now))
    }.addOnCompleteListener { onResult(it.isSuccessful); parent.signOut() }
}

/** Dziecko (zalogowane na tym telefonie) tworzy prośbę o powiązanie, a rodzic od razu ją zatwierdza. */
private fun linkAndApprove(db: FirebaseFirestore, kidUid: String, kidName: String, parent: ParentSession, settings: KidSettings, onResult: (String) -> Unit) {
    val ref = db.kidLink(kidUid)
    ref.delete().continueWithTask {
        ref.set(mapOf(
            "kidUid" to kidUid, "kidName" to kidName.take(32), "parentUid" to parent.uid, "parentName" to parent.name.take(32),
            "status" to "pending", "createdAt" to FieldValue.serverTimestamp()
        ))
    }.addOnSuccessListener {
        approveAsParent(parent, kidUid, settings) { ok ->
            onResult(if (ok) "Gotowe! Konto $kidName jest połączone z kontem ${parent.name}." else "Nie udało się zatwierdzić konta. Rodzic może spróbować ponownie na ekranie dziecka.")
        }
    }.addOnFailureListener { parent.signOut(); onResult("Nie udało się połączyć konta z rodzicem. Sprawdź internet.") }
}

private fun createKidAccount(
    context: Context, auth: FirebaseAuth, db: FirebaseFirestore, parent: ParentSession,
    name: String, phone: String, email: String, password: String, settings: KidSettings, onError: (String) -> Unit
) {
    val appContext = context.applicationContext
    auth.createUserWithEmailAndPassword(email.trim(), password).addOnCompleteListener { result ->
        val uid = result.result?.user?.uid
        if (!result.isSuccessful || uid == null) { onError(friendlyAuthError(result.exception?.message)); return@addOnCompleteListener }
        db.collection("users").document(uid).set(mapOf(
            "displayName" to name.trim(), "phoneNumber" to (if (phone.isBlank()) "" else normalizePhone(phone)),
            "createdAt" to FieldValue.serverTimestamp(), "termsVersion" to TERMS_VERSION, "termsAcceptedAt" to FieldValue.serverTimestamp(), "kid" to true
        )).addOnSuccessListener {
            linkAndApprove(db, uid, name.trim(), parent, settings) { Toast.makeText(appContext, it, Toast.LENGTH_LONG).show() }
        }.addOnFailureListener {
            parent.signOut()
            Toast.makeText(appContext, "Konto utworzono, ale nie zapisano profilu dziecka. Sprawdź internet.", Toast.LENGTH_LONG).show()
        }
    }
}

// ---------- Ekran: Załóż konto dla dziecka ----------

@Composable
private fun KidField(value: String, onChange: (String) -> Unit, label: String, type: KeyboardType = KeyboardType.Text, password: Boolean = false) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        keyboardOptions = KeyboardOptions(keyboardType = type),
        visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = KidSky, focusedLabelColor = KidSky, cursorColor = KidSky, focusedTextColor = KidText, unfocusedTextColor = KidText)
    )
}

@Composable
fun KidSignupScreen(auth: FirebaseAuth, db: FirebaseFirestore, onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var parent by remember { mutableStateOf<ParentSession?>(null) }
    var parentEmail by remember { mutableStateOf("") }
    var parentPassword by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var settings by remember { mutableStateOf(KidSettings()) }
    var consent by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    fun back() { parent?.signOut(); onBack() }
    androidx.activity.compose.BackHandler { if (!busy) back() }

    Column(Modifier.fillMaxSize().background(KidInk).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (!busy) back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Wróć", tint = KidSky) }
            Spacer(Modifier.weight(1f))
            KidsMark(44)
        }
        Spacer(Modifier.height(14.dp))
        Text(buildAnnotatedString {
            append("Rozmowy "); withStyle(SpanStyle(color = KidSun)) { append("Kids") }
        }, color = KidText, fontSize = 28.sp, fontWeight = FontWeight.Black)
        Text("Konto dla dziecka z kontrolą rodzicielską", color = KidMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp, bottom = 18.dp))

        val current = parent
        if (current == null) {
            Text("1. Zaloguj się jako rodzic", color = KidSun, fontWeight = FontWeight.Bold)
            Text("Użyj swojego konta Rozmowy. Na nim będziesz zatwierdzać znajomych dziecka. Ten telefon nie zostanie na nim zalogowany.", color = KidMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
            KidField(parentEmail, { parentEmail = it }, "E-mail rodzica", KeyboardType.Email)
            KidField(parentPassword, { parentPassword = it }, "Hasło rodzica", KeyboardType.Password, password = true)
            if (message.isNotBlank()) Text(message, color = KidError, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
            Button(onClick = {
                if (parentEmail.isBlank() || parentPassword.isBlank()) { message = "Wpisz e-mail i hasło rodzica."; return@Button }
                busy = true; message = ""
                parentSignIn(context, parentEmail, parentPassword) { session, error -> busy = false; parent = session; message = error; parentPassword = "" }
            }, enabled = !busy, modifier = Modifier.fillMaxWidth().height(50.dp), colors = ButtonDefaults.buttonColors(containerColor = KidSun, contentColor = KidInk)) {
                Text(if (busy) "Sprawdzam…" else "Dalej", fontWeight = FontWeight.Bold)
            }
            Text("Nie masz konta? Wróć i załóż najpierw zwykłe konto dla siebie.", color = KidMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 10.dp))
        } else {
            Text("Rodzic: ${current.name} ✓", color = KidSky, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 14.dp))
            Text("2. Dane dziecka", color = KidSun, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 8.dp))
            KidField(name, { name = it.take(32) }, "Imię dziecka (widoczne dla znajomych)")
            KidField(phone, { phone = it.take(24) }, "Numer telefonu dziecka (nieobowiązkowy)", KeyboardType.Phone)
            KidField(email, { email = it }, "E-mail do logowania dziecka", KeyboardType.Email)
            KidField(password, { password = it }, "Hasło dziecka (min. 6 znaków)", KeyboardType.Password, password = true)
            Spacer(Modifier.height(6.dp))
            Text("3. Kontrola rodzicielska", color = KidSun, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 4.dp))
            KidSettingsEditor(settings) { settings = it }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = consent, onCheckedChange = { consent = it }, colors = CheckboxDefaults.colors(checkedColor = KidSun, checkmarkColor = KidInk))
                Column(Modifier.weight(1f)) {
                    Text("Jestem rodzicem lub opiekunem prawnym dziecka, zakładam mu konto i akceptuję regulamin oraz politykę prywatności", color = KidText, fontSize = 12.sp)
                    Text("Przeczytaj regulamin", color = KidSky, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 2.dp).clickable { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(TERMS_URL))) })
                }
            }
            if (message.isNotBlank()) Text(message, color = KidError, fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
            Spacer(Modifier.height(10.dp))
            Button(onClick = {
                message = when {
                    name.trim().length < 2 -> "Wpisz imię dziecka (co najmniej 2 znaki)."
                    phone.isNotBlank() && normalizePhone(phone).length < 8 -> "Wpisz numer telefonu dziecka z numerem kierunkowym albo zostaw puste pole."
                    email.isBlank() || password.length < 6 -> "Wpisz e-mail dziecka i hasło długości co najmniej 6 znaków."
                    !consent -> "Zaznacz zgodę rodzica, aby założyć konto."
                    else -> ""
                }
                if (message.isNotBlank()) return@Button
                busy = true
                createKidAccount(context, auth, db, current, name, phone, email, password, settings) { error -> busy = false; message = error }
            }, enabled = !busy, modifier = Modifier.fillMaxWidth().height(52.dp), colors = ButtonDefaults.buttonColors(containerColor = KidSun, contentColor = KidInk)) {
                Text(if (busy) "Zakładam konto…" else "Załóż konto dziecka", fontWeight = FontWeight.Bold)
            }
            Text("Po założeniu ten telefon zaloguje się na konto dziecka.", color = KidMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

// ---------- Edytor kontroli rodzicielskiej ----------

@Composable
fun KidSettingsEditor(settings: KidSettings, onChange: (KidSettings) -> Unit) {
    Column {
        Text("✓ Nowych znajomych zawsze zatwierdzasz Ty – dziecko nie doda nikogo samo.", color = KidSky, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
        KidSwitch("Rozmowy głosowe i wideo", "z zatwierdzonymi znajomymi", settings.calls) { onChange(settings.copy(calls = it)) }
        KidSwitch("Grupy i przestrzenie", "zakładanie i widok grup", settings.groups) { onChange(settings.copy(groups = it)) }
        KidSwitch("Relacje znajomych", "krótkie wpisy znikające po 24 h", settings.stories) { onChange(settings.copy(stories = it)) }
        KidSwitch("Logowanie na komputerze", "kodem QR", settings.desktop) { onChange(settings.copy(desktop = it)) }
        Text("Położenie dziecka na mapie", color = KidText, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("off" to "Wyłączone", "parent" to "Tylko rodzic", "friends" to "Znajomi").forEach { (value, label) ->
                val selected = settings.location == value
                FilledTonalButton(onClick = { onChange(settings.copy(location = value)) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 4.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = if (selected) KidSky else KidPanel2, contentColor = if (selected) KidInk else KidText)) {
                    Text(label, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
        Text("Dziecko samo włącza udostępnianie na mapie; tu decydujesz, kto może je zobaczyć.", color = KidMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun KidSwitch(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = KidText, fontSize = 14.sp)
            Text(subtitle, color = KidMuted, fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedThumbColor = KidInk, checkedTrackColor = KidSun))
    }
}

// ---------- Prośby o znajomych ----------

/** Dziecko prosi rodzica o zgodę na dodanie znajomego. */
fun requestKidContact(db: FirebaseFirestore, kidUid: String, kidName: String, target: ChatUser, onResult: (String) -> Unit) {
    db.kidLink(kidUid).get().addOnSuccessListener { link ->
        val parentUid = link.getString("parentUid")
        if (!link.exists() || link.getString("status") != "approved" || parentUid == null) {
            onResult("Najpierw rodzic musi zatwierdzić Twoje konto."); return@addOnSuccessListener
        }
        val ref = db.collection("kidRequests").document("${kidUid}_${target.uid}")
        val data = mapOf(
            "kidUid" to kidUid, "kidName" to kidName.take(32), "parentUid" to parentUid,
            "targetUid" to target.uid, "targetName" to target.name.take(32),
            "status" to "pending", "createdAt" to FieldValue.serverTimestamp()
        )
        ref.delete().continueWithTask { ref.set(data) }
            .addOnSuccessListener { onResult("Poproszono rodzica o zgodę na dodanie: ${target.name}.") }
            .addOnFailureListener { onResult("Nie udało się wysłać prośby. Sprawdź internet.") }
    }.addOnFailureListener { onResult("Nie udało się sprawdzić konta. Sprawdź internet.") }
}

private fun approveKidRequest(db: FirebaseFirestore, request: KidRequest, onResult: (String) -> Unit) {
    val now = FieldValue.serverTimestamp()
    db.runBatch { batch ->
        batch.update(db.collection("kidRequests").document(request.id), mapOf("status" to "approved", "decidedAt" to now))
        batch.set(db.collection("users").document(request.kidUid).collection("contacts").document(request.targetUid), mapOf("createdAt" to now))
        batch.set(db.collection("users").document(request.targetUid).collection("contacts").document(request.kidUid), mapOf("createdAt" to now))
    }.addOnSuccessListener { onResult("${request.kidName} może teraz pisać z: ${request.targetName}.") }
        .addOnFailureListener { onResult("Nie udało się zatwierdzić. Sprawdź internet.") }
}

private fun kidRequestFrom(doc: DocumentSnapshot) = KidRequest(
    doc.id, doc.getString("kidUid") ?: "", doc.getString("kidName") ?: "Dziecko",
    doc.getString("targetUid") ?: "", doc.getString("targetName") ?: "Znajomy", doc.getString("status") ?: "pending"
)

/** Karta na ekranie dziecka: stan połączenia z rodzicem i prośby o znajomych. */
@Composable
fun KidStatusCard(db: FirebaseFirestore, kidUid: String, kidName: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var link by remember { mutableStateOf<KidLink?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var requests by remember { mutableStateOf(emptyList<KidRequest>()) }
    var parentEmail by remember { mutableStateOf("") }
    var parentPassword by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    DisposableEffect(kidUid) {
        val linkListener = db.kidLink(kidUid).addSnapshotListener { doc, _ ->
            loaded = true
            link = if (doc == null || !doc.exists()) null else KidLink(
                kidUid, doc.getString("kidName") ?: kidName, doc.getString("parentUid") ?: "",
                doc.getString("parentName") ?: "Rodzic", doc.getString("status") ?: "pending"
            )
        }
        val requestListener = db.collection("kidRequests").whereEqualTo("kidUid", kidUid).addSnapshotListener { snapshot, _ ->
            if (snapshot != null) requests = snapshot.documents.map(::kidRequestFrom).filter { it.status != "approved" }
        }
        onDispose { linkListener.remove(); requestListener.remove() }
    }
    if (!loaded) return
    Surface(color = KidPanel, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(14.dp)) {
            val current = link
            if (current?.status == "approved") {
                Text("Opiekun: ${current.parentName} · nowych znajomych zatwierdza rodzic", color = KidMuted, fontSize = 12.sp)
            } else {
                // Konto nie jest jeszcze zatwierdzone (np. zabrakło internetu przy zakładaniu) – rodzic może to zrobić tutaj.
                Text("Rodzic musi zatwierdzić to konto", color = KidSun, fontWeight = FontWeight.Bold)
                Text("Rodzicu, zaloguj się tu swoim kontem Rozmowy. Ten telefon zostanie na koncie dziecka.", color = KidMuted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
                KidField(parentEmail, { parentEmail = it }, "E-mail rodzica", KeyboardType.Email)
                KidField(parentPassword, { parentPassword = it }, "Hasło rodzica", KeyboardType.Password, password = true)
                Button(onClick = {
                    busy = true; message = ""
                    parentSignIn(context, parentEmail, parentPassword) { session, error ->
                        parentPassword = ""
                        if (session == null) { busy = false; message = error }
                        else linkAndApprove(db, kidUid, kidName, session, KidSettings()) { busy = false; message = it }
                    }
                }, enabled = !busy && parentEmail.isNotBlank() && parentPassword.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = KidSun, contentColor = KidInk)) { Text(if (busy) "Zatwierdzam…" else "Zatwierdź jako rodzic") }
            }
            requests.forEach { request ->
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(request.targetName, color = KidText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    if (request.status == "rejected") {
                        Text("rodzic się nie zgodził", color = KidError, fontSize = 11.sp)
                        TextButton(onClick = { db.collection("kidRequests").document(request.id).delete() }) { Text("OK", color = KidSky) }
                    } else Text("czeka na zgodę rodzica", color = KidMuted, fontSize = 11.sp)
                }
            }
            if (message.isNotBlank()) Text(message, color = KidMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

/** Karta u rodzica: prośby dzieci o dodanie znajomych. Nic nie pokazuje, gdy próśb brak. */
@Composable
fun ParentRequestsCard(db: FirebaseFirestore, parentUid: String) {
    var requests by remember { mutableStateOf(emptyList<KidRequest>()) }
    var message by remember { mutableStateOf("") }
    DisposableEffect(parentUid) {
        val requestListener = db.collection("kidRequests").whereEqualTo("parentUid", parentUid).addSnapshotListener { snapshot, _ ->
            if (snapshot != null) requests = snapshot.documents.map(::kidRequestFrom).filter { it.status == "pending" }
        }
        onDispose { requestListener.remove() }
    }
    if (requests.isEmpty() && message.isBlank()) return
    Surface(color = KidPanel, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text("ROZMOWY KIDS · PROŚBY DZIECI", color = KidSky, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp)
            requests.forEach { request ->
                Text("${request.kidName} chce dodać do znajomych: ${request.targetName}", color = KidText, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                Row {
                    TextButton(onClick = { approveKidRequest(db, request) { message = it } }) { Text("Zgadzam się", color = KidSun, fontWeight = FontWeight.Bold) }
                    TextButton(onClick = {
                        db.collection("kidRequests").document(request.id).update(mapOf("status" to "rejected", "decidedAt" to FieldValue.serverTimestamp()))
                        message = "Nie zgodzono się na: ${request.targetName}."
                    }) { Text("Nie zgadzam się", color = KidMuted) }
                }
            }
            if (message.isNotBlank()) Text(message, color = KidMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

// ---------- Ustawienia rodzica: Moje dzieci ----------

@Composable
fun MyKidsSection(db: FirebaseFirestore, parentUid: String) {
    var kids by remember { mutableStateOf(emptyList<KidLink>()) }
    var open by remember { mutableStateOf<KidLink?>(null) }
    DisposableEffect(parentUid) {
        val listener = db.collection("kidLinks").whereEqualTo("parentUid", parentUid).addSnapshotListener { snapshot, _ ->
            if (snapshot != null) kids = snapshot.documents.filter { it.getString("status") == "approved" }.map { doc ->
                KidLink(doc.id, doc.getString("kidName") ?: "Dziecko", parentUid, doc.getString("parentName") ?: "", "approved")
            }
        }
        onDispose { listener.remove() }
    }
    Text("ROZMOWY KIDS · MOJE DZIECI", color = KidSky, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    if (kids.isEmpty()) Text("Konto dla dziecka załóż na jego telefonie: na ekranie logowania wybierz „Załóż konto dla dziecka”.", color = KidMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
    kids.forEach { kid ->
        Surface(onClick = { open = kid }, color = KidPanel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(top = 9.dp)) {
            Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                KidsMark(34)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(kid.kidName, color = KidText, fontWeight = FontWeight.SemiBold)
                    Text("Kontrola rodzicielska i znajomi", color = KidMuted, fontSize = 11.sp)
                }
                Text("›", color = KidSun, fontSize = 22.sp)
            }
        }
    }
    open?.let { kid -> KidControlsDialog(db, kid, parentUid) { open = null } }
}

@Composable
private fun KidControlsDialog(db: FirebaseFirestore, kid: KidLink, parentUid: String, onDismiss: () -> Unit) {
    var settings by remember { mutableStateOf<KidSettings?>(null) }
    var friends by remember { mutableStateOf(emptyList<ChatUser>()) }
    var message by remember { mutableStateOf("") }
    DisposableEffect(kid.kidUid) {
        db.kidSettings(kid.kidUid).get().addOnSuccessListener { settings = KidSettings.from(it) ?: KidSettings() }
            .addOnFailureListener { settings = KidSettings() }
        val listener = db.collection("users").document(kid.kidUid).collection("contacts").addSnapshotListener { snapshot, _ ->
            if (snapshot == null) return@addSnapshotListener
            val ids = snapshot.documents.map { it.id }.filter { it != parentUid }
            friends = friends.filter { it.uid in ids }
            ids.forEach { uid ->
                db.collection("users").document(uid).get().addOnSuccessListener { profile ->
                    val name = profile.getString("displayName") ?: return@addOnSuccessListener
                    friends = (friends.filterNot { it.uid == uid } + ChatUser(uid, name)).sortedBy { it.name.lowercase() }
                }
            }
        }
        onDispose { listener.remove() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = KidInk,
        title = { Text("${kid.kidName} · kontrola rodzicielska", color = KidText) },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                val current = settings
                if (current == null) Text("Wczytuję…", color = KidMuted)
                else KidSettingsEditor(current) { settings = it }
                Text("ZNAJOMI DZIECKA", color = KidSky, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
                if (friends.isEmpty()) Text("Dziecko nie ma jeszcze znajomych poza Tobą.", color = KidMuted, fontSize = 12.sp)
                friends.forEach { friend ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(friend.name, color = KidText, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            db.collection("users").document(kid.kidUid).collection("contacts").document(friend.uid).delete()
                            message = "Usunięto ${friend.name} ze znajomych dziecka."
                        }) { Text("Usuń", color = KidError) }
                    }
                }
                if (message.isNotBlank()) Text(message, color = KidMuted, fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(enabled = settings != null, onClick = {
                db.kidSettings(kid.kidUid).set(settings!!.toMap())
                    .addOnSuccessListener { onDismiss() }
                    .addOnFailureListener { message = "Nie udało się zapisać. Sprawdź internet." }
            }) { Text("Zapisz", color = KidSun, fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Anuluj", color = KidMuted) } }
    )
}
