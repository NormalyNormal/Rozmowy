package pl.rozmowy.lite

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/*
 * Rozmowy Lite rozmawia z tą samą bazą co pełne Rozmowy, ale bez bibliotek Firebase:
 * logowanie przez Identity Toolkit, dane przez Firestore REST. Reguły bazy działają tak samo,
 * bo każde zapytanie niesie token zalogowanego użytkownika.
 */

class ApiError(val code: Int, message: String) : IOException(message)

data class Session(val uid: String, val email: String, val idToken: String, val refreshToken: String, val expiresAt: Long)

object Api {
    private const val KEY = "AIzaSyDJQvjeTCwkeGwHdH9dpKJusY6i3FoUo_k"
    private const val DOCS = "https://firestore.googleapis.com/v1/projects/rozmowy-android/databases/(default)/documents"
    private const val NAME_ROOT = "projects/rozmowy-android/databases/(default)/documents"
    const val SCHOOL_DOMAIN = "szkola.rozmowy-android.web.app"
    const val TERMS_VERSION = "2026-12-06"
    const val TERMS_URL = "https://rozmowy-android.web.app/regulamin.html"

    @Volatile var session: Session? = null

    fun schoolEmail(login: String, code: String) =
        "${login.trim().lowercase(Locale.ROOT)}.${code.trim().lowercase(Locale.ROOT)}@$SCHOOL_DOMAIN"

    // ---------- HTTP ----------

    private fun http(method: String, url: String, body: String?, contentType: String = "application/json", auth: Boolean = false): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        if (conn is HttpsURLConnection && Build.VERSION.SDK_INT < 21) conn.sslSocketFactory = Tls12Factory()
        conn.requestMethod = method
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.setRequestProperty("Accept", "application/json")
        if (auth) conn.setRequestProperty("Authorization", "Bearer ${freshToken()}")
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "$contentType; charset=utf-8")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        if (code !in 200..299) {
            val message = runCatching { JSONObject(text).getJSONObject("error").optString("message") }.getOrNull().orEmpty()
            throw ApiError(code, message.ifBlank { "HTTP $code" })
        }
        return if (text.isBlank()) JSONObject() else if (text.trimStart().startsWith("[")) JSONObject().put("items", JSONArray(text)) else JSONObject(text)
    }

    // ---------- Logowanie ----------

    private fun sessionFrom(json: JSONObject, email: String): Session = Session(
        uid = json.optString("localId", json.optString("user_id")),
        email = email,
        idToken = json.optString("idToken", json.optString("id_token")),
        refreshToken = json.optString("refreshToken", json.optString("refresh_token")),
        expiresAt = System.currentTimeMillis() + (json.optString("expiresIn", json.optString("expires_in", "3600")).toLongOrNull() ?: 3600) * 1000 - 60_000
    )

    fun signIn(email: String, password: String): Session {
        val body = JSONObject().put("email", email).put("password", password).put("returnSecureToken", true)
        return sessionFrom(http("POST", "https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=$KEY", body.toString()), email).also { session = it }
    }

    fun signUp(email: String, password: String): Session {
        val body = JSONObject().put("email", email).put("password", password).put("returnSecureToken", true)
        return sessionFrom(http("POST", "https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=$KEY", body.toString()), email).also { session = it }
    }

    fun changePassword(password: String) {
        val body = JSONObject().put("idToken", freshToken()).put("password", password).put("returnSecureToken", true)
        val s = session ?: throw ApiError(401, "Brak sesji")
        session = sessionFrom(http("POST", "https://identitytoolkit.googleapis.com/v1/accounts:update?key=$KEY", body.toString()), s.email)
    }

    @Synchronized
    fun freshToken(): String {
        val s = session ?: throw ApiError(401, "Zaloguj się ponownie")
        if (System.currentTimeMillis() < s.expiresAt) return s.idToken
        val form = "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(s.refreshToken, "UTF-8")
        val json = http("POST", "https://securetoken.googleapis.com/v1/token?key=$KEY", form, "application/x-www-form-urlencoded")
        session = sessionFrom(json, s.email)
        return session!!.idToken
    }

    fun friendlyError(e: Throwable): String {
        val m = e.message.orEmpty()
        return when {
            m.contains("INVALID_LOGIN_CREDENTIALS") || m.contains("INVALID_PASSWORD") || m.contains("EMAIL_NOT_FOUND") -> "Nieprawidłowy e-mail, login lub hasło."
            m.contains("EMAIL_EXISTS") -> "To konto już istnieje. Zaloguj się."
            m.contains("WEAK_PASSWORD") -> "Hasło musi mieć co najmniej 6 znaków."
            m.contains("INVALID_EMAIL") -> "Nieprawidłowy adres e-mail."
            m.contains("TOO_MANY_ATTEMPTS") -> "Za dużo prób. Spróbuj za chwilę."
            m.contains("CREDENTIAL_TOO_OLD") || m.contains("TOKEN_EXPIRED") -> "Zaloguj się ponownie i od razu zmień hasło."
            e is ApiError && e.code == 403 -> "Brak uprawnień do tej czynności."
            e is ApiError && e.code == 404 -> "Nie znaleziono."
            e is ApiError -> m
            else -> "Brak połączenia z internetem."
        }
    }

    // ---------- Firestore ----------

    fun name(path: String) = "$NAME_ROOT/$path"

    /** Dokument albo null, gdy go nie ma. */
    fun get(path: String): JSONObject? = try {
        http("GET", "$DOCS/$path", null, auth = true)
    } catch (e: ApiError) {
        if (e.code == 404) null else throw e
    }

    fun list(path: String): List<JSONObject> {
        val json = http("GET", "$DOCS/$path?pageSize=300", null, auth = true)
        val docs = json.optJSONArray("documents") ?: return emptyList()
        return (0 until docs.length()).map { docs.getJSONObject(it) }
    }

    fun query(parentPath: String, structuredQuery: JSONObject): List<JSONObject> {
        val url = if (parentPath.isEmpty()) "$DOCS:runQuery" else "$DOCS/$parentPath:runQuery"
        val result = http("POST", url, JSONObject().put("structuredQuery", structuredQuery).toString(), auth = true).optJSONArray("items") ?: return emptyList()
        return (0 until result.length()).mapNotNull { result.getJSONObject(it).optJSONObject("document") }
    }

    fun commit(writes: JSONArray) {
        http("POST", "$DOCS:commit", JSONObject().put("writes", writes).toString(), auth = true)
    }

    /** Zapis dokumentu z polami i (opcjonalnie) znacznikiem czasu serwera. */
    fun write(path: String, fields: JSONObject, serverTimes: List<String> = emptyList(), mustNotExist: Boolean = false, mask: List<String>? = null): JSONObject {
        val w = JSONObject().put("update", JSONObject().put("name", name(path)).put("fields", fields))
        if (serverTimes.isNotEmpty()) w.put("updateTransforms", JSONArray().apply {
            serverTimes.forEach { put(JSONObject().put("fieldPath", it).put("setToServerValue", "REQUEST_TIME")) }
        })
        if (mustNotExist) w.put("currentDocument", JSONObject().put("exists", false))
        if (mask != null) w.put("updateMask", JSONObject().put("fieldPaths", JSONArray(mask)))
        return w
    }

    fun newId(): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val random = SecureRandom()
        return (1..20).map { chars[random.nextInt(chars.length)] }.joinToString("")
    }

    // Kodowanie wartości
    fun s(v: String) = JSONObject().put("stringValue", v)
    fun b(v: Boolean) = JSONObject().put("booleanValue", v)
    fun arr(values: List<String>) = JSONObject().put("arrayValue", JSONObject().put("values", JSONArray().apply { values.forEach { put(s(it)) } }))
    fun fields(vararg pairs: Pair<String, JSONObject>) = JSONObject().apply { pairs.forEach { put(it.first, it.second) } }
}

