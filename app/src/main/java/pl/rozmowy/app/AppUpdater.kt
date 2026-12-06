package pl.rozmowy.app

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

data class AppUpdate(val versionCode: Int, val versionName: String, val packageUrl: String, val releaseNotes: String)

private const val UPDATE_MANIFEST_URL = "https://rozmowy-android.web.app/update.json"
private const val APK_MIME = "application/vnd.android.package-archive"

fun checkForAppUpdate(onResult: (AppUpdate?, String) -> Unit) {
    Thread {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(UPDATE_MANIFEST_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 7000
                readTimeout = 7000
                requestMethod = "GET"
                setRequestProperty("Cache-Control", "no-cache")
            }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("Nie udało się sprawdzić aktualizacji (${connection.responseCode}).")
            }
            val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val latestVersion = json.optInt("versionCode", 0)
            val update = if (latestVersion > BuildConfig.VERSION_CODE) AppUpdate(
                versionCode = latestVersion,
                versionName = json.optString("versionName", latestVersion.toString()),
                packageUrl = json.getString("packageUrl"),
                releaseNotes = json.optString("releaseNotes", "Poprawki i usprawnienia.")
            ) else null
            Handler(Looper.getMainLooper()).post { onResult(update, if (update == null) "Masz aktualną wersję." else "Dostępna wersja ${update.versionName}.") }
        } catch (error: Exception) {
            Handler(Looper.getMainLooper()).post { onResult(null, error.localizedMessage ?: "Nie udało się sprawdzić aktualizacji.") }
        } finally {
            connection?.disconnect()
        }
    }.start()
}

fun downloadAndInstallUpdate(context: Context, update: AppUpdate, onStatus: (String) -> Unit) {
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
        onStatus("Zezwól aplikacji Rozmowy na instalowanie aktualizacji, a potem sprawdź ponownie.")
        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return
    }
    val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    val downloadDir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "")
    val archive = File(downloadDir, "Rozmowy-update.zip")
    val target = File(downloadDir, "Rozmowy-update.apk")
    archive.delete()
    target.delete()
    val request = DownloadManager.Request(Uri.parse(update.packageUrl))
        .setTitle("Rozmowy ${update.versionName}")
        .setDescription("Pobieranie aktualizacji…")
        .setMimeType("application/zip")
        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, "Rozmowy-update.zip")
    val downloadId = manager.enqueue(request)
    onStatus("Pobieram aktualizację ${update.versionName}…")
    Thread {
        val query = DownloadManager.Query().setFilterById(downloadId)
        var opened = false
        repeat(180) {
            Thread.sleep(1000)
            manager.query(query)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    when (cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            opened = true
                            Handler(Looper.getMainLooper()).post {
                                runCatching {
                                    ZipInputStream(archive.inputStream().buffered()).use { zip ->
                                        var apkFound = false
                                        while (true) {
                                            val entry = zip.nextEntry ?: break
                                            if (!entry.isDirectory && entry.name.substringAfterLast('/') == "Rozmowy.apk") {
                                                FileOutputStream(target).use { output -> zip.copyTo(output) }
                                                apkFound = true
                                                break
                                            }
                                        }
                                        check(apkFound) { "W archiwum nie ma pliku Rozmowy.apk." }
                                    }
                                    val apkUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
                                    val install = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(apkUri, APK_MIME)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(install)
                                }.onFailure { onStatus("Nie można przygotować instalatora: ${it.localizedMessage}") }
                            }
                            return@Thread
                        }
                        DownloadManager.STATUS_FAILED -> {
                            opened = true
                            val reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                            Handler(Looper.getMainLooper()).post { onStatus("Pobieranie nie powiodło się (kod $reason).") }
                            return@Thread
                        }
                    }
                }
            }
        }
        if (!opened) Handler(Looper.getMainLooper()).post { onStatus("Pobieranie trwa zbyt długo. Sprawdź połączenie z internetem i spróbuj ponownie.") }
    }.start()
}
