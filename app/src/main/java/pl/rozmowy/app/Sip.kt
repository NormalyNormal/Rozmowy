package pl.rozmowy.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Backspace
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import org.linphone.core.*
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/*
 * Telefon SIP: użytkownik podłącza własne konto SIP od swojego operatora i dzwoni
 * na zwykłe numery albo adresy SIP. Dane konta zostają tylko na tym telefonie –
 * hasło jest zaszyfrowane kluczem z Android Keystore i nigdy nie trafia do bazy Rozmów.
 * Linphone działa bez pliku konfiguracyjnego, więc sam też niczego nie zapisuje na dysku.
 */

private val SInk = Color(0xFF10130F)
private val SPanel = Color(0xFF191D18)
private val SPanel2 = Color(0xFF242A22)
private val SLime = Color(0xFFB7EE9D)
private val SSoft = Color(0xFFE7EAE3)
private val SMuted = Color(0xFF92998D)
private val SError = Color(0xFFFF9E91)

data class SipAccountData(val server: String, val username: String, val password: String, val domain: String, val transport: String) {
    val effectiveDomain get() = domain.ifBlank { server.substringBefore(':') }
    val label get() = "$username@$effectiveDomain"
}

/** Konto SIP w prywatnych ustawieniach aplikacji; hasło zaszyfrowane AES-GCM kluczem z Keystore. */
object SipStore {
    private const val FILE = "sip_account"
    private const val KEY_ALIAS = "rozmowy-sip"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }

    private fun encrypt(text: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = cipher.doFinal(text.toByteArray())
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(data, Base64.NO_WRAP)
    }

    private fun decrypt(text: String): String? = runCatching {
        val (iv, data) = text.split(":").let { Base64.decode(it[0], Base64.NO_WRAP) to Base64.decode(it[1], Base64.NO_WRAP) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        String(cipher.doFinal(data))
    }.getOrNull()

    fun load(context: Context): SipAccountData? {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val server = prefs.getString("server", null) ?: return null
        val password = prefs.getString("password", null)?.let(::decrypt) ?: return null
        return SipAccountData(server, prefs.getString("username", "")!!, password, prefs.getString("domain", "")!!, prefs.getString("transport", "udp")!!)
    }

    fun save(context: Context, account: SipAccountData) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString("server", account.server).putString("username", account.username).putString("domain", account.domain)
            .putString("transport", account.transport).putString("password", encrypt(account.password)).apply()
    }

    fun clear(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().clear().apply()
}

/** Jeden rdzeń Linphone na całą aplikację. Stan jest obserwowany przez Compose. */
object SipPhone {
    private var core: Core? = null
    var registration by mutableStateOf("")
        private set
    var registered by mutableStateOf(false)
        private set
    var call by mutableStateOf<Call?>(null)
        private set
    var callState by mutableStateOf("")
        private set
    var callPeer by mutableStateOf("")
        private set
    var incoming by mutableStateOf(false)
        private set
    var muted by mutableStateOf(false)
        private set
    var speaker by mutableStateOf(false)
        private set
    var accountLabel by mutableStateOf<String?>(null)
        private set

    private val listener = object : CoreListenerStub() {
        override fun onAccountRegistrationStateChanged(core: Core, account: Account, state: RegistrationState?, message: String) {
            registered = state == RegistrationState.Ok
            registration = when (state) {
                RegistrationState.Ok -> "Połączono z operatorem – możesz dzwonić i odbierać"
                RegistrationState.Progress -> "Łączenie z operatorem…"
                RegistrationState.Failed -> "Nie udało się zalogować: ${message.ifBlank { "sprawdź dane konta" }}"
                RegistrationState.Cleared, RegistrationState.None -> "Rozłączono"
                else -> registration
            }
        }

        override fun onCallStateChanged(core: Core, call: Call, state: Call.State?, message: String) {
            SipPhone.call = call
            callPeer = call.remoteAddress.let { it.displayName?.takeIf(String::isNotBlank) ?: it.username ?: it.asStringUriOnly() }
            incoming = call.dir == Call.Dir.Incoming && state in listOf(Call.State.IncomingReceived, Call.State.IncomingEarlyMedia)
            callState = when (state) {
                Call.State.IncomingReceived, Call.State.IncomingEarlyMedia -> "Połączenie przychodzące"
                Call.State.OutgoingInit, Call.State.OutgoingProgress -> "Łączenie…"
                Call.State.OutgoingRinging, Call.State.OutgoingEarlyMedia -> "Dzwoni…"
                Call.State.Connected, Call.State.StreamsRunning -> "Połączono"
                Call.State.Paused, Call.State.PausedByRemote -> "Wstrzymano"
                Call.State.Error -> "Błąd połączenia: ${message.ifBlank { "spróbuj ponownie" }}"
                Call.State.End, Call.State.Released -> "Rozmowa zakończona"
                else -> callState
            }
            if (state == Call.State.Released || state == Call.State.End || state == Call.State.Error) {
                if (core.callsNb == 0) { SipPhone.call = null; incoming = false; muted = false; speaker = false }
            }
        }
    }

