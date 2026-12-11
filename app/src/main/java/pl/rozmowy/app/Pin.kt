package pl.rozmowy.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Szybkie przelogowanie PIN-em: hasło konta zostaje tylko na tym telefonie,
 * zaszyfrowane kluczem z PIN-u (PBKDF2 + AES-GCM), a całość jeszcze kluczem z Android Keystore.
 * Po 5 błędnych PIN-ach zapisane hasło jest kasowane.
 */
object PinVault {
    const val MAX_ATTEMPTS = 5
    private const val PREFS = "account_pins"
    private const val KEY_ALIAS = "rozmowy-pin"
    private const val ITERATIONS = 120_000

    sealed class Unlock {
        data class Password(val value: String) : Unlock()
        data class Wrong(val left: Int) : Unlock()
        object Locked : Unlock()
        object Missing : Unlock()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun id(email: String) = email.trim().lowercase()

    fun has(context: Context, email: String) = prefs(context).contains(id(email))

    fun remove(context: Context, email: String) = prefs(context).edit().remove(id(email)).apply()

    fun save(context: Context, email: String, password: String, pin: String): Boolean = runCatching {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val sealed = gcmEncrypt(pinKey(pin, salt), password.toByteArray())
        write(context, email, JSONObject().put("salt", b64(salt)).put("sealed", b64(sealed)).put("attempts", 0))
        true
    }.getOrDefault(false)

    fun unlock(context: Context, email: String, pin: String): Unlock {
        val entry = read(context, email) ?: return Unlock.Missing
        val opened = runCatching {
            String(gcmDecrypt(pinKey(pin, unb64(entry.getString("salt"))), unb64(entry.getString("sealed"))))
        }.getOrNull()
        if (opened != null) {
            if (entry.optInt("attempts") != 0) write(context, email, entry.put("attempts", 0))
            return Unlock.Password(opened)
        }
        val attempts = entry.optInt("attempts") + 1
        if (attempts >= MAX_ATTEMPTS) { remove(context, email); return Unlock.Locked }
        write(context, email, entry.put("attempts", attempts))
        return Unlock.Wrong(MAX_ATTEMPTS - attempts)
    }

    private fun read(context: Context, email: String): JSONObject? = runCatching {
        val stored = prefs(context).getString(id(email), null) ?: return null
        JSONObject(String(gcmDecrypt(deviceKey(), unb64(stored))))
    }.getOrNull()

    private fun write(context: Context, email: String, entry: JSONObject) {
        prefs(context).edit().putString(id(email), b64(gcmEncrypt(deviceKey(), entry.toString().toByteArray()))).apply()
    }

    private fun pinKey(pin: String, salt: ByteArray): SecretKey {
        val spec = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, 256)
        return SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
    }

    private fun deviceKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }

    /** iv (12 bajtów) + szyfrogram z tagiem. */
    private fun gcmEncrypt(key: SecretKey, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (key is SecretKeySpec) cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, ByteArray(12).also { SecureRandom().nextBytes(it) }))
        else cipher.init(Cipher.ENCRYPT_MODE, key)
        return cipher.iv + cipher.doFinal(data)
    }

    private fun gcmDecrypt(key: SecretKey, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data.copyOfRange(0, 12)))
        return cipher.doFinal(data.copyOfRange(12, data.size))
    }

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun unb64(text: String) = Base64.decode(text, Base64.NO_WRAP)
}

private fun isValidPin(pin: String) = pin.length in 4..6 && pin.all(Char::isDigit)

private val PinLime = Color(0xFFB7EE9D)
private val PinError = Color(0xFFFF9E91)

/** Okno „Przeloguj”: z PIN-em albo bez. */
@Composable
fun SwitchAccountDialog(currentUser: FirebaseUser, onDismiss: () -> Unit, onSwitch: () -> Unit) {
    val context = LocalContext.current
    val email = currentUser.email.orEmpty()
    var hasPin by remember { mutableStateOf(PinVault.has(context, email)) }
    var settingPin by remember { mutableStateOf(false) }
    if (settingPin) { SetPinDialog(currentUser, onDismiss = { settingPin = false }, onDone = onSwitch); return }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Przelogować na inne konto?") },
        text = {
            Column {
                Text(if (hasPin) "Na to konto wrócisz z listy ostatnich kont, wpisując PIN."
                     else "Z PIN-em wrócisz na to konto bez wpisywania hasła. Hasło zostanie tylko na tym telefonie, zaszyfrowane.")
                if (hasPin) TextButton(onClick = { PinVault.remove(context, email); hasPin = false }, contentPadding = PaddingValues(0.dp)) {
                    Text("Usuń PIN tego konta", color = PinError)
                }
            }
        },
        confirmButton = {
            if (!hasPin && email.isNotEmpty()) TextButton(onClick = { settingPin = true }) { Text("Ustaw PIN i przeloguj", color = PinLime) }
            else TextButton(onClick = onSwitch) { Text("Przeloguj", color = PinLime) }
        },
        dismissButton = {
            Row {
                if (!hasPin) TextButton(onClick = onSwitch) { Text("Bez PIN-u") }
                TextButton(onClick = onDismiss) { Text("Anuluj") }
            }
        }
    )
}

