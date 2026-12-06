package pl.rozmowy.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.os.BatteryManager
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.zIndex
import androidx.activity.compose.BackHandler
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.TilesOverlay
import kotlin.math.roundToInt

private val MapInk = Color(0xFF10130F)
private val MapPanel = Color(0xFF191D18)
private val MapPanel2 = Color(0xFF242A22)
private val MapLime = Color(0xFFB7EE9D)
private val MapSoft = Color(0xFFE7EAE3)
private val MapMuted = Color(0xFF92998D)

data class FriendLocation(
    val uid: String,
    val name: String,
    val lat: Double,
    val lng: Double,
    val accuracy: Float,
    val battery: Int,
    val updatedAt: Long
)

/** Lokalne ustawienia udostępniania: czy włączone i kogo wyłączono z podglądu. */
object LocationPrefs {
    private const val FILE = "rozmowy_location"
    fun isSharing(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("sharing", false)
    fun setSharing(context: Context, value: Boolean) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean("sharing", value).apply()
    fun hidden(context: Context): Set<String> = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getStringSet("hidden", emptySet())!!.toSet()
    fun setHidden(context: Context, value: Set<String>) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putStringSet("hidden", value).apply()
}

fun hasLocationPermission(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

private fun batteryPercent(context: Context): Int =
    (context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

/**
 * Wysyła położenie do Firestore, dopóki aplikacja działa i udostępnianie jest włączone.
 * Zapis następuje po przesunięciu o >25 m albo co 2 minuty, żeby nie zużywać baterii i limitów bazy.
 */
class LocationPublisher(
    private val context: Context,
    private val db: FirebaseFirestore,
    private val user: FirebaseUser,
    private val viewerFilter: (List<String>) -> List<String> = { it },
    private val name: () -> String
) {
    private val client = LocationServices.getFusedLocationProviderClient(context)
    private var lastSent: android.location.Location? = null
    private var lastSentAt = 0L
    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { publish(it) }
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (!hasLocationPermission(context)) return
        val request = LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 30_000L)
            .setMinUpdateIntervalMillis(15_000L)
            .build()
        client.requestLocationUpdates(request, callback, Looper.getMainLooper())
        client.lastLocation.addOnSuccessListener { it?.let(::publish) }
    }

    fun stop() = client.removeLocationUpdates(callback)

    private fun publish(location: android.location.Location) {
        val now = System.currentTimeMillis()
        val moved = lastSent?.distanceTo(location) ?: Float.MAX_VALUE
        if (moved < 25f && now - lastSentAt < 120_000L) return
        lastSent = location
        lastSentAt = now
        db.collection("users").document(user.uid).collection("contacts").get().addOnSuccessListener { contacts ->
            val hidden = LocationPrefs.hidden(context)
            val viewers = viewerFilter(contacts.documents.map { it.id }.filter { it != user.uid && it !in hidden }).take(200)
            db.collection("locations").document(user.uid).set(mapOf(
                "name" to name().take(32),
                "lat" to location.latitude,
                "lng" to location.longitude,
                "accuracy" to location.accuracy.toDouble(),
                "battery" to batteryPercent(context).coerceIn(0, 100),
                "viewers" to viewers,
                "updatedAt" to FieldValue.serverTimestamp()
            ))
        }
    }
}

fun stopSharingLocation(db: FirebaseFirestore, user: FirebaseUser) {
    db.collection("locations").document(user.uid).delete()
}

/** Ciemny, szary styl mapy: odcienie szarości, odwrócona jasność, lekko przyciemnione. */
private fun darkMapFilter(): android.graphics.ColorMatrixColorFilter {
    val gray = android.graphics.ColorMatrix().apply { setSaturation(0f) }
    val invert = android.graphics.ColorMatrix(floatArrayOf(
        -0.85f, 0f, 0f, 0f, 235f,
        0f, -0.85f, 0f, 0f, 240f,
        0f, 0f, -0.85f, 0f, 232f,
        0f, 0f, 0f, 1f, 0f
    ))
    invert.preConcat(gray)
    return android.graphics.ColorMatrixColorFilter(invert)
}

private fun timeAgo(time: Long): String {
    val minutes = ((System.currentTimeMillis() - time) / 60_000L).coerceAtLeast(0)
    return when {
        minutes < 1 -> "przed chwilą"
        minutes < 60 -> "$minutes min temu"
        minutes < 24 * 60 -> "${minutes / 60} godz. temu"
        else -> "${minutes / (24 * 60)} dni temu"
    }
}

private fun distanceText(meters: Float): String =
    if (meters < 1000) "${meters.roundToInt()} m" else String.format(java.util.Locale.forLanguageTag("pl-PL"), "%.1f km", meters / 1000f)

/** Kółko z inicjałem i podpisem, rysowane jako znacznik na mapie (bez emotek). */
private fun markerBitmap(context: Context, name: String, me: Boolean): Bitmap {
    val density = context.resources.displayMetrics.density
    val size = (44 * density).toInt()
    val labelHeight = (18 * density).toInt()
    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * density; isFakeBoldText = true; textAlign = Paint.Align.CENTER }
    val label = name.take(14)
    val width = maxOf(size, (textPaint.measureText(label) + 14 * density).toInt())
    val bitmap = Bitmap.createBitmap(width, size + labelHeight, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val cx = width / 2f
    val palette = intArrayOf(0xFF806B5D.toInt(), 0xFF627C8B.toInt(), 0xFF776488.toInt(), 0xFF67806B.toInt(), 0xFF8C784F.toInt())
    val fill = if (me) 0xFFB7EE9D.toInt() else palette[(name.firstOrNull()?.code ?: 0) % palette.size]
    canvas.drawCircle(cx, size / 2f, size / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF10130F.toInt() })
    canvas.drawCircle(cx, size / 2f, size / 2f - 3 * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill })
    val initialPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (me) 0xFF10130F.toInt() else 0xFFFFFFFF.toInt(); textSize = 18 * density; isFakeBoldText = true; textAlign = Paint.Align.CENTER
    }
    canvas.drawText(name.take(1).uppercase(), cx, size / 2f - (initialPaint.ascent() + initialPaint.descent()) / 2, initialPaint)
    val pill = android.graphics.RectF(cx - (width / 2f) + 1, size.toFloat(), cx + (width / 2f) - 1, (size + labelHeight).toFloat())
    canvas.drawRoundRect(pill, 9 * density, 9 * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6191D18.toInt() })
    textPaint.color = 0xFFE7EAE3.toInt()
    canvas.drawText(label, cx, size + labelHeight / 2f - (textPaint.ascent() + textPaint.descent()) / 2, textPaint)
    return bitmap
}

