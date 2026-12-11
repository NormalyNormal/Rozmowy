package pl.rozmowy.lite

import android.app.Activity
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Msg(val id: String, val sender: String, val text: String, val time: Long, val replyText: String?, val replySender: String?, val reactions: List<String>)

/** Czat: ostatnie 60 wiadomości, odświeżane co 3 s. Dotknij wiadomości, aby na nią odpowiedzieć. */
class ChatActivity : Activity() {
    private lateinit var chatId: String
    private lateinit var kind: String
    private var members = emptyList<String>()
    private var teachers = emptyList<String>()
    private var muted = emptyList<String>()
    private var memberNames = emptyMap<String, String>()
    private var messages = emptyList<Msg>()
    private var replyTo: Msg? = null
    private var sending = false
    private val adapter = MsgAdapter()
    private lateinit var list: ListView
    private lateinit var input: android.widget.EditText
    private lateinit var replyBar: TextView
    private lateinit var composer: LinearLayout
    private lateinit var blocked: TextView
    private lateinit var status: TextView
    private val me get() = Api.session?.uid.orEmpty()
    private val poller: () -> Unit = { load(); schedule() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Api.session == null) Api.session = Prefs.load(this)
        chatId = intent.getStringExtra("id") ?: return finish()
        kind = intent.getStringExtra("kind") ?: "direct"
        members = intent.getStringArrayExtra("members")?.toList().orEmpty()