/** Ustawienie PIN-u: potwierdzenie hasłem (sprawdzane na serwerze), potem PIN dwa razy. */
@Composable
private fun SetPinDialog(currentUser: FirebaseUser, onDismiss: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val email = currentUser.email.orEmpty()
    var password by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var pin2 by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("PIN do konta") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Ustaw PIN do konta ${RecentAccounts.label(email)}. Po 5 błędnych PIN-ach zapisane hasło zostanie usunięte.", fontSize = 13.sp)
                OutlinedTextField(password, { password = it }, label = { Text("Hasło do tego konta") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                OutlinedTextField(pin, { pin = it.filter(Char::isDigit).take(6) }, label = { Text("PIN (4–6 cyfr)") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
                OutlinedTextField(pin2, { pin2 = it.filter(Char::isDigit).take(6) }, label = { Text("Powtórz PIN") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
                if (message.isNotBlank()) Text(message, color = PinError, fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                message = when {
                    password.isEmpty() -> "Wpisz hasło do tego konta."
                    !isValidPin(pin) -> "PIN musi mieć od 4 do 6 cyfr."
                    pin != pin2 -> "PIN-y się różnią."
                    else -> ""
                }
                if (message.isNotEmpty()) return@TextButton
                busy = true
                currentUser.reauthenticate(EmailAuthProvider.getCredential(email, password)).addOnCompleteListener { task ->
                    if (!task.isSuccessful) { busy = false; message = "Nieprawidłowe hasło."; return@addOnCompleteListener }
                    scope.launch {
                        val saved = withContext(Dispatchers.Default) { PinVault.save(context, email, password, pin) }
                        busy = false
                        if (saved) { password = ""; pin = ""; pin2 = ""; onDone() } else message = "Nie udało się zapisać PIN-u."
                    }
                }
            }) { Text(if (busy) "Chwila…" else "Ustaw PIN i przeloguj", color = PinLime) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Anuluj") } }
    )
}

/** Logowanie PIN-em na konto z listy ostatnich kont. */
@Composable
fun PinLoginDialog(auth: FirebaseAuth, email: String, onDismiss: () -> Unit, onPasswordInstead: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("🔒 ${RecentAccounts.label(email)}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Wpisz PIN do tego konta.", fontSize = 13.sp)
                OutlinedTextField(pin, { pin = it.filter(Char::isDigit).take(6) }, label = { Text("PIN") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
                if (message.isNotBlank()) Text(message, color = PinError, fontSize = 12.sp)
                TextButton(onClick = { onDismiss(); onPasswordInstead() }, contentPadding = PaddingValues(0.dp)) { Text("Zaloguj się hasłem") }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                if (!isValidPin(pin)) { message = "PIN ma od 4 do 6 cyfr."; return@TextButton }
                busy = true
                val entered = pin
                scope.launch {
                    when (val result = withContext(Dispatchers.Default) { PinVault.unlock(context, email, entered) }) {
                        is PinVault.Unlock.Password -> auth.signInWithEmailAndPassword(email, result.value).addOnCompleteListener { task ->
                            busy = false
                            if (task.isSuccessful) onDismiss()
                            else if (task.exception is FirebaseAuthInvalidCredentialsException) {
                                // Hasło zmieniło się gdzie indziej – stary zapis nie działa.
                                PinVault.remove(context, email)
                                message = "Hasło do konta się zmieniło. Zaloguj się hasłem i ustaw PIN ponownie."
                            } else message = "Nie udało się zalogować. Sprawdź internet."
                        }
                        is PinVault.Unlock.Wrong -> { busy = false; pin = ""; message = "Zły PIN. Zostało prób: ${result.left}." }
                        PinVault.Unlock.Locked -> { busy = false; pin = ""; message = "Za dużo błędnych PIN-ów. Zapisane hasło usunięto – zaloguj się hasłem." }
                        PinVault.Unlock.Missing -> { busy = false; message = "Brak PIN-u dla tego konta. Zaloguj się hasłem." }
                    }
                }
            }) { Text(if (busy) "Chwila…" else "Zaloguj się", color = PinLime) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Anuluj") } }
    )
}
