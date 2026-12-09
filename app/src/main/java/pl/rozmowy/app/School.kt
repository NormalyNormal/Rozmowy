package pl.rozmowy.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import java.text.Normalizer
import java.util.Locale

/*
 * Tryb szkolny.
 *
 * schools/{kod}                 – szkoła (id = kod, który uczniowie wpisują przy logowaniu); adminUids, teacherUids
 * schools/{kod}/roster/{login}  – loginy wydane przez szkołę (uczniowie i nauczyciele)
 * chats/{klasa}                 – czat klasy (type = class), chats/{klasa}_news – ogłoszenia (type = news)
 *
 * Login szkolny to zwykłe konto Firebase z adresem login.kod@szkola.rozmowy-android.web.app
 * (na ten adres nic nie jest wysyłane). Zakłada je nauczyciel w osobnej, tymczasowej sesji Firebase,
 * więc sam pozostaje zalogowany. Reguły pozwalają założyć profil szkolny tylko loginowi z listy szkoły,
 * a uczeń pisze i dzwoni wyłącznie do osób ze swojej szkoły.
 */

const val SCHOOL_DOMAIN = "szkola.rozmowy-android.web.app"
fun schoolEmail(login: String, schoolId: String) = "${login.trim().lowercase(Locale.ROOT)}.${schoolId.trim().lowercase(Locale.ROOT)}@$SCHOOL_DOMAIN"

private val SInk = Color(0xFF10130F)
private val SPanel = Color(0xFF191D18)
private val SPanel2 = Color(0xFF242A22)
private val SAccent = Color(0xFFB7EE9D)
private val SBlue = Color(0xFF8FC8FF)
private val SSoft = Color(0xFFE7EAE3)
private val SMuted = Color(0xFF92998D)
private val SError = Color(0xFFFF9E91)

