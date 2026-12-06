package pl.rozmowy.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/** Przełącza ikonę na ekranie głównym: kolorowe „r.” dla konta Rozmowy Kids, zwykła dla pozostałych. */
object AppIcon {
    fun setKids(context: Context, kids: Boolean) {
        val pm = context.packageManager
        val kidsAlias = ComponentName(context, "pl.rozmowy.app.LauncherKids")
        val defaultAlias = ComponentName(context, "pl.rozmowy.app.LauncherDefault")
        val enabled = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val disabled = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val (on, off) = if (kids) kidsAlias to defaultAlias else defaultAlias to kidsAlias
        if (pm.getComponentEnabledSetting(on) == enabled) return
        // Najpierw włączamy nową ikonę, potem wyłączamy starą – aplikacja nigdy nie znika z listy.
        pm.setComponentEnabledSetting(on, enabled, PackageManager.DONT_KILL_APP)
        pm.setComponentEnabledSetting(off, disabled, PackageManager.DONT_KILL_APP)
    }
}
