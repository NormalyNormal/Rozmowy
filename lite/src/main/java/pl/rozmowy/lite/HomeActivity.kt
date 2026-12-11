package pl.rozmowy.lite

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class Room(
    val id: String, val title: String, val kind: String, val members: List<String>,
    val names: Map<String, String>, val teachers: List<String>, val muted: List<String>, val updatedAt: Long
)

data class Profile(val name: String, val kid: Boolean, val schoolId: String, val schoolRole: String, val mustChangePassword: Boolean)

/** Lista rozmów i znajomych. Odświeża się co 15 s (Lite nie trzyma stałego połączenia). */
class HomeActivity : Activity() {
    private var rooms = emptyList<Room>()
    private var profile: Profile? = null
    private lateinit var status: TextView
    private lateinit var title: TextView
    private val adapter = RoomAdapter()
    private val refresher: () -> Unit = { load(); scheduleRefresh() }

    companion object {
        /** Nazwy użytkowników – wspólna pamięć dla listy i czatu. */
        val names = HashMap<String, String>()
        fun nameOf(uid: String): String? = names[uid] ?: runCatching { Api.get("users/$uid")?.str("displayName") }.getOrNull()?.also { names[uid] = it }
        private var indexedEmail = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Api.session == null) Api.session = Prefs.load(this)
        if (Api.session == null) { startActivity(Intent(this, LoginActivity::class.java)); finish(); return }

