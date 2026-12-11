package pl.rozmowy.lite

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/** Logowanie: e-mail, login szkolny albo nowe konto. */
class LoginActivity : Activity() {
    private var mode = "email" // email | school | register

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.load(this)?.let { Api.session = it; openHome(); return }
        render()
    }

    private fun openHome() { startActivity(Intent(this, HomeActivity::class.java)); finish() }

    private fun render() {
        val root = column(24)
        root.add(brand(), width = dp(48))
        root.add(text("Rozmowy Lite", 26f, SOFT, true), 18)
        root.add(text(when (mode) {
            "school" -> "Kod szkoły, login i hasło dostajesz od nauczyciela."
            "register" -> "Załóż konto, aby rozmawiać z innymi."
            else -> "Lekka wersja Rozmów na starsze telefony."
        }, 13f, MUTED), 4)

        val name = field("Nazwa wyświetlana")
        val phone = field("Numer telefonu, np. +48500123456").apply { inputType = android.text.InputType.TYPE_CLASS_PHONE }
        val code = field("Kod szkoły")
        val email = field(if (mode == "school") "Login, np. jan.kowalski" else "Adres e-mail", email = true)
        val password = field(if (mode == "register") "Hasło (min. 6 znaków)" else "Hasło", password = true)
        val terms = CheckBox(this).apply { text = "Akceptuję regulamin i politykę prywatności oraz mam co najmniej 16 lat"; setTextColor(SOFT) }
        val message = text("", 13f, ERROR)

        if (mode == "register") { root.add(name, 20); root.add(phone, 10) }
        if (mode == "school") root.add(code, 20)
        root.add(email, if (mode == "email") 20 else 10)
        root.add(password, 10)
        if (mode == "register") {
            root.add(terms, 10)
            root.add(link("Przeczytaj regulamin") { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Api.TERMS_URL))) })
        }
        root.add(message, 10)

        val submit = button(if (mode == "register") "Utwórz konto" else "Zaloguj się") {}
        submit.setOnClickListener {
            message.text = ""
            val pw = password.text.toString()
            val address = when (mode) {
                "school" -> if (code.text.isBlank() || email.text.isBlank()) "" else Api.schoolEmail(email.text.toString(), code.text.toString())
                else -> email.text.toString().trim().lowercase(Locale.ROOT)
            }
            if (address.isBlank() || pw.isBlank()) { message.text = "Uzupełnij wszystkie pola."; return@setOnClickListener }
            if (mode == "register") {
                val phoneNumber = normalizePhone(phone.text.toString())
                if (name.text.trim().length < 2 || phoneNumber.length < 8) { message.text = "Podaj nazwę i numer telefonu z kierunkowym."; return@setOnClickListener }
                if (!terms.isChecked) { message.text = "Zaakceptuj regulamin."; return@setOnClickListener }
            }
            submit.isEnabled = false; submit.text = "Chwila…"
            bg({
                if (mode == "register") {
                    Api.signUp(address, pw)
                    val uid = Api.session!!.uid
                    Api.commit(org.json.JSONArray().put(Api.write("users/$uid",
                        Api.fields("displayName" to Api.s(name.text.toString().trim().take(32)), "phoneNumber" to Api.s(normalizePhone(phone.text.toString())),
                            "termsVersion" to Api.s(Api.TERMS_VERSION)),
                        serverTimes = listOf("createdAt", "termsAcceptedAt"))))
                } else Api.signIn(address, pw)
            }) { result ->
                submit.isEnabled = true; submit.text = if (mode == "register") "Utwórz konto" else "Zaloguj się"
                result.onSuccess { Prefs.save(this, Api.session!!); openHome() }
                    .onFailure { message.text = if (mode == "school") "Nie udało się zalogować. Sprawdź kod szkoły, login i hasło." else Api.friendlyError(it) }
            }
        }
        root.add(submit, 16)

        if (mode != "register") root.add(link(if (mode == "school") "Mam zwykłe konto · zaloguj się e-mailem" else "🎓 Zaloguj się loginem szkolnym", BLUE) {
            mode = if (mode == "school") "email" else "school"; render()
        }, 8)
        if (mode != "school") root.add(link(if (mode == "register") "Mam już konto · Zaloguj się" else "Nie masz konta? Zarejestruj się") {
            mode = if (mode == "register") "email" else "register"; render()
        })
        root.add(text("Konto dla dziecka i szkołę założysz w pełnej wersji Rozmów lub na rozmowy-android.web.app.", 11f, MUTED), 12)

        setContentView(ScrollView(this).apply { setBackgroundColor(INK); isFillViewport = true; fitsSystemWindows = true; addView(root) })
    }
}

fun normalizePhone(raw: String): String {
    val digits = raw.filter { it.isDigit() || it == '+' }
    return when {
        digits.startsWith("+") -> digits
        digits.startsWith("00") -> "+" + digits.drop(2)
        digits.length == 9 -> "+48$digits"
        else -> digits
    }
}

