package de.fencednote.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val db = NoteDatabase.getDatabase(this)
        val registrar = FenceRegistrar(this)

        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    primary = Color(0xFF1B4D3E),
                    onPrimary = Color.White,
                    background = Color(0xFFF4F1EA),
                    surface = Color.White
                )
            ) {
                val trial = remember { TrialManager(this) }
                var isExpired by remember { mutableStateOf(trial.isExpired()) }
                LaunchedEffect(Unit) {
                    val status = trial.checkSubscriptionOnline(TrialManager.APP_ID)
                    isExpired = if (status.hasSubscription) {
                        !status.isActive
                    } else {
                        trial.isExpired()
                    }
                }
                if (isExpired) {
                    LockedScreen(trial = trial, onUnlocked = { isExpired = false })
                } else {
                    NoteApp(db, registrar, trial, onSubscriptionLocked = { isExpired = true })
                }
            }
        }
    }
}

private fun queryNominatim(query: String): Pair<Double, Double>? {
    try {
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        val urlStr = "https://nominatim.openstreetmap.org/search?q=$encoded&format=json&limit=1"
        val conn = java.net.URL(urlStr).openConnection() as java.net.HttpURLConnection
        conn.setRequestProperty("User-Agent", "FencedNoteApp/1.0")
        conn.connect()
        val textResponse = conn.inputStream.bufferedReader().use { it.readText() }
        
        val regexLat = Regex(""""lat"\s*:\s*"(-?\d+\.\d+)"""")
        val regexLon = Regex(""""lon"\s*:\s*"(-?\d+\.\d+)"""")
        val latMatch = regexLat.find(textResponse)
        val lonMatch = regexLon.find(textResponse)
        if (latMatch != null && lonMatch != null) {
            val lat = latMatch.groupValues[1].toDoubleOrNull()
            val lon = lonMatch.groupValues[1].toDoubleOrNull()
            if (lat != null && lon != null) return Pair(lat, lon)
        }
    } catch (e: Exception) {
        e.printStackTrace()
    }
    return null
}

suspend fun parseCoordsFromInput(input: String): Pair<Double, Double>? = withContext(Dispatchers.IO) {
    var text = input.trim()
    if (text.isEmpty()) return@withContext null

    var queryAddress: String? = null

    // If it looks like a URL, resolve and extract
    if (text.contains("goo.gl") || text.contains("maps.app") || text.contains("http") || text.contains("www.")) {
        try {
            var url = text
            if (!url.startsWith("http")) url = "https://$url"
            
            val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "Mozilla/5.0")
            conn.connect()
            val redirect = conn.getHeaderField("Location")
            val finalUrl = if (!redirect.isNullOrBlank()) redirect else url
            
            // Try to parse coords from the redirected URL
            val regexAt = Regex("""@(-?\d+\.\d+),(-?\d+\.\d+)""")
            var match = regexAt.find(finalUrl)
            if (match != null) {
                val lat = match.groupValues[1].toDoubleOrNull()
                val lon = match.groupValues[2].toDoubleOrNull()
                if (lat != null && lon != null) return@withContext Pair(lat, lon)
            }

            val regexQ = Regex("""[?&](?:q|ll|query)=(-?\d+\.\d+),(-?\d+\.\d+)""")
            match = regexQ.find(finalUrl)
            if (match != null) {
                val lat = match.groupValues[1].toDoubleOrNull()
                val lon = match.groupValues[2].toDoubleOrNull()
                if (lat != null && lon != null) return@withContext Pair(lat, lon)
            }

            // Extract place query if any
            val regexPlace = Regex("""/maps/place/([^/]+)""")
            val placeMatch = regexPlace.find(finalUrl)
            if (placeMatch != null) {
                queryAddress = java.net.URLDecoder.decode(placeMatch.groupValues[1], "UTF-8").replace("+", " ")
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    } else {
        // Not a URL, check if it's already "lat, lon"
        val parts = text.split(",")
        if (parts.size == 2) {
            val lat = parts[0].trim().toDoubleOrNull()
            val lon = parts[1].trim().toDoubleOrNull()
            if (lat != null && lon != null) return@withContext Pair(lat, lon)
        }
        queryAddress = text
    }

    // Geocode queryAddress via Nominatim
    if (!queryAddress.isNullOrBlank()) {
        val coords = queryNominatim(queryAddress)
        if (coords != null) return@withContext coords

        if (queryAddress.contains(",")) {
            val parts = queryAddress.split(",", limit = 2)
            if (parts.size > 1) {
                val subCoords = queryNominatim(parts[1].trim())
                if (subCoords != null) return@withContext subCoords
            }
        }
    }

    null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteApp(
    db: NoteDatabase,
    registrar: FenceRegistrar,
    trial: TrialManager,
    onSubscriptionLocked: () -> Unit
) {
    val context = LocalContext.current
    var notes by remember { mutableStateOf(emptyList<Note>()) }
    var locations by remember { mutableStateOf(emptyList<SavedLocation>()) }
    val settings = remember { SettingsManager(context) }
    var screen by remember { mutableStateOf("notes") } // "notes", "editor", "locations", "settings"
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        scope.launch {
            db.noteDao().getAllNotes().collectLatest { notes = it }
        }
        scope.launch {
            db.savedLocationDao().getAllLocations().collectLatest { locations = it }
        }
    }

    when (screen) {
        "editor" -> {
            NoteEditor(db, registrar, locations, settings, onClose = { screen = "notes" })
        }
        "locations" -> {
            LocationEditor(db, onClose = { screen = "notes" })
        }
        "settings" -> {
            SettingsScreen(
                settings = settings,
                trial = trial,
                onSubscriptionLocked = onSubscriptionLocked,
                onClose = { screen = "notes" }
            )
        }
        else -> {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text("FencedNote") },
                        actions = {
                            IconButton(onClick = { screen = "settings" }) {
                                Icon(Icons.Default.Settings, contentDescription = "Einstellungen")
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF1B4D3E), titleContentColor = Color.White)
                    )
                },
                floatingActionButton = {
                    FloatingActionButton(onClick = { screen = "editor" }) {
                        Icon(Icons.Default.Add, contentDescription = "Notiz hinzufügen")
                    }
                }
            ) { padding ->
                Column(Modifier.padding(padding).fillMaxSize()) {
                    Button(
                        onClick = { screen = "locations" },
                        modifier = Modifier.fillMaxWidth().padding(12.dp)
                    ) {
                        Icon(Icons.Default.LocationOn, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Ziel-Orte verwalten (${locations.size} gespeichert)")
                    }

                    if (notes.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("Keine Notizen vorhanden. Tippe auf + zum Erstellen.", color = Color.Gray)
                        }
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            items(notes) { note ->
                                NoteItem(note, onDelete = {
                                    scope.launch {
                                        db.noteDao().delete(note)
                                        registrar.removeGeofence(note.id) {}
                                    }
                                })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NoteItem(note: Note, onDelete: () -> Unit) {
    Card(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(note.title, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(
                    "Ort: ${note.locationName} (${String.format(Locale.US, "%.4f", note.lat)}, ${String.format(Locale.US, "%.4f", note.lon)})",
                    fontSize = 12.sp, color = Color(0xFF1B4D3E)
                )
                Spacer(Modifier.height(4.dp))
                Text(note.content, fontSize = 14.sp)
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, contentDescription = "Löschen", tint = Color.Red)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteEditor(db: NoteDatabase, registrar: FenceRegistrar, locations: List<SavedLocation>, settings: SettingsManager, onClose: () -> Unit) {
    BackHandler { onClose() }
    
    var title by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }
    var selectedLoc by remember { mutableStateOf<SavedLocation?>(locations.firstOrNull()) }
    var radius by remember { mutableStateOf(settings.defaultRadius.toFloat()) }
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Neue Orts-Notiz") },
                navigationIcon = {
                    TextButton(onClick = onClose) {
                        Text("Zurück", color = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF1B4D3E), titleContentColor = Color.White)
            )
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Titel der Notiz") },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = content,
                onValueChange = { content = it },
                label = { Text("Inhalt / Erinnerungstext") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3
            )

            Spacer(Modifier.height(16.dp))
            Text("Ziel-Ort auswählen:", fontWeight = FontWeight.Bold)

            if (locations.isEmpty()) {
                Text("Keine Orte gespeichert! Gehe zuerst auf 'Orte verwalten'.", color = Color.Red, fontSize = 13.sp)
            } else {
                locations.forEach { loc ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                    ) {
                        RadioButton(selected = selectedLoc == loc, onClick = { selectedLoc = loc })
                        Text("${loc.name} (${String.format(Locale.US, "%.4f", loc.lat)}, ${String.format(Locale.US, "%.4f", loc.lon)})")
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Text("Trigger-Radius (${radius.toInt()} m):", fontWeight = FontWeight.Bold)
            Slider(
                value = radius,
                onValueChange = { radius = it },
                valueRange = 10f..500f,
                steps = 48
            )

            Spacer(Modifier.height(24.dp))
            Button(
                onClick = {
                    selectedLoc?.let { loc ->
                        scope.launch {
                            val id = db.noteDao().insert(
                                Note(
                                    title = title,
                                    content = content,
                                    locationName = loc.name,
                                    lat = loc.lat,
                                    lon = loc.lon,
                                    radius = radius.toInt()
                                )
                            )
                            val note = db.noteDao().getNoteById(id)
                            note?.let { registrar.addGeofence(it) { _, _ -> } }
                            onClose()
                        }
                    }
                },
                enabled = title.isNotBlank() && selectedLoc != null,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Notiz Speichern & Geofence Aktivieren")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationEditor(db: NoteDatabase, onClose: () -> Unit) {
    BackHandler { onClose() }
    
    var name by remember { mutableStateOf("") }
    var mapsInput by remember { mutableStateOf("") }
    var lat by remember { mutableStateOf("") }
    var lon by remember { mutableStateOf("") }
    var statusMsg by remember { mutableStateOf("") }
    var savedLocs by remember { mutableStateOf(emptyList<SavedLocation>()) }

    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        db.savedLocationDao().getAllLocations().collectLatest { savedLocs = it }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Ziel-Orte Verwalten") },
                navigationIcon = {
                    TextButton(onClick = onClose) {
                        Text("Zurück", color = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF1B4D3E), titleContentColor = Color.White)
            )
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            Text("Neuen Ort hinzufügen", fontSize = 18.sp, fontWeight = FontWeight.Bold)

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Ortsname (z.B. Zuhause, Supermarkt, Arbeit)") },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = mapsInput,
                onValueChange = { mapsInput = it },
                label = { Text("Google Maps Link oder 'Lat, Lon'") },
                placeholder = { Text("https://maps.app.goo.gl/... oder 51.67, 8.34") },
                modifier = Modifier.fillMaxWidth()
            )

            Button(
                onClick = {
                    scope.launch {
                        statusMsg = "Lade Link..."
                        val coords = parseCoordsFromInput(mapsInput)
                        if (coords != null) {
                            lat = coords.first.toString()
                            lon = coords.second.toString()
                            statusMsg = "GPS-Daten erfolgreich erkannt: ${coords.first}, ${coords.second}"
                        } else {
                            statusMsg = "Konnte keine GPS-Daten im Link/Text finden."
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
            ) {
                Text("Koordinaten aus Google Maps Link lesen")
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = lat,
                    onValueChange = { lat = it },
                    label = { Text("Latitude") },
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = lon,
                    onValueChange = { lon = it },
                    label = { Text("Longitude") },
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    if (ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                        statusMsg = "Hole Standort..."
                        LocationServices.getFusedLocationProviderClient(context)
                            .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, CancellationTokenSource().token)
                            .addOnSuccessListener { loc ->
                                if (loc != null) {
                                    lat = loc.latitude.toString()
                                    lon = loc.longitude.toString()
                                    statusMsg = "Aktueller Standort übernommen."
                                } else {
                                    statusMsg = "Standort konnte nicht ermittelt werden."
                                }
                            }
                    } else {
                        statusMsg = "Standort-Berechtigung fehlt."
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.LocationOn, null)
                Spacer(Modifier.width(8.dp))
                Text("Aktuellen GPS-Standort abfragen")
            }

            if (statusMsg.isNotEmpty()) {
                Text(statusMsg, fontSize = 12.sp, color = Color(0xFF1B4D3E), modifier = Modifier.padding(vertical = 4.dp))
            }

            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    val la = lat.toDoubleOrNull()
                    val lo = lon.toDoubleOrNull()
                    if (name.isNotBlank() && la != null && lo != null) {
                        scope.launch {
                            db.savedLocationDao().insert(SavedLocation(name = name, lat = la, lon = lo))
                            name = ""
                            mapsInput = ""
                            lat = ""
                            lon = ""
                            statusMsg = "Ort '$name' gespeichert."
                        }
                    } else {
                        statusMsg = "Bitte Name und gültige Koordinaten eingeben."
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Ort Speichern")
            }

            Spacer(Modifier.height(24.dp))
            Text("Gespeicherte Orte (${savedLocs.size})", fontSize = 18.sp, fontWeight = FontWeight.Bold)

            savedLocs.forEach { loc ->
                Card(Modifier.padding(vertical = 4.dp).fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(loc.name, fontWeight = FontWeight.Bold)
                            Text("${String.format(Locale.US, "%.5f", loc.lat)}, ${String.format(Locale.US, "%.5f", loc.lon)}", fontSize = 12.sp, color = Color.Gray)
                        }
                        IconButton(onClick = { scope.launch { db.savedLocationDao().delete(loc) } }) {
                            Icon(Icons.Default.Delete, contentDescription = "Ort löschen", tint = Color.Red)
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Zurück zum Hauptfenster")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: SettingsManager,
    trial: TrialManager,
    onSubscriptionLocked: () -> Unit,
    onClose: () -> Unit
) {
    BackHandler { onClose() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var cooldown by remember { mutableStateOf(settings.cooldownMinutes) }
    var radius by remember { mutableStateOf(settings.defaultRadius.toFloat()) }

    val accountId = remember { trial.getAccountId() }
    var subStatus by remember { mutableStateOf(trial.getSubscriptionStatus()) }
    var subPlan by remember { mutableStateOf(trial.getSubscriptionPlan()) }
    var expDate by remember { mutableStateOf(trial.getFormattedExpirationDate()) }
    var remDays by remember { mutableStateOf(trial.remainingDays()) }
    var isPaid by remember { mutableStateOf(trial.isPaidActive()) }
    var codeInput by remember { mutableStateOf("") }
    var subMessage by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }

    fun refreshLocalSubState() {
        subStatus = trial.getSubscriptionStatus()
        subPlan = trial.getSubscriptionPlan()
        expDate = trial.getFormattedExpirationDate()
        remDays = trial.remainingDays()
        isPaid = trial.isPaidActive()
    }

    LaunchedEffect(Unit) {
        val online = trial.checkSubscriptionOnline(TrialManager.APP_ID)
        refreshLocalSubState()
        if (online.hasSubscription && !online.isActive) {
            onSubscriptionLocked()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Einstellungen") },
                navigationIcon = {
                    TextButton(onClick = onClose) {
                        Text("Zurück", color = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF1B4D3E), titleContentColor = Color.White)
            )
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            // Abonnement & Account Karte
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color.White)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Abonnement & Account", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    val statusLabel = when {
                        isPaid -> "Aktiv (${subPlan ?: "FencedNote Pro"})"
                        subStatus.equals("expired", ignoreCase = true) || subStatus.equals("canceled", ignoreCase = true) -> "Abgelaufen / Deaktiviert"
                        else -> "Testphase (${subPlan ?: "10-Tage Trial"})"
                    }
                    Text(
                        text = statusLabel,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isPaid) Color(0xFF1B4D3E) else Color(0xFFB45309)
                    )
                    if (!expDate.isNullOrBlank()) {
                        Text("Gültig bis: $expDate ($remDays Tage verbleibend)", fontSize = 13.sp, color = Color.DarkGray)
                    }

                    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text("Account-ID", fontSize = 11.sp, color = Color.Gray)
                                Text(accountId, fontWeight = FontWeight.Bold)
                            }
                            TextButton(onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("Account-ID", accountId))
                                subMessage = "Account-ID kopiert"
                            }) {
                                Text("Kopieren")
                            }
                        }
                    }

                    if (!isPaid) {
                        OutlinedTextField(
                            value = codeInput,
                            onValueChange = { codeInput = it; subMessage = null },
                            label = { Text("Aktivierungscode (z.B. FENCEDNOTE-PRO-...)") },
                            singleLine = true,
                            enabled = !isBusy,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        isBusy = true
                                        val (ok, msg) = trial.redeemCodeOnline(codeInput)
                                        isBusy = false
                                        subMessage = msg
                                        if (ok) codeInput = ""
                                        refreshLocalSubState()
                                    }
                                },
                                enabled = !isBusy && codeInput.isNotBlank(),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(if (isBusy) "Prüfe..." else "Code einlösen")
                            }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        isBusy = true
                                        val res = trial.checkSubscriptionOnline(TrialManager.APP_ID)
                                        isBusy = false
                                        refreshLocalSubState()
                                        subMessage = if (res.hasSubscription) {
                                            "Status: ${res.status} (${if (res.isActive) "aktiv" else "inaktiv"})"
                                        } else {
                                            "Kein Online-Abo gefunden"
                                        }
                                        if (res.hasSubscription && !res.isActive) {
                                            onSubscriptionLocked()
                                        }
                                    }
                                },
                                enabled = !isBusy
                            ) {
                                Text("Prüfen")
                            }
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    isBusy = true
                                    val res = trial.checkSubscriptionOnline(TrialManager.APP_ID)
                                    isBusy = false
                                    refreshLocalSubState()
                                    subMessage = "Status aktualisiert: ${res.status}"
                                    if (res.hasSubscription && !res.isActive) {
                                        onSubscriptionLocked()
                                    }
                                }
                            },
                            enabled = !isBusy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Online-Status aktualisieren")
                        }
                    }

                    if (!subMessage.isNullOrBlank()) {
                        Text(subMessage!!, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            Text("Benachrichtigungs-Cooldown", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Text("Verhindert zu häufige Benachrichtigungen im selben Bereich.", fontSize = 12.sp, color = Color.Gray)
            
            listOf(5, 15, 30, 60).forEach { mins ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = cooldown == mins,
                            onClick = {
                                cooldown = mins
                                settings.cooldownMinutes = mins
                            }
                        )
                        .padding(vertical = 4.dp)
                ) {
                    RadioButton(selected = cooldown == mins, onClick = {
                        cooldown = mins
                        settings.cooldownMinutes = mins
                    })
                    Spacer(Modifier.width(8.dp))
                    Text("$mins Minuten")
                }
            }

            Spacer(Modifier.height(24.dp))
            Text("Standard Trigger-Radius (${radius.toInt()} m)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Text("Einstellbar von 10m bis 500m", fontSize = 12.sp, color = Color.Gray)

            Slider(
                value = radius,
                onValueChange = { 
                    radius = it 
                    settings.defaultRadius = it.toInt()
                },
                valueRange = 10f..500f,
                steps = 48
            )

            Spacer(Modifier.height(32.dp))
            Button(
                onClick = onClose,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Speichern & Schließen")
            }
        }
    }
}