        val root = column(0)
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(PANEL); setPadding(dp(14), dp(10), dp(8), dp(10)) }
        header.add(brand(36), width = dp(36))
        title = text("Rozmowy Lite", 18f, SOFT, true).apply { setPadding(dp(12), 0, 0, 0) }
        header.add(title, weight = 1f)
        header.add(link("＋ Dodaj") { askAdd() }, width = ViewGroup.LayoutParams.WRAP_CONTENT)
        header.add(link("Konto", MUTED) { accountMenu() }, width = ViewGroup.LayoutParams.WRAP_CONTENT)
        root.add(header)
        status = text("Wczytuję…", 12f, MUTED).apply { setPadding(dp(16), dp(8), dp(16), dp(4)) }
        root.add(status)
        val list = ListView(this).apply {
            this.adapter = this@HomeActivity.adapter; divider = null; dividerHeight = 0; setPadding(dp(10), 0, dp(10), dp(10)); clipToPadding = false
            setOnItemClickListener { _, _, position, _ -> openRoom(rooms[position]) }
        }
        root.add(list, weight = 1f)
        setContentView(root)
    }

    override fun onResume() { super.onResume(); if (Api.session != null) { load(); scheduleRefresh() } }
    override fun onPause() { super.onPause(); cancelLater(refresher) }
    private fun scheduleRefresh() { cancelLater(refresher); later(15_000, refresher) }

    private fun load() {
        val uid = Api.session?.uid ?: return
        bg({
            val p = Api.get("users/$uid")
            val prof = Profile(p?.str("displayName") ?: "Użytkownik", p?.bool("kid") == true, p?.str("schoolId") ?: "", p?.str("schoolRole") ?: "", p?.bool("mustChangePassword") == true)
            names[uid] = prof.name
            // Żeby inni znaleźli to konto po e-mailu (jak w pełnej wersji).
            val email = Api.session!!.email
            if (!indexedEmail) {
                runCatching { Api.commit(JSONArray().put(Api.write("emailIndex/${email.lowercase(Locale.ROOT)}", Api.fields("uid" to Api.s(uid))))) }
                indexedEmail = true
            }
            val chats = Api.query("", JSONObject()
                .put("from", JSONArray().put(JSONObject().put("collectionId", "chats")))
                .put("where", JSONObject().put("fieldFilter", JSONObject()
                    .put("field", JSONObject().put("fieldPath", "members")).put("op", "ARRAY_CONTAINS").put("value", Api.s(uid))))
            ).map { d ->
                val members = d.strings("members")
                val type = d.str("type") ?: if (members.size == 2) "direct" else "group"
                val title = when (type) {
                    "direct" -> members.firstOrNull { it != uid }?.let { nameOf(it) } ?: "Rozmowa"
                    else -> d.str("title") ?: "Grupa"
                }
                Room(d.id(), title, type, members, d.stringMap("memberNames"), d.strings("teachers"), d.strings("muted"), d.time("updatedAt"))
            }
            // Znajomi, z którymi nie ma jeszcze rozmowy
            val direct = chats.filter { it.kind == "direct" }.flatMap { it.members }.toSet()
            val contacts = Api.list("users/$uid/contacts").map { it.id() }.filter { it !in direct && it != uid }.mapNotNull { other ->
                val name = nameOf(other) ?: return@mapNotNull null
                Room(listOf(uid, other).sorted().joinToString("_"), name, "new", listOf(uid, other).sorted(), emptyMap(), emptyList(), emptyList(), 0)
            }
            prof to (chats.sortedWith(compareBy<Room>({ if (it.kind == "news") 0 else if (it.kind == "class") 1 else 2 }, { -it.updatedAt })) + contacts.sortedBy { it.title.lowercase() })
        }) { result ->
            result.onSuccess { (prof, list) ->
                profile = prof
                if (prof.mustChangePassword) { startActivity(Intent(this, PasswordActivity::class.java)); return@onSuccess }
                title.text = prof.name
                rooms = list
                adapter.notifyDataSetChanged()
                status.text = when {
                    list.isEmpty() -> "Nie masz jeszcze rozmów. Dodaj kogoś przyciskiem „＋ Dodaj”."
                    prof.schoolRole == "student" -> "Login szkolny · piszesz z osobami ze swojej szkoły"
                    prof.kid -> "Rozmowy Kids · znajomych zatwierdza rodzic"
                    else -> "Rozmowy odświeżają się same co 15 sekund."
                }
            }.onFailure {
                if (it is ApiError && (it.code == 400 || it.code == 401)) { signOut(); return@onFailure }
                status.text = Api.friendlyError(it)
            }
        }
    }

    private fun openRoom(room: Room) {
        startActivity(Intent(this, ChatActivity::class.java)
            .putExtra("id", room.id).putExtra("title", room.title).putExtra("kind", room.kind)
            .putExtra("members", room.members.toTypedArray()))
    }

    private fun askAdd() {
        val prof = profile ?: return
        if (prof.kid) { toast("Na koncie dziecka znajomych dodaje rodzic – w pełnej wersji Rozmów."); return }
        val student = prof.schoolRole == "student"
        val input = field(if (student) "Login szkolny, np. jan.kowalski" else "Adres e-mail", email = true)
        AlertDialog.Builder(this)
            .setTitle(if (student) "Dodaj kogoś ze szkoły" else "Dodaj przez e-mail")
            .setView(LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) })
            .setPositiveButton("Dodaj") { _, _ ->
                val raw = input.text.toString().trim()
                val key = if (student && '@' !in raw) Api.schoolEmail(raw, prof.schoolId) else raw.lowercase(Locale.ROOT)
                if (key.isBlank()) return@setPositiveButton
                status.text = "Szukam…"
                val me = Api.session!!.uid
                bg({
                    val uid = Api.get("emailIndex/$key")?.str("uid")
                    if (uid == null || uid == me) null else {
                        val name = nameOf(uid) ?: return@bg null
                        runCatching { Api.commit(JSONArray().put(Api.write("users/$me/contacts/$uid", JSONObject(), serverTimes = listOf("createdAt"), mustNotExist = true))) }
                        Room(listOf(me, uid).sorted().joinToString("_"), name, "new", listOf(me, uid).sorted(), emptyMap(), emptyList(), emptyList(), 0)
                    }
                }) { result ->
                    result.onSuccess { room ->
                        if (room == null) { status.text = "Nie znaleziono konta $key."; return@onSuccess }
                        status.text = "Dodano: ${room.title}"
                        openRoom(room)
                    }.onFailure { status.text = Api.friendlyError(it) }
                }
            }
            .setNegativeButton("Anuluj", null).show()
    }

    private fun accountMenu() {
        val p = profile
        val who = Api.session?.email.orEmpty().let { e ->
            if (e.endsWith("@" + Api.SCHOOL_DOMAIN)) "login szkolny ${e.substringBefore('@').substringBeforeLast('.')} · kod ${e.substringBefore('@').substringAfterLast('.')}" else e
        }
        AlertDialog.Builder(this)
            .setTitle(p?.name ?: "Konto")
            .setMessage("Zalogowano jako $who.\n\nPełna wersja Rozmów (relacje, połączenia, mapa, szkoła) działa na Androidzie 7+ i na rozmowy-android.web.app.")
            .setPositiveButton("Przeloguj na inne konto") { _, _ -> signOut() }
            .setNegativeButton("Zamknij", null).show()
    }

    private fun signOut() {
        Prefs.clear(this); Api.session = null; names.clear(); indexedEmail = false
        startActivity(Intent(this, LoginActivity::class.java)); finish()
    }

    private inner class RoomAdapter : BaseAdapter() {
        override fun getCount() = rooms.size
        override fun getItem(position: Int) = rooms[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val room = rooms[position]
            val row = LinearLayout(this@HomeActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = rounded(PANEL, 14); setPadding(dp(12), dp(12), dp(12), dp(12))
            }
            row.add(avatar(when (room.kind) { "news" -> "📣"; "class" -> "📚"; "direct", "new" -> initials(room.title); else -> "#" },
                if (room.kind == "direct" || room.kind == "new") LIME else PANEL2), width = dp(42))
            val texts = LinearLayout(this@HomeActivity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
            texts.add(text(room.title, 15f, SOFT, true))
            texts.add(text(when (room.kind) {
                "news" -> "Ogłoszenia klasy"; "class" -> "Czat klasy · ${room.members.size} osób"
                "direct" -> "Prywatna rozmowa"; "new" -> "Znajomy · napisz pierwszą wiadomość"
                else -> "Grupa · ${room.members.size} osób"
            }, 12f, MUTED))
            row.add(texts, weight = 1f)
            row.add(text("›", 22f, LIME), width = ViewGroup.LayoutParams.WRAP_CONTENT)
            return LinearLayout(this@HomeActivity).apply {
                layoutParams = android.widget.AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setPadding(0, dp(4), 0, dp(4)); add(row)
            }
        }
    }
}