    private fun core(context: Context): Core {
        core?.let { return it }
        val factory = Factory.instance()
        factory.setDebugMode(false, "Rozmowy")
        // Bez pliku konfiguracyjnego: Linphone nie zapisuje konta ani hasła na dysku.
        val created = factory.createCore(null, null, context.applicationContext)
        created.isIpv6Enabled = true
        created.isVideoCaptureEnabled = false
        created.isVideoDisplayEnabled = false
        created.addListener(listener)
        created.start()
        core = created
        return created
    }

    /** Uruchamia telefon z zapisanym kontem (jeśli jest). */
    fun start(context: Context) {
        val account = SipStore.load(context) ?: return
        if (accountLabel == account.label && registration.isNotEmpty()) return
        apply(context, account)
    }

    fun apply(context: Context, data: SipAccountData) {
        val core = core(context)
        stopAccount()
        val factory = Factory.instance()
        val domain = data.effectiveDomain
        core.addAuthInfo(factory.createAuthInfo(data.username, null, data.password, null, null, domain, null))
        val params = core.createAccountParams()
        params.identityAddress = factory.createAddress("sip:${data.username}@$domain")
        params.serverAddress = factory.createAddress("sip:${data.server}")?.apply {
            transport = when (data.transport) { "tcp" -> TransportType.Tcp; "tls" -> TransportType.Tls; else -> TransportType.Udp }
        }
        params.isRegisterEnabled = true
        val account = core.createAccount(params)
        core.addAccount(account)
        core.defaultAccount = account
        accountLabel = data.label
        registration = "Łączenie z operatorem…"
    }

    private fun stopAccount() {
        val core = core ?: return
        core.accountList.forEach { core.removeAccount(it) }
        core.clearAllAuthInfo()
        registered = false
    }

    fun remove(context: Context) {
        call?.terminate()
        stopAccount()
        SipStore.clear(context)
        accountLabel = null
        registration = ""
    }

    /** Dzwoni na numer albo adres SIP przez konto użytkownika. */
    fun dial(context: Context, target: String): String? {
        val core = core ?: return "Najpierw podłącz konto SIP w ustawieniach."
        if (core.defaultAccount == null) return "Najpierw podłącz konto SIP w ustawieniach."
        val clean = target.trim().replace(" ", "")
        if (clean.isEmpty()) return "Wpisz numer albo adres SIP."
        val address = core.interpretUrl(clean, true) ?: return "Nie rozumiem tego numeru."
        val params = core.createCallParams(null) ?: return "Nie udało się przygotować połączenia."
        params.isVideoEnabled = false
        callPeer = clean
        callState = "Łączenie…"
        core.inviteAddressWithParams(address, params) ?: return "Nie udało się zadzwonić."
        return null
    }

    fun accept() { call?.let { c -> core?.createCallParams(c)?.let { c.acceptWithParams(it) } ?: c.accept() } }
    fun decline() { call?.decline(Reason.Declined) }
    fun hangup() { call?.terminate() }
    fun dtmf(digit: Char) { call?.sendDtmf(digit) }

    fun toggleMute() {
        val core = core ?: return
        core.isMicEnabled = !core.isMicEnabled
        muted = !core.isMicEnabled
    }

    fun toggleSpeaker() {
        val core = core ?: return
        val c = call ?: return
        speaker = !speaker
        val type = if (speaker) AudioDevice.Type.Speaker else AudioDevice.Type.Earpiece
        core.audioDevices.firstOrNull { it.type == type && it.hasCapability(AudioDevice.Capabilities.CapabilityPlay) }?.let { c.outputAudioDevice = it }
    }
}