@Composable
fun LockedScreen(trial: TrialManager, onUnlocked: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var codeInput by remember { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    val accountId = remember { trial.getAccountId() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Testphase abgelaufen", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "Gib einen Aktivierungscode ein oder verlängere deinen Account über AppAdmin Manager.",
            style = MaterialTheme.typography.bodyMedium,
            color = Color.Gray
        )
        Spacer(Modifier.height(16.dp))

        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text("Account-ID", fontSize = 11.sp, color = Color.Gray)
                    Text(accountId, fontWeight = FontWeight.Bold)
                }
                TextButton(onClick = {
                    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Account-ID", accountId))
                    statusMessage = "Account-ID kopiert"
                }) {
                    Text("Kopieren")
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = codeInput,
            onValueChange = { codeInput = it },
            label = { Text("Aktivierungscode") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))

        Button(
            onClick = {
                scope.launch {
                    isBusy = true
                    val (ok, msg) = trial.redeemCodeOnline(codeInput)
                    isBusy = false
                    statusMessage = msg
                    if (ok) onUnlocked()
                }
            },
            enabled = !isBusy && codeInput.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (isBusy) "Prüfe..." else "Code einlösen")
        }

        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = {
                scope.launch {
                    isBusy = true
                    val res = trial.checkSubscriptionOnline("fencednote")
                    isBusy = false
                    if (res.isActive) {
                        onUnlocked()
                    } else {
                        statusMessage = "Noch nicht aktiv (Status: ${res.status})"
                    }
                }
            },
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Status prüfen")
        }

        if (statusMessage != null) {
            Spacer(Modifier.height(12.dp))
            Text(statusMessage!!, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
        }
    }
}