@Composable
fun FriendsMapScreen(db: FirebaseFirestore, currentUser: FirebaseUser, onBack: () -> Unit, onSharingChanged: (Boolean) -> Unit, kidNote: String? = null, sharingAllowed: Boolean = true) {
    val context = LocalContext.current
    var friends by remember { mutableStateOf(emptyList<FriendLocation>()) }
    var myLocation by remember { mutableStateOf<android.location.Location?>(null) }
    var sharing by remember { mutableStateOf(LocationPrefs.isSharing(context)) }
    var permissionGranted by remember { mutableStateOf(hasLocationPermission(context)) }
    var showPrivacy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var mapView by remember { mutableStateOf<MapView?>(null) }
    var centeredOnce by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        permissionGranted = result.values.any { it } || hasLocationPermission(context)
        if (permissionGranted) {
            sharing = true; LocationPrefs.setSharing(context, true); onSharingChanged(true); status = ""
        } else status = "Bez zgody na lokalizację nie można udostępniać położenia."
    }

    DisposableEffect(currentUser.uid) {
        val listener = db.collection("locations").whereArrayContains("viewers", currentUser.uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) status = "Nie można pobrać lokalizacji znajomych."
                else if (snapshot != null) friends = snapshot.documents.mapNotNull { doc ->
                    FriendLocation(
                        uid = doc.id,
                        name = doc.getString("name") ?: "Znajomy",
                        lat = doc.getDouble("lat") ?: return@mapNotNull null,
                        lng = doc.getDouble("lng") ?: return@mapNotNull null,
                        accuracy = (doc.getDouble("accuracy") ?: 0.0).toFloat(),
                        battery = (doc.getLong("battery") ?: -1L).toInt(),
                        updatedAt = doc.getTimestamp("updatedAt")?.toDate()?.time ?: System.currentTimeMillis()
                    )
                }.sortedByDescending { it.updatedAt }
            }
        onDispose { listener.remove() }
    }

    @SuppressLint("MissingPermission")
    DisposableEffect(permissionGranted) {
        if (!permissionGranted) return@DisposableEffect onDispose { }
        val client = LocationServices.getFusedLocationProviderClient(context)
        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) { myLocation = result.lastLocation }
        }
        client.lastLocation.addOnSuccessListener { if (it != null) myLocation = it }
        client.requestLocationUpdates(LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5_000L).build(), callback, Looper.getMainLooper())
        client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null).addOnSuccessListener { if (it != null) myLocation = it }
        onDispose { client.removeLocationUpdates(callback) }
    }

    // Odświeżanie znaczników na mapie.
    LaunchedEffect(mapView, friends, myLocation) {
        val map = mapView ?: return@LaunchedEffect
        map.overlays.removeAll { it is Marker }
        myLocation?.let { me ->
            map.overlays.add(Marker(map).apply {
                position = GeoPoint(me.latitude, me.longitude)
                icon = BitmapDrawable(context.resources, markerBitmap(context, "Ty", true))
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                title = "Ty"
            })
        }
        friends.forEach { friend ->
            map.overlays.add(Marker(map).apply {
                position = GeoPoint(friend.lat, friend.lng)
                icon = BitmapDrawable(context.resources, markerBitmap(context, friend.name, false))
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                title = friend.name
                snippet = timeAgo(friend.updatedAt)
            })
        }
        if (!centeredOnce) {
            val target = myLocation?.let { GeoPoint(it.latitude, it.longitude) } ?: friends.firstOrNull()?.let { GeoPoint(it.lat, it.lng) }
            if (target != null) { map.controller.setZoom(14.5); map.controller.setCenter(target); centeredOnce = true }
        }
        map.invalidate()
    }

    // Żeby zawsze widzieć siebie na mapie, prosimy o lokalizację od razu (udostępnianie to osobny przełącznik).
    val selfPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionGranted = hasLocationPermission(context)
    }
    LaunchedEffect(Unit) {
        if (!permissionGranted) selfPermissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(MapInk)) {
        // Pasek zawsze nad mapą – mapa nie może go zasłonić przy przesuwaniu.
        Row(Modifier.fillMaxWidth().zIndex(1f).background(MapPanel).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Wróć", tint = MapSoft) }
            Column(Modifier.weight(1f)) {
                Text("Mapa znajomych", color = MapSoft, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(if (sharing && sharingAllowed) "Udostępniasz swoje położenie" else "Tryb ducha – nikt Cię nie widzi", color = if (sharing && sharingAllowed) MapLime else MapMuted, fontSize = 11.sp)
                if (kidNote != null) Text(kidNote, color = Color(0xFF8FD3FF), fontSize = 11.sp)
            }
            Switch(
                checked = sharing && sharingAllowed,
                enabled = sharingAllowed,
                onCheckedChange = { enable ->
                    if (enable) {
                        if (hasLocationPermission(context)) { sharing = true; LocationPrefs.setSharing(context, true); onSharingChanged(true) }
                        else permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    } else {
                        sharing = false; LocationPrefs.setSharing(context, false); onSharingChanged(false)
                        stopSharingLocation(db, currentUser)
                    }
                },
                colors = SwitchDefaults.colors(checkedThumbColor = MapInk, checkedTrackColor = MapLime)
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            AndroidView(
                modifier = Modifier.fillMaxSize().clipToBounds(),
                factory = { ctx ->
                    Configuration.getInstance().apply {
                        userAgentValue = "${BuildConfig.APPLICATION_ID}/${BuildConfig.VERSION_NAME}"
                        osmdroidBasePath = ctx.cacheDir.resolve("osmdroid")
                        osmdroidTileCache = ctx.cacheDir.resolve("osmdroid/tiles")
                    }
                    MapView(ctx).apply {
                        setTileSource(TileSourceFactory.MAPNIK)
                        setMultiTouchControls(true)
                        zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
                        overlayManager.tilesOverlay.setColorFilter(darkMapFilter())
                        controller.setZoom(6.0)
                        controller.setCenter(GeoPoint(52.0, 19.4))
                        mapView = this
                    }
                },
                onRelease = { it.onDetach() }
            )
            if (myLocation != null) SmallFloatingActionButton(
                onClick = { myLocation?.let { mapView?.controller?.animateTo(GeoPoint(it.latitude, it.longitude), 16.0, 600L) } },
                containerColor = MapPanel, contentColor = MapLime,
                modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)
            ) { Icon(Icons.Default.MyLocation, contentDescription = "Pokaż mnie") }
            Text("© OpenStreetMap", color = MapMuted, fontSize = 9.sp, modifier = Modifier.align(Alignment.BottomEnd).background(MapInk.copy(alpha = 0.7f)).padding(horizontal = 5.dp, vertical = 2.dp))
        }
        Column(Modifier.fillMaxWidth().background(MapPanel).padding(vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("ZNAJOMI NA MAPIE", color = MapMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { showPrivacy = true }) { Text("Kto mnie widzi", color = MapLime, fontSize = 12.sp) }
            }
            if (status.isNotBlank()) Text(status, color = Color(0xFFFF9E91), fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
            if (!permissionGranted) Text("Zezwól na lokalizację, aby zobaczyć siebie na mapie.", color = MapMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
            if (friends.isEmpty()) Text(
                "Nikt jeszcze nie udostępnia Ci położenia. Znajomi pojawią się tu, gdy włączą udostępnianie w Rozmowach.",
                color = MapMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            LazyColumn(Modifier.heightIn(max = 220.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
                items(friends, key = { it.uid }) { friend ->
                    val distance = myLocation?.let { me ->
                        val out = FloatArray(1)
                        android.location.Location.distanceBetween(me.latitude, me.longitude, friend.lat, friend.lng, out)
                        distanceText(out[0])
                    }
                    Surface(
                        onClick = { mapView?.controller?.animateTo(GeoPoint(friend.lat, friend.lng), 16.0, 600L) },
                        color = MapPanel2, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                    ) {
                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(34.dp).clip(CircleShape).background(Color(0xFF627C8B)), contentAlignment = Alignment.Center) {
                                Text(friend.name.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold)
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(friend.name, color = MapSoft, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text(listOfNotNull(distance, timeAgo(friend.updatedAt)).joinToString(" · "), color = MapMuted, fontSize = 11.sp)
                            }
                            if (friend.battery in 0..100) Text("bateria ${friend.battery}%", color = if (friend.battery <= 15) Color(0xFFFF9E91) else MapMuted, fontSize = 11.sp)
                        }
                    }
                }
            }
            Text("Położenie odświeża się, gdy aplikacja jest otwarta.", color = MapMuted, fontSize = 10.sp, modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp))
        }
    }

    if (showPrivacy) LocationPrivacyDialog(db, currentUser, onDismiss = { showPrivacy = false; if (sharing) onSharingChanged(true) })
}

@Composable
private fun LocationPrivacyDialog(db: FirebaseFirestore, currentUser: FirebaseUser, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var contacts by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    var hidden by remember { mutableStateOf(LocationPrefs.hidden(context)) }
    LaunchedEffect(currentUser.uid) {
        db.collection("users").document(currentUser.uid).collection("contacts").get().addOnSuccessListener { snapshot ->
            snapshot.documents.map { it.id }.forEach { uid ->
                db.collection("users").document(uid).get().addOnSuccessListener { profile ->
                    val name = profile.getString("displayName") ?: return@addOnSuccessListener
                    contacts = (contacts.filterNot { it.first == uid } + (uid to name)).sortedBy { it.second.lowercase() }
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Kto widzi moje położenie") },
        text = {
            Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                Text("Odznacz osoby, które nie mają widzieć Cię na mapie.", color = MapMuted, fontSize = 12.sp)
                if (contacts.isEmpty()) Text("Nie masz jeszcze kontaktów.", color = MapMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                contacts.forEach { (uid, name) ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = uid !in hidden, onCheckedChange = { visible ->
                            hidden = if (visible) hidden - uid else hidden + uid
                            LocationPrefs.setHidden(context, hidden)
                        })
                        Text(name, color = MapSoft)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Gotowe", color = MapLime) } }
    )
}