/** „Jan Kowalski” → „jan.kowalski” (bez polskich znaków). */
fun suggestLogin(name: String): String {
    val ascii = Normalizer.normalize(name.trim().lowercase(Locale.ROOT).replace("ł", "l"), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
    return ascii.replace(Regex("[^a-z0-9]+"), ".").trim('.').take(24).ifBlank { "uczen" }
}

/** Hasło startowe bez znaków łatwych do pomylenia (l/1, o/0). */
fun generatePassword(): String {
    val chars = "abcdefghjkmnpqrstuvwxyz23456789"
    val random = java.security.SecureRandom()
    return (1..8).map { chars[random.nextInt(chars.length)] }.joinToString("")
}

data class IssuedLogin(val name: String, val login: String, val schoolId: String, val password: String, val role: String) {
    fun asText() = "Rozmowy – login szkolny\n$name\nKod szkoły: $schoolId\nLogin: $login\nHasło startowe: $password\n(przy pierwszym logowaniu ustawisz własne hasło)"
}

data class SchoolInfo(val id: String, val name: String, val adminUids: List<String>, val teacherUids: List<String>)
data class SchoolClass(val id: String, val title: String, val members: List<String>, val names: Map<String, String>, val teachers: List<String>, val muted: List<String>)

private fun schoolApp(context: Context): FirebaseApp =
    FirebaseApp.getApps(context).firstOrNull { it.name == "rozmowy-school" }
        ?: FirebaseApp.initializeApp(context, FirebaseApp.getInstance().options, "rozmowy-school")

/**
 * Wydaje nowy login szkolny: wpis na liście szkoły, konto (w osobnej sesji), profil,
 * a potem dopisanie do czatów klasy. Nauczyciel pozostaje zalogowany na swoim koncie.
 */
fun issueSchoolAccount(
    context: Context, db: FirebaseFirestore, me: FirebaseUser, schoolId: String, name: String, role: String,
    chatIds: List<String>, onResult: (IssuedLogin?, String) -> Unit
) {
    val cleanName = name.trim().take(32)
    if (cleanName.length < 2) { onResult(null, "Wpisz imię i nazwisko (co najmniej 2 znaki)."); return }
    val roster = db.collection("schools").document(schoolId).collection("roster")
    val base = suggestLogin(cleanName)

    fun create(login: String) {
        val password = generatePassword()
        roster.document(login).set(mapOf("login" to login, "name" to cleanName, "role" to role, "createdBy" to me.uid, "createdAt" to FieldValue.serverTimestamp()))
            .addOnFailureListener { onResult(null, "Nie udało się zapisać loginu na liście szkoły.") }
            .addOnSuccessListener {
                val app = schoolApp(context)
                val auth2 = FirebaseAuth.getInstance(app)
                val db2 = FirebaseFirestore.getInstance(app)
                auth2.createUserWithEmailAndPassword(schoolEmail(login, schoolId), password).addOnCompleteListener { created ->
                    val uid = created.result?.user?.uid
                    if (!created.isSuccessful || uid == null) {
                        roster.document(login).delete()
                        onResult(null, "Nie udało się założyć konta: ${friendlyAuthError(created.exception?.message)}"); return@addOnCompleteListener
                    }
                    db2.collection("users").document(uid).set(mapOf(
                        "displayName" to cleanName, "phoneNumber" to "", "createdAt" to FieldValue.serverTimestamp(),
                        "termsVersion" to TERMS_VERSION, "termsAcceptedAt" to FieldValue.serverTimestamp(),
                        "schoolId" to schoolId, "schoolRole" to role, "schoolLogin" to login, "mustChangePassword" to true
                    )).continueWithTask { db2.collection("schools").document(schoolId).collection("roster").document(login).update("uid", uid) }
                        .addOnCompleteListener { profile ->
                            auth2.signOut()
                            if (!profile.isSuccessful) { onResult(null, "Konto powstało, ale nie zapisano profilu. Spróbuj ponownie."); return@addOnCompleteListener }
                            val issued = IssuedLogin(cleanName, login, schoolId, password, role)
                            val batch = db.batch()
                            chatIds.forEach { chatId ->
                                val ref = db.collection("chats").document(chatId)
                                batch.update(ref, mapOf("members" to FieldValue.arrayUnion(uid), "memberNames.$uid" to cleanName) +
                                    (if (role == "teacher") mapOf("teachers" to FieldValue.arrayUnion(uid)) else emptyMap()))
                            }
                            if (role == "teacher") batch.update(db.collection("schools").document(schoolId), "teacherUids", FieldValue.arrayUnion(uid))
                            batch.commit()
                                .addOnSuccessListener { onResult(issued, "") }
                                .addOnFailureListener { onResult(issued, "Login gotowy, ale nie udało się dopisać go do klasy.") }
                        }
                }
            }
    }

    // Szukamy wolnego loginu: jan.kowalski, jan.kowalski2, …
    fun tryLogin(n: Int) {
        val login = if (n == 1) base else "$base$n"
        roster.document(login).get()
            .addOnSuccessListener { if (it.exists()) { if (n < 50) tryLogin(n + 1) else onResult(null, "Brak wolnego loginu.") } else create(login) }
            .addOnFailureListener { onResult(null, "Nie udało się sprawdzić listy szkoły. Sprawdź internet.") }
    }
    tryLogin(1)
}

// ---------- Logowanie loginem szkolnym ----------

@Composable
fun SchoolLoginScreen(auth: FirebaseAuth, prefill: Pair<String, String>? = null, onBack: () -> Unit) {
    var code by remember { mutableStateOf(prefill?.second ?: "") }
    var login by remember { mutableStateOf(prefill?.first ?: "") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    androidx.activity.compose.BackHandler { if (!busy) onBack() }
    Column(Modifier.fillMaxSize().background(SInk).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 20.dp)) {
        IconButton(onClick = { if (!busy) onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Wróć", tint = SBlue) }
        Spacer(Modifier.height(16.dp))
        Text("🎓", fontSize = 40.sp)
        Text("Zaloguj się loginem szkolnym", color = SSoft, fontSize = 25.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
        Text("Kod szkoły, login i hasło dostajesz od nauczyciela.", color = SMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp, bottom = 20.dp))
        OutlinedTextField(code, { code = it.take(12) }, label = { Text("Kod szkoły") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(login, { login = it.take(32) }, label = { Text("Login, np. jan.kowalski") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(password, { password = it }, label = { Text("Hasło") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        if (message.isNotBlank()) Text(message, color = SError, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
        Spacer(Modifier.height(18.dp))
        Button(onClick = {
            if (code.isBlank() || login.isBlank() || password.isBlank()) { message = "Wpisz kod szkoły, login i hasło."; return@Button }
            busy = true; message = ""
            auth.signInWithEmailAndPassword(schoolEmail(login, code), password).addOnCompleteListener {
                busy = false
                if (!it.isSuccessful) message = "Nie udało się zalogować. Sprawdź kod szkoły, login i hasło."
            }
        }, enabled = !busy, modifier = Modifier.fillMaxWidth().height(50.dp), colors = ButtonDefaults.buttonColors(containerColor = SBlue, contentColor = SInk)) {
            Text(if (busy) "Logowanie…" else "Zaloguj się", fontWeight = FontWeight.Bold)
        }
        Text("Zapomniałeś hasła? Poproś nauczyciela o nowy login.", color = SMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 12.dp))
    }
}

/** Pierwsze logowanie loginem szkolnym: uczeń zamienia hasło startowe na własne. */
@Composable
fun SetPasswordScreen(db: FirebaseFirestore, user: FirebaseUser, onSignOut: () -> Unit) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().background(SInk).imePadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text("🔑", fontSize = 40.sp)
        Text("Ustaw swoje hasło", color = SSoft, fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
        Text("Hasło startowe od nauczyciela zamień na własne. Nie mów go nikomu.", color = SMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp, bottom = 20.dp))
        OutlinedTextField(first, { first = it }, label = { Text("Nowe hasło (min. 6 znaków)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(second, { second = it }, label = { Text("Powtórz hasło") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        if (message.isNotBlank()) Text(message, color = SError, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
        Spacer(Modifier.height(18.dp))
        Button(onClick = {
            message = when { first.length < 6 -> "Hasło musi mieć co najmniej 6 znaków."; first != second -> "Hasła się różnią."; else -> "" }
            if (message.isNotBlank()) return@Button
            busy = true
            user.updatePassword(first).addOnSuccessListener {
                db.collection("users").document(user.uid).update("mustChangePassword", false)
                    .addOnCompleteListener { busy = false; if (!it.isSuccessful) message = "Hasło zmienione, ale nie zapisano tego w profilu. Sprawdź internet." }
            }.addOnFailureListener {
                busy = false
                message = "Nie udało się zmienić hasła. Wyloguj się, zaloguj hasłem startowym i spróbuj od razu."
            }
        }, enabled = !busy, modifier = Modifier.fillMaxWidth().height(50.dp), colors = ButtonDefaults.buttonColors(containerColor = SBlue, contentColor = SInk)) {
            Text(if (busy) "Zapisuję…" else "Zapisz hasło", fontWeight = FontWeight.Bold)
        }
        TextButton(onClick = onSignOut, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Wyloguj", color = SMuted) }
    }
}

// ---------- Ekran szkoły dla nauczyciela i administratora ----------

@Composable
fun SchoolScreen(db: FirebaseFirestore, me: FirebaseUser, myName: String, onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var schools by remember { mutableStateOf<List<SchoolInfo>?>(null) }
    var classes by remember { mutableStateOf(emptyList<SchoolClass>()) }
    var teacherNames by remember { mutableStateOf(emptyMap<String, String>()) }
    var openClassId by remember { mutableStateOf<String?>(null) }
    var askName by remember { mutableStateOf<String?>(null) } // "class" | "teacher" | "student"
    var issued by remember { mutableStateOf<IssuedLogin?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    DisposableEffect(me.uid) {
        val schoolListener = db.collection("schools").whereArrayContains("teacherUids", me.uid).addSnapshotListener { snapshot, _ ->
            if (snapshot != null) schools = snapshot.documents.map { doc ->
                SchoolInfo(doc.id, doc.getString("name") ?: doc.id,
                    (doc.get("adminUids") as? List<*>)?.filterIsInstance<String>().orEmpty(),
                    (doc.get("teacherUids") as? List<*>)?.filterIsInstance<String>().orEmpty())
            }
        }
        val classListener = db.collection("chats").whereArrayContains("members", me.uid).addSnapshotListener { snapshot, _ ->
            if (snapshot != null) classes = snapshot.documents.filter { it.getString("type") == "class" }.map { doc ->
                SchoolClass(doc.id, doc.getString("title") ?: "Klasa",
                    (doc.get("members") as? List<*>)?.filterIsInstance<String>().orEmpty(),
                    (doc.get("memberNames") as? Map<*, *>)?.mapNotNull { (k, v) -> if (k is String && v is String) k to v else null }?.toMap().orEmpty(),
                    (doc.get("teachers") as? List<*>)?.filterIsInstance<String>().orEmpty(),
                    (doc.get("muted") as? List<*>)?.filterIsInstance<String>().orEmpty())
            }.sortedBy { it.title.lowercase() }
        }
        onDispose { schoolListener.remove(); classListener.remove() }
    }
    val school = schools?.firstOrNull()
    val isAdmin = school != null && me.uid in school.adminUids
    LaunchedEffect(school?.teacherUids) {
        school?.teacherUids?.forEach { uid ->
            db.collection("users").document(uid).get().addOnSuccessListener { p ->
                p.getString("displayName")?.let { teacherNames = teacherNames + (uid to it) }
            }
        }
    }
    val openClass = classes.firstOrNull { it.id == openClassId }
    androidx.activity.compose.BackHandler { if (openClassId != null) openClassId = null else onBack() }

    Column(Modifier.fillMaxSize().background(SInk)) {
        Row(Modifier.fillMaxWidth().background(SPanel).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (openClassId != null) openClassId = null else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Wróć", tint = SAccent) }
            Column(Modifier.weight(1f)) {
                Text(openClass?.title ?: "🎓 Tryb szkolny", color = SSoft, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                if (school != null) Text("${school.name} · kod szkoły: ${school.id}", color = SMuted, fontSize = 11.sp)
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
            when {
                schools == null -> Text("Wczytuję…", color = SMuted)
                school == null -> CreateSchoolCard(db, me) { message = it }
                openClass != null -> ClassDetail(db, school, openClass, me.uid, isAdmin, teacherNames,
                    onAddStudent = { askName = "student" }, busy = busy, onMessage = { message = it })
                else -> {
                    Text("Uczniowie logują się przyciskiem „Mam login szkolny”, wpisując kod szkoły ${school.id}, swój login i hasło. Piszą tylko z osobami z tej szkoły.",
                        color = SMuted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 16.dp))
                    Text("KLASY", color = SMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    if (classes.isEmpty()) Text("Nie masz jeszcze żadnej klasy.", color = SMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                    classes.forEach { c ->
                        Surface(onClick = { openClassId = c.id }, color = SPanel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                            Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("📚", fontSize = 22.sp)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(c.title, color = SSoft, fontWeight = FontWeight.SemiBold)
                                    Text("${(c.members - c.teachers.toSet()).size} uczniów", color = SMuted, fontSize = 11.sp)
                                }
                                Text("›", color = SAccent, fontSize = 22.sp)
                            }
                        }
                    }
                    Button(onClick = { askName = "class" }, enabled = !busy, modifier = Modifier.padding(top = 12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = SAccent, contentColor = SInk)) { Text("＋ Nowa klasa") }
                    if (isAdmin) {
                        Spacer(Modifier.height(24.dp))
                        Text("NAUCZYCIELE", color = SMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        school.teacherUids.forEach { uid ->
                            Text("• ${teacherNames[uid] ?: "…"}${if (uid in school.adminUids) " (administrator)" else ""}", color = SSoft, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                        }
                        FilledTonalButton(onClick = { askName = "teacher" }, enabled = !busy, modifier = Modifier.padding(top = 10.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(containerColor = SPanel2, contentColor = SAccent)) { Text("＋ Dodaj nauczyciela (nowy login)") }
                        Text("Całą klasę naraz dodasz w panelu szkoły na stronie rozmowy-android.web.app/szkola.html.", color = SMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 10.dp))
                    }
                }
            }
            if (busy) Text("Chwila…", color = SBlue, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
            if (message.isNotBlank()) Text(message, color = SMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
        }
    }

    askName?.let { kind ->
        var text by remember(kind) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { askName = null },
            title = { Text(when (kind) { "class" -> "Nowa klasa"; "teacher" -> "Nowy nauczyciel"; else -> "Nowy uczeń" }) },
            text = {
                Column {
                    if (kind != "class") Text("Utworzę login i hasło startowe do przekazania.", color = SMuted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
                    OutlinedTextField(text, { text = it.take(32) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text(if (kind == "class") "Nazwa klasy, np. 5B" else "Imię i nazwisko") })
                }
            },
            confirmButton = {
                TextButton(enabled = text.trim().length >= 1, onClick = {
                    val value = text.trim(); askName = null
                    val s = school ?: return@TextButton
                    busy = true; message = ""
                    when (kind) {
                        "class" -> {
                            val ref = db.collection("chats").document()
                            fun data(type: String, title: String) = mapOf("type" to type, "title" to title.take(40), "members" to listOf(me.uid),
                                "memberNames" to mapOf(me.uid to myName), "teachers" to listOf(me.uid), "muted" to emptyList<String>(),
                                "schoolId" to s.id, "classId" to ref.id, "createdBy" to me.uid, "createdAt" to FieldValue.serverTimestamp(), "updatedAt" to FieldValue.serverTimestamp())
                            db.runBatch { b ->
                                b.set(ref, data("class", value))
                                b.set(db.collection("chats").document("${ref.id}_news"), data("news", "$value · ogłoszenia"))
                            }.addOnCompleteListener { busy = false; message = if (it.isSuccessful) "Utworzono klasę $value." else "Nie udało się utworzyć klasy." }
                        }
                        else -> {
                            val chats = if (kind == "student" && openClassId != null) listOf(openClassId!!, "${openClassId}_news") else emptyList()
                            issueSchoolAccount(context, db, me, s.id, value, kind, chats) { result, error ->
                                busy = false; message = error; issued = result
                            }
                        }
                    }
                }) { Text(if (kind == "class") "Utwórz" else "Utwórz login", color = SAccent) }
            },
            dismissButton = { TextButton(onClick = { askName = null }) { Text("Anuluj") } }
        )
    }
    issued?.let { IssuedLoginDialog(it) { issued = null } }
}

@Composable
private fun CreateSchoolCard(db: FirebaseFirestore, me: FirebaseUser, onMessage: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Text("Załóż szkołę", color = SSoft, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    Text("Zostaniesz administratorem szkoły. Dodasz nauczycieli i klasy, a uczniom wydasz loginy szkolne. Uczniowie będą pisać tylko z osobami ze szkoły.",
        color = SMuted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
    OutlinedTextField(name, { name = it.take(60) }, label = { Text("Nazwa szkoły") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(code, { code = it.lowercase(Locale.ROOT).filter { c -> c in 'a'..'z' || c in '0'..'9' }.take(12) }, label = { Text("Kod szkoły (3–12 liter i cyfr), np. sp12krakow") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    Text("Kod wpisują uczniowie przy logowaniu. Nie da się go później zmienić.", color = SMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
    Button(onClick = {
        if (name.trim().length < 2 || code.length < 3) { onMessage("Wpisz nazwę szkoły i kod (co najmniej 3 znaki)."); return@Button }
        busy = true
        val ref = db.collection("schools").document(code)
        ref.get().addOnSuccessListener { existing ->
            if (existing.exists()) { busy = false; onMessage("Ten kod szkoły jest już zajęty. Wybierz inny."); return@addOnSuccessListener }
            ref.set(mapOf("name" to name.trim(), "adminUids" to listOf(me.uid), "teacherUids" to listOf(me.uid), "createdBy" to me.uid, "createdAt" to FieldValue.serverTimestamp()))
                .addOnCompleteListener { busy = false; onMessage(if (it.isSuccessful) "Szkoła założona." else "Nie udało się założyć szkoły.") }
        }.addOnFailureListener { busy = false; onMessage("Nie udało się sprawdzić kodu. Sprawdź internet.") }
    }, enabled = !busy, modifier = Modifier.padding(top = 12.dp), colors = ButtonDefaults.buttonColors(containerColor = SAccent, contentColor = SInk)) {
        Text(if (busy) "Zakładam…" else "Załóż szkołę")
    }
}

@Composable
private fun ClassDetail(
    db: FirebaseFirestore, school: SchoolInfo, c: SchoolClass, myUid: String, isAdmin: Boolean, teacherNames: Map<String, String>,
    onAddStudent: () -> Unit, busy: Boolean, onMessage: (String) -> Unit
) {
    val classRef = db.collection("chats").document(c.id)
    val newsRef = db.collection("chats").document("${c.id}_news")
    val students = (c.members - c.teachers.toSet()).sortedBy { (c.names[it] ?: "").lowercase() }
    Text("Czat klasy i ogłoszenia znajdziesz na liście rozmów. W ogłoszeniach piszą tylko nauczyciele.", color = SMuted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 14.dp))
    Text("NAUCZYCIELE KLASY", color = SMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    c.teachers.forEach { Text("• ${c.names[it] ?: teacherNames[it] ?: "Nauczyciel"}", color = SSoft, modifier = Modifier.padding(top = 4.dp)) }
    if (isAdmin) {
        val others = school.teacherUids.filter { it !in c.teachers }
        others.forEach { uid ->
            TextButton(onClick = {
                val name = teacherNames[uid] ?: "Nauczyciel"
                db.runBatch { b ->
                    listOf(classRef, newsRef).forEach { ref ->
                        b.update(ref, mapOf("members" to FieldValue.arrayUnion(uid), "teachers" to FieldValue.arrayUnion(uid), "memberNames.$uid" to name))
                    }
                }.addOnCompleteListener { onMessage(if (it.isSuccessful) "Dodano nauczyciela $name do klasy." else "Nie udało się dodać nauczyciela.") }
            }) { Text("＋ Dodaj do klasy: ${teacherNames[uid] ?: "…"}", color = SBlue) }
        }
    }
    Spacer(Modifier.height(18.dp))
    Text("UCZNIOWIE (${students.size})", color = SMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    if (students.isEmpty()) Text("Dodaj pierwszego ucznia – dostaniesz login i hasło startowe do przekazania.", color = SMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
    students.forEach { uid ->
        val muted = uid in c.muted
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text((c.names[uid] ?: "Uczeń") + if (muted) " 🔇" else "", color = SSoft, modifier = Modifier.weight(1f))
            TextButton(onClick = {
                classRef.update("muted", if (muted) FieldValue.arrayRemove(uid) else FieldValue.arrayUnion(uid))
                    .addOnFailureListener { onMessage("Nie udało się zmienić wyciszenia.") }
            }) { Text(if (muted) "Odcisz" else "Wycisz", color = SBlue, fontSize = 12.sp) }
            TextButton(onClick = {
                db.runBatch { b ->
                    listOf(classRef, newsRef).forEach { ref -> b.update(ref, mapOf("members" to FieldValue.arrayRemove(uid), "muted" to FieldValue.arrayRemove(uid))) }
                }.addOnCompleteListener { onMessage(if (it.isSuccessful) "Usunięto ucznia z klasy." else "Nie udało się usunąć ucznia.") }
            }) { Text("Usuń", color = SError, fontSize = 12.sp) }
        }
    }
    Button(onClick = onAddStudent, enabled = !busy, modifier = Modifier.padding(top = 12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = SAccent, contentColor = SInk)) { Text("＋ Dodaj ucznia (nowy login)") }
    Text("Wyciszony uczeń czyta czat klasy, ale nie może w nim pisać. Wiadomość usuniesz w czacie przyciskiem „Usuń”.", color = SMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 10.dp))
}

@Composable
fun IssuedLoginDialog(issued: IssuedLogin, onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (issued.role == "teacher") "Login nauczyciela gotowy" else "Login ucznia gotowy") },
        text = {
            Column {
                Text(issued.name, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text("Kod szkoły: ${issued.schoolId}", fontFamily = FontFamily.Monospace)
                Text("Login: ${issued.login}", fontFamily = FontFamily.Monospace)
                Text("Hasło startowe: ${issued.password}", fontFamily = FontFamily.Monospace)
                Spacer(Modifier.height(8.dp))
                Text("Przekaż te dane tej osobie. Hasło startowe pokazuję tylko teraz – przy pierwszym logowaniu zostanie zmienione na własne.", fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Login szkolny", issued.asText()))
                Toast.makeText(context, "Skopiowano", Toast.LENGTH_SHORT).show()
            }) { Text("Kopiuj") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Gotowe") } }
    )
}
