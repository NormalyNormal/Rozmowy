package pl.rozmowy.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import java.util.Date
import kotlin.math.sqrt

/** Ustawienie „Dodawanie przez zbliżenie” – musi być włączone u obu osób. */
object NearbyPrefs {
    private const val FILE = "rozmowy_nearby"
    fun enabled(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("enabled", false)
    fun setEnabled(context: Context, value: Boolean) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean("enabled", value).apply()
}

fun nearbyPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

fun hasNearbyPermissions(context: Context) =
    nearbyPermissions().all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

private val SERVICE_UUID: ParcelUuid = ParcelUuid.fromString("6f7a6d6f-7779-4100-8000-00805f9b34fb")
/** Sygnał silniejszy niż ten próg oznacza telefon w odległości mniej więcej metra. */
private const val NEAR_RSSI = -62
private const val NEAR_WINDOW_MS = 6_000L
private const val SHAKE_MATCH_MS = 10_000L

/**
 * Działa, gdy aplikacja jest otwarta, a ustawienie jest włączone:
 * 1. rozgłasza przez Bluetooth LE losowy token tej sesji i nasłuchuje tokenów innych telefonów,
 * 2. po potrząśnięciu zapisuje w bumps/{uid}, które tokeny są teraz bardzo blisko,
 * 3. jeśli druga osoba też potrząsnęła i widzi nasz token – oboje dodajecie się do kontaktów.
 */
class NearbyAdder(
    context: Context,
    private val db: FirebaseFirestore,
    private val me: FirebaseUser,
    private val myName: () -> String,
    private val onStatus: (String) -> Unit,
    private val onAdded: (String) -> Unit
) : SensorEventListener {
    private val appContext = context.applicationContext
    private val token = ByteArray(8).also { java.security.SecureRandom().nextBytes(it) }
    private val tokenHex = token.joinToString("") { "%02x".format(it) }
    private val seen = mutableMapOf<String, Long>() // token -> ostatni czas „blisko”
    private val adapter = (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private val sensors = appContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private var lastShake = 0L
    private var bumpListener: ListenerRegistration? = null
    private val added = mutableSetOf<String>()
    private var lastBumps: List<com.google.firebase.firestore.DocumentSnapshot> = emptyList()

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) { onStatus("Ten telefon nie może rozgłaszać Bluetooth (kod $errorCode).") }
    }
    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val data = result.scanRecord?.getServiceData(SERVICE_UUID) ?: return
            if (data.size != 8 || result.rssi < NEAR_RSSI) return
            seen[data.joinToString("") { "%02x".format(it) }] = System.currentTimeMillis()
        }
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (adapter == null || !adapter.isEnabled) { onStatus("Włącz Bluetooth, aby dodawać znajomych przez zbliżenie."); return false }
        if (!hasNearbyPermissions(appContext)) { onStatus("Brak zgody na Bluetooth w pobliżu."); return false }
        runCatching {
            adapter.bluetoothLeAdvertiser?.startAdvertising(
                AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_LOW).setConnectable(false).build(),
                AdvertiseData.Builder().addServiceData(SERVICE_UUID, token).setIncludeDeviceName(false).build(),
                advertiseCallback
            )
            adapter.bluetoothLeScanner?.startScan(
                listOf(ScanFilter.Builder().setServiceData(SERVICE_UUID, ByteArray(0), ByteArray(0)).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                scanCallback
            )
        }.onFailure { onStatus("Nie udało się uruchomić Bluetooth: ${it.localizedMessage}"); return false }
        sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        // Ktoś obok potrząsnął i widzi mój token?
        bumpListener = db.collection("bumps").whereArrayContains("near", tokenHex).addSnapshotListener { snapshot, _ ->
            lastBumps = snapshot?.documents.orEmpty()
            matchBumps()
        }
        return true
    }

    /** Dopasowanie: oboje potrząsnęli w ciągu kilku sekund i widzą się nawzajem blisko. */
    private fun matchBumps() {
        val now = System.currentTimeMillis()
        if (now - lastShake > SHAKE_MATCH_MS) return
        lastBumps.forEach { doc ->
            val otherToken = doc.getString("token") ?: return@forEach
            val at = doc.getTimestamp("at")?.toDate()?.time ?: return@forEach
            if (doc.id == me.uid || kotlin.math.abs(at - lastShake) > SHAKE_MATCH_MS) return@forEach
            if (isNear(otherToken) || (seen[otherToken] ?: 0L) > lastShake - NEAR_WINDOW_MS) addContact(doc.id, doc.getString("name") ?: "znajomego")
        }
    }

    private fun isNear(tokenHex: String) = (seen[tokenHex] ?: 0L) > System.currentTimeMillis() - NEAR_WINDOW_MS

    private fun addContact(uid: String, name: String) {
        if (!added.add(uid)) return
        db.collection("users").document(me.uid).collection("contacts").document(uid)
            .set(mapOf("createdAt" to FieldValue.serverTimestamp()))
            .addOnSuccessListener { onAdded(name) }
            .addOnFailureListener { added.remove(uid); onStatus("Nie udało się dodać $name.") }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val (x, y, z) = Triple(event.values[0], event.values[1], event.values[2])
        val g = sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH
        val now = System.currentTimeMillis()
        if (g < 2.4f || now - lastShake < 1500) return
        lastShake = now
        val near = seen.filterValues { it > now - NEAR_WINDOW_MS }.keys.toList().take(10)
        if (near.isEmpty()) { onStatus("Nie widzę nikogo obok. Zbliż telefony na ok. metr – znajomy też musi mieć włączone dodawanie przez zbliżenie."); return }
        onStatus("Potrząśnięto! Szukam znajomego obok…")
        db.collection("bumps").document(me.uid).set(mapOf(
            "token" to tokenHex, "near" to near, "name" to myName().take(32), "at" to Timestamp(Date(now))
        ))
        matchBumps()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    @SuppressLint("MissingPermission")
    fun stop() {
        sensors.unregisterListener(this)
        bumpListener?.remove()
        runCatching { adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback) }
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        db.collection("bumps").document(me.uid).delete()
    }
}