        val root = column(0)
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(PANEL); setPadding(dp(4), dp(8), dp(12), dp(8)) }
        header.add(link("‹", LIME) { finish() }.apply { textSize = 26f }, width = dp(44))
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.add(text(intent.getStringExtra("title") ?: "Rozmowa", 17f, SOFT, true))
        titles.add(text(when (kind) { "news" -> "Ogłoszenia klasy"; "class" -> "Czat klasy"; "direct", "new" -> "Prywatna rozmowa"; else -> "Grupa" }, 11f, MUTED))
        header.add(titles, weight = 1f)
        root.add(header)

        list = ListView(this).apply {
            this.adapter = this@ChatActivity.adapter; divider = null; dividerHeight = 0
            transcriptMode = ListView.TRANSCRIPT_MODE_NORMAL; isStackFromBottom = true
            setPadding(dp(10), dp(6), dp(10), dp(6)); clipToPadding = false
            setOnItemClickListener { _, _, position, _ -> replyTo = messages[position]; showReply() }
        }
        root.add(list, weight = 1f)
        status = text("", 12f, MUTED).apply { setPadding(dp(14), dp(4), dp(14), 0) }
        root.add(status)
        replyBar = text("", 12f, LIME).apply {
            setBackgroundColor(PANEL); setPadding(dp(14), dp(8), dp(14), dp(4)); visibility = View.GONE
            setOnClickListener { replyTo = null; showReply() }
        }
        root.add(replyBar)
        blocked = text("", 13f, MUTED).apply { setBackgroundColor(PANEL); setPadding(dp(16), dp(16), dp(16), dp(16)); visibility = View.GONE }
        root.add(blocked)
        composer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(PANEL); setPadding(dp(10), dp(8), dp(10), dp(8)) }
        input = field("Napisz wiadomość…").apply { setSingleLine(false); maxLines = 4 }
        composer.add(input, weight = 1f)
        composer.add(button("Wyślij") { send() }.apply { setPadding(dp(14), 0, dp(14), 0) }, width = ViewGroup.LayoutParams.WRAP_CONTENT).let {
            (it.layoutParams as LinearLayout.LayoutParams).leftMargin = dp(8)
        }
        root.add(composer)
        setContentView(root)
    }

    override fun onResume() { super.onResume(); load(); schedule() }
    override fun onPause() { super.onPause(); cancelLater(poller) }
    private fun schedule() { cancelLater(poller); later(3_000, poller) }

    private fun showReply() {
        val r = replyTo
        replyBar.visibility = if (r == null) View.GONE else View.VISIBLE
        if (r != null) replyBar.text = "↩ Odpowiadasz ${nameOf(r.sender)}: ${r.text.take(60)}   ✕"
    }

    private fun nameOf(uid: String) = if (uid == me) "Ty" else memberNames[uid] ?: HomeActivity.names[uid] ?: "Użytkownik"

    private fun load() {
        if (kind == "new") { applyRules(); return } // rozmowa powstanie przy pierwszej wiadomości
        bg({
            val chat = Api.get("chats/$chatId")
            val docs = Api.query("chats/$chatId", JSONObject()
                .put("from", JSONArray().put(JSONObject().put("collectionId", "messages")))
                .put("orderBy", JSONArray().put(JSONObject().put("field", JSONObject().put("fieldPath", "createdAt")).put("direction", "DESCENDING")))
                .put("limit", 60))
            val msgs = docs.map { d ->
                val reactions = d.optJSONObject("fields")?.optJSONObject("reactions")?.optJSONObject("mapValue")?.optJSONObject("fields")
                val emoji = reactions?.keys()?.asSequence()?.mapNotNull { reactions.optJSONObject(it)?.optString("stringValue", null) }?.filter { it.isNotBlank() }?.toList().orEmpty()
                Msg(d.id(), d.str("senderId") ?: "", d.str("text") ?: "", d.time("createdAt").takeIf { it > 0 } ?: System.currentTimeMillis(),
                    d.str("replyToText"), d.str("replyToSender"), emoji)
            }.reversed()
            msgs.map { it.sender }.distinct().filter { it != me && it !in HomeActivity.names }.forEach { HomeActivity.nameOf(it) }
            chat to msgs
        }) { result ->
            result.onSuccess { (chat, msgs) ->
                if (chat != null) {
                    members = chat.strings("members"); teachers = chat.strings("teachers"); muted = chat.strings("muted"); memberNames = chat.stringMap("memberNames")
                }
                val changed = msgs.size != messages.size || msgs.lastOrNull()?.id != messages.lastOrNull()?.id || msgs.map { it.reactions } != messages.map { it.reactions }
                messages = msgs
                if (changed) adapter.notifyDataSetChanged()
                if (!sending) status.text = if (msgs.isEmpty()) "Brak wiadomości. Napisz pierwszą!" else ""
                applyRules()
            }.onFailure { status.text = Api.friendlyError(it) }
        }
    }

    /** Ogłoszenia: piszą tylko nauczyciele. Wyciszony uczeń czyta, ale nie pisze. */
    private fun applyRules() {
        val note = when {
            kind == "news" && me !in teachers -> "W ogłoszeniach piszą tylko nauczyciele."
            (kind == "class" || kind == "news") && me in muted -> "Nauczyciel wyciszył Cię w tym czacie – możesz czytać, ale nie pisać."
            else -> null
        }
        blocked.text = note ?: ""
        blocked.visibility = if (note == null) View.GONE else View.VISIBLE
        composer.visibility = if (note == null) View.VISIBLE else View.GONE
        if (kind == "new" && messages.isEmpty()) status.text = "Napisz pierwszą wiadomość."
    }

    private fun send() {
        val text = input.text.toString().trim()
        if (text.isEmpty() || sending) return
        sending = true; status.text = "Wysyłam…"
        val reply = replyTo
        bg({
            if (kind == "new" && Api.get("chats/$chatId") == null) {
                // Nowa rozmowa prywatna – taki sam dokument jak w pełnej wersji.
                Api.commit(JSONArray().put(Api.write("chats/$chatId", Api.fields("members" to Api.arr(members)), serverTimes = listOf("updatedAt"), mustNotExist = true)))
            }
            val fields = Api.fields("senderId" to Api.s(me), "text" to Api.s(text.take(2000)))
            if (reply != null) {
                fields.put("replyToText", Api.s(reply.text.take(200)))
                fields.put("replyToSender", Api.s((if (reply.sender == me) HomeActivity.names[me] ?: "Ty" else nameOf(reply.sender)).take(32)))
            }
            Api.commit(JSONArray().put(Api.write("chats/$chatId/messages/${Api.newId()}", fields, serverTimes = listOf("createdAt"), mustNotExist = true)))
            runCatching { Api.commit(JSONArray().put(Api.write("chats/$chatId", JSONObject(), serverTimes = listOf("updatedAt"), mask = emptyList()))) }
        }) { result ->
            sending = false
            result.onSuccess {
                input.setText(""); replyTo = null; showReply(); status.text = ""
                if (kind == "new") kind = "direct"
                load()
            }.onFailure { status.text = "Nie wysłano: " + Api.friendlyError(it) }
        }
    }

    private inner class MsgAdapter : BaseAdapter() {
        private val clock = SimpleDateFormat("HH:mm", Locale.getDefault())
        override fun getCount() = messages.size
        override fun getItem(position: Int) = messages[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val m = messages[position]
            val mine = m.sender == me
            val bubble = LinearLayout(this@ChatActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(if (mine) LIME else PANEL2, 16)
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }
            val ink = if (mine) INK else SOFT
            if (!mine && kind != "direct" && kind != "new") bubble.add(text(nameOf(m.sender), 11f, if (mine) INK else LIME, true))
            if (m.replyText != null) bubble.add(text("↩ ${m.replySender ?: ""}: ${m.replyText.take(80)}", 11f, if (mine) 0xFF3A4A33.toInt() else MUTED))
            bubble.add(text(m.text, 15f, ink))
            val meta = clock.format(Date(m.time)) + if (m.reactions.isNotEmpty()) "  " + m.reactions.joinToString("") else ""
            bubble.add(text(meta, 10f, if (mine) 0xFF3A4A33.toInt() else MUTED).apply { gravity = Gravity.END })
            return LinearLayout(this@ChatActivity).apply {
                layoutParams = android.widget.AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                gravity = if (mine) Gravity.END else Gravity.START
                setPadding(if (mine) dp(48) else 0, dp(3), if (mine) 0 else dp(48), dp(3))
                addView(bubble, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
    }
}
