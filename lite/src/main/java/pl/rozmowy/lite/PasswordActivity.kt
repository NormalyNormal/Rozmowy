package pl.rozmowy.lite

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.ScrollView
import org.json.JSONArray

/** Pierwsze logowanie loginem szkolnym: hasło startowe trzeba zamienić na własne. */
class PasswordActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = column(24)
        root.add(text("🔑", 36f))
        root.add(text("Ustaw swoje hasło", 24f, SOFT, true), 8)
        root.add(text("Hasło startowe od nauczyciela zamień na własne. Nie mów go nikomu.", 13f, MUTED), 4)
        val first = field("Nowe hasło (min. 6 znaków)", password = true)
        val second = field("Powtórz hasło", password = true)
        val message = text("", 13f, ERROR)
        root.add(first, 20); root.add(second, 10); root.add(message, 10)
        val save = button("Zapisz hasło") {}
        save.setOnClickListener {
            val pw = first.text.toString()
            message.text = when { pw.length < 6 -> "Hasło musi mieć co najmniej 6 znaków."; pw != second.text.toString() -> "Hasła się różnią."; else -> "" }
            if (message.text.isNotEmpty()) return@setOnClickListener
            save.isEnabled = false
            bg({
                Api.changePassword(pw)
                val uid = Api.session!!.uid
                Api.commit(JSONArray().put(Api.write("users/$uid", Api.fields("mustChangePassword" to Api.b(false)), mask = listOf("mustChangePassword"))))
            }) { result ->
                save.isEnabled = true
                result.onSuccess { Prefs.save(this, Api.session!!); toast("Hasło zapisane."); finish() }
                    .onFailure { message.text = Api.friendlyError(it) }
            }
        }
        root.add(save, 12)
        root.add(link("Wyloguj", MUTED) {
            Prefs.clear(this); Api.session = null
            startActivity(Intent(this, LoginActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)); finish()
        })
        setContentView(ScrollView(this).apply { setBackgroundColor(INK); isFillViewport = true; fitsSystemWindows = true; addView(root) })
    }

    @Deprecated("Activity API") override fun onBackPressed() { moveTaskToBack(true) }
}