// Odczyt pól dokumentu Firestore
fun JSONObject.id(): String = optString("name").substringAfterLast('/')
private fun JSONObject.f(key: String): JSONObject? = optJSONObject("fields")?.optJSONObject(key)
fun JSONObject.str(key: String): String? = f(key)?.optString("stringValue", null)
fun JSONObject.bool(key: String): Boolean = f(key)?.optBoolean("booleanValue", false) ?: false
fun JSONObject.strings(key: String): List<String> {
    val values = f(key)?.optJSONObject("arrayValue")?.optJSONArray("values") ?: return emptyList()
    return (0 until values.length()).mapNotNull { values.getJSONObject(it).optString("stringValue", null) }
}
fun JSONObject.stringMap(key: String): Map<String, String> {
    val map = f(key)?.optJSONObject("mapValue")?.optJSONObject("fields") ?: return emptyMap()
    return map.keys().asSequence().mapNotNull { k -> map.optJSONObject(k)?.optString("stringValue", null)?.let { k to it } }.toMap()
}
fun JSONObject.time(key: String): Long {
    val raw = f(key)?.optString("timestampValue", null) ?: return 0
    return runCatching {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(raw.take(19))!!.time
    }.getOrDefault(0)
}

// ---------- Wątki ----------

private val main = Handler(Looper.getMainLooper())

/** Robi [work] w tle, wynik (albo błąd) oddaje na wątek ekranu. */
fun <T> bg(work: () -> T, done: (Result<T>) -> Unit) {
    Thread { val r = runCatching(work); main.post { done(r) } }.start()
}

fun later(ms: Long, action: () -> Unit) = main.postDelayed(action, ms)
fun cancelLater(action: () -> Unit) = main.removeCallbacks(action)

// ---------- Zapamiętana sesja ----------

object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("lite", Context.MODE_PRIVATE)
    fun save(c: Context, s: Session) = p(c).edit().putString("uid", s.uid).putString("email", s.email).putString("id", s.idToken)
        .putString("refresh", s.refreshToken).putLong("exp", s.expiresAt).apply()
    fun load(c: Context): Session? {
        val pr = p(c)
        val refresh = pr.getString("refresh", null) ?: return null
        return Session(pr.getString("uid", "")!!, pr.getString("email", "")!!, pr.getString("id", "")!!, refresh, pr.getLong("exp", 0))
    }
    fun clear(c: Context) = p(c).edit().clear().apply()
}

/** Na Androidzie 4.4 TLS 1.2 jest dostępny, ale wyłączony – włączamy go ręcznie. */
private class Tls12Factory : SSLSocketFactory() {
    private val base: SSLSocketFactory = SSLContext.getInstance("TLSv1.2").apply { init(null, null, null) }.socketFactory
    private fun on(s: Socket): Socket { if (s is SSLSocket) s.enabledProtocols = arrayOf("TLSv1.2"); return s }
    override fun getDefaultCipherSuites(): Array<String> = base.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = base.supportedCipherSuites
    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean) = on(base.createSocket(s, host, port, autoClose))
    override fun createSocket(host: String, port: Int) = on(base.createSocket(host, port))
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int) = on(base.createSocket(host, port, localHost, localPort))
    override fun createSocket(host: InetAddress, port: Int) = on(base.createSocket(host, port))
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int) = on(base.createSocket(address, port, localAddress, localPort))
}
