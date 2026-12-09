package pl.rozmowy.app

import android.content.Context

/**
 * Ostatnio używane konta na tym telefonie – tylko adresy/loginy, nigdy hasła.
 * Pozwalają szybko przelogować się na inne konto.
 */
object RecentAccounts {
    private const val PREFS = "recent_accounts"
    private const val KEY = "emails"
    private const val MAX = 5

    fun list(context: Context): List<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()
            .split('\n').filter { it.isNotBlank() }

    fun add(context: Context, email: String) {
        val clean = email.trim().lowercase()
        if (clean.isBlank()) return
        save(context, (listOf(clean) + list(context).filter { it != clean }).take(MAX))
    }

    fun remove(context: Context, email: String) = save(context, list(context).filter { it != email })

    private fun save(context: Context, emails: List<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, emails.joinToString("\n")).apply()
    }

    /** Dla loginu szkolnego: (login, kod szkoły), inaczej null. */
    fun schoolParts(email: String): Pair<String, String>? {
        if (!email.endsWith("@$SCHOOL_DOMAIN")) return null
        val local = email.substringBefore('@')
        val dot = local.lastIndexOf('.')
        return if (dot <= 0) null else local.substring(0, dot) to local.substring(dot + 1)
    }

    fun label(email: String): String = schoolParts(email)?.let { (login, code) -> "🎓 $login · $code" } ?: email
}