private fun hasMic(context: Context) = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

@Composable
fun SipSettingsScreen(onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val saved = remember { SipStore.load(context) }
    var server by remember { mutableStateOf(saved?.server ?: "") }
    var username by remember { mutableStateOf(saved?.username ?: "") }
    var password by remember { mutableStateOf(saved?.password ?: "") }
    var domain by remember { mutableStateOf(saved?.domain ?: "") }
    var transport by remember { mutableStateOf(saved?.transport ?: "udp") }
    var message by remember { mutableStateOf("") }
    val fieldColors = OutlinedTextFieldDefaults.colors(focusedTextColor = SSoft, unfocusedTextColor = SSoft, focusedBorderColor = SLime, cursorColor = SLime)

    Column(Modifier.fillMaxSize().background(SInk)) {
        Row(Modifier.fillMaxWidth().background(SPanel).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Wróć", tint = SLime) }
            Text("Konto SIP", color = SSoft, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Podłącz konto SIP od swojego operatora (np. telefonii internetowej albo centralki w firmie). Będziesz dzwonić na zwykłe numery i odbierać połączenia na swój numer, gdy Rozmowy są otwarte.",
                color = SSoft, fontSize = 13.sp)
            Text("Dane konta zostają tylko na tym telefonie – hasło jest zaszyfrowane i nie trafia do Rozmów. Za połączenia płacisz operatorowi według jego cennika.",
                color = SMuted, fontSize = 12.sp)
            if (SipPhone.accountLabel != null) {
                Text("${if (SipPhone.registered) "●" else "○"} ${SipPhone.accountLabel} · ${SipPhone.registration}",
                    color = if (SipPhone.registered) SLime else SMuted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            OutlinedTextField(server, { server = it.trim() }, label = { Text("Serwer SIP, np. sip.operator.pl") }, singleLine = true, colors = fieldColors, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            OutlinedTextField(username, { username = it.trim() }, label = { Text("Login (użytkownik SIP)") }, singleLine = true, colors = fieldColors, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, { password = it }, label = { Text("Hasło SIP") }, singleLine = true, colors = fieldColors, modifier = Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            OutlinedTextField(domain, { domain = it.trim() }, label = { Text("Domena (opcjonalnie, gdy inna niż serwer)") }, singleLine = true, colors = fieldColors, modifier = Modifier.fillMaxWidth())
            Text("Transport", color = SMuted, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("udp" to "UDP", "tcp" to "TCP", "tls" to "TLS").forEach { (value, label) ->
                    FilterChip(selected = transport == value, onClick = { transport = value }, label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = SLime, selectedLabelColor = SInk, labelColor = SSoft))
                }
            }
            Button(onClick = {
                if (server.isBlank() || username.isBlank() || password.isBlank()) { message = "Wpisz serwer, login i hasło od operatora."; return@Button }
                val account = SipAccountData(server, username, password, domain, transport)
                SipStore.save(context, account)
                SipPhone.apply(context, account)
                message = "Zapisano. Łączę z operatorem…"
            }, colors = ButtonDefaults.buttonColors(containerColor = SLime, contentColor = SInk)) { Text("Zapisz i połącz") }
            if (SipPhone.accountLabel != null) {
                TextButton(onClick = { SipPhone.remove(context); server = ""; username = ""; password = ""; domain = ""; message = "Usunięto konto SIP z tego telefonu." }) {
                    Text("Usuń konto SIP z telefonu", color = SError)
                }
            }
            if (message.isNotBlank()) Text(message, color = SMuted, fontSize = 12.sp)
        }
    }
}

@Composable
fun SipDialerScreen(onBack: () -> Unit, onOpenSettings: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var number by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<String?>(null) }
    val micLauncher = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        val target = pending; pending = null
        if (!granted) message = "Bez zgody na mikrofon nie da się rozmawiać."
        else if (target == "accept") SipPhone.accept()
        else if (target != null) message = SipPhone.dial(context, target) ?: ""
    }
    fun withMic(action: String) { if (hasMic(context)) { if (action == "accept") SipPhone.accept() else message = SipPhone.dial(context, action) ?: "" } else { pending = action; micLauncher.launch(Manifest.permission.RECORD_AUDIO) } }
    val inCall = SipPhone.call != null

    Column(Modifier.fillMaxSize().background(SInk)) {
        Row(Modifier.fillMaxWidth().background(SPanel).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!inCall) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Wróć", tint = SLime) }
            Column(Modifier.weight(1f).padding(start = 6.dp)) {
                Text("Telefon", color = SSoft, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(SipPhone.accountLabel?.let { "$it · ${if (SipPhone.registered) "połączono" else SipPhone.registration}" } ?: "Brak konta SIP",
                    color = if (SipPhone.registered) SLime else SMuted, fontSize = 11.sp, maxLines = 1)
            }
            if (!inCall) TextButton(onClick = onOpenSettings) { Text("Konto", color = SLime) }
        }
        Column(Modifier.fillMaxSize().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (inCall) {
                Spacer(Modifier.height(30.dp))
                Text(SipPhone.callPeer, color = SSoft, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text(SipPhone.callState, color = SMuted, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.weight(1f))
                if (SipPhone.incoming) {
                    Row(horizontalArrangement = Arrangement.spacedBy(60.dp)) {
                        RoundAction("Odrzuć", SError, Icons.Default.CallEnd) { SipPhone.decline() }
                        RoundAction("Odbierz", SLime, Icons.Default.Call) { withMic("accept") }
                    }
                } else {
                    DialPad { SipPhone.dtmf(it) }
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalButton(onClick = { SipPhone.toggleMute() }, colors = ButtonDefaults.filledTonalButtonColors(containerColor = if (SipPhone.muted) SSoft else SPanel2, contentColor = if (SipPhone.muted) SInk else SSoft)) { Text(if (SipPhone.muted) "Wyciszony" else "Mikrofon") }
                        FilledTonalButton(onClick = { SipPhone.toggleSpeaker() }, colors = ButtonDefaults.filledTonalButtonColors(containerColor = if (SipPhone.speaker) SSoft else SPanel2, contentColor = if (SipPhone.speaker) SInk else SSoft)) { Text("Głośnik") }
                    }
                    Spacer(Modifier.height(16.dp))
                    RoundAction("Rozłącz", SError, Icons.Default.CallEnd) { SipPhone.hangup() }
                }
                Spacer(Modifier.height(24.dp))
            } else {
                if (SipPhone.accountLabel == null) {
                    Text("Aby dzwonić, podłącz swoje konto SIP od operatora.", color = SMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 20.dp))
                    Button(onClick = onOpenSettings, modifier = Modifier.padding(top = 12.dp), colors = ButtonDefaults.buttonColors(containerColor = SLime, contentColor = SInk)) { Text("Podłącz konto SIP") }
                }
                Spacer(Modifier.weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(number.ifEmpty { "Numer lub adres SIP" }, color = if (number.isEmpty()) SMuted else SSoft, fontSize = if (number.length > 14) 22.sp else 30.sp,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1)
                    if (number.isNotEmpty()) IconButton(onClick = { number = number.dropLast(1) }) { Icon(Icons.Default.Backspace, contentDescription = "Usuń cyfrę", tint = SMuted) }
                }
                if (message.isNotBlank()) Text(message, color = SError, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(16.dp))
                DialPad(onLongZero = { number += "+" }) { number += it }
                Spacer(Modifier.height(18.dp))
                RoundAction("Zadzwoń", SLime, Icons.Default.Call) { withMic(number) }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun DialPad(onLongZero: (() -> Unit)? = null, onDigit: (Char) -> Unit) {
    val rows = listOf("123", "456", "789", "*0#")
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                row.forEach { digit ->
                    Surface(onClick = { onDigit(digit) }, shape = CircleShape, color = SPanel2, modifier = Modifier.size(70.dp)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Text(digit.toString(), color = SSoft, fontSize = 26.sp)
                            if (digit == '0' && onLongZero != null) TextButton(onClick = onLongZero, contentPadding = PaddingValues(0.dp), modifier = Modifier.height(16.dp)) {
                                Text("+", color = SMuted, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoundAction(label: String, color: Color, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(onClick = onClick, shape = CircleShape, color = color, modifier = Modifier.size(70.dp)) {
            Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = label, tint = if (color == SLime) SInk else Color.White) }
        }
        Text(label, color = SSoft, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }
}
