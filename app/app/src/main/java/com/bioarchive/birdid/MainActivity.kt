package com.bioarchive.birdid

import android.Manifest
import android.graphics.Color as AndroidColor
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bioarchive.birdid.data.Detection
import com.bioarchive.birdid.data.Species
import com.bioarchive.birdid.data.SpeciesSummary
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val ForestGreen = Color(0xFF1B3A2E)
private val Moss = Color(0xFF2E5C45)
private val Cream = Color(0xFFF6F1E0)
private val Accent = Color(0xFFD9A441)

class MainActivity : ComponentActivity() {

    private val vm: ListenViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // If the previous run crashed, show the stack trace in a plain Android
        // view that has nothing to do with Compose or the ViewModel. This way
        // we can see the crash even if Compose itself or model init is what's
        // blowing up.
        val crashFile = File(filesDir, "last_crash.txt")
        val startFile = File(filesDir, "last_start.txt")
        if (crashFile.exists()) {
            try {
                setContentView(buildCrashScreen(crashFile, startFile))
                return
            } catch (_: Throwable) {
                // fall through to normal startup
            }
        }

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Accent,
                    secondary = Moss,
                    background = ForestGreen,
                    surface = Moss,
                    onBackground = Cream,
                    onSurface = Cream,
                )
            ) {
                App(vm)
            }
        }
    }

    private fun buildCrashScreen(crashFile: File, startFile: File): View {
        val crashText = runCatching { crashFile.readText() }.getOrElse { it.toString() }
        val startText = runCatching {
            if (startFile.exists()) startFile.readText().trim() else "(no last_start.txt — Application class never ran)"
        }.getOrElse { it.toString() }
        val text = "App init tracer: $startText\n\n--- crash report ---\n$crashText"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(AndroidColor.rgb(0x7A, 0x2E, 0x2E))
            setPadding(48, 96, 48, 48)
        }
        val title = TextView(this).apply {
            this.text = "BioArchive crashed last run"
            setTextColor(AndroidColor.WHITE)
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
        }
        val hint = TextView(this).apply {
            this.text = "Send the text below back to the assistant. " +
                "Tap 'Clear & continue' to delete this report and try again."
            setTextColor(AndroidColor.rgb(0xF6, 0xF1, 0xE0))
            textSize = 13f
            setPadding(0, 16, 0, 24)
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(AndroidColor.rgb(0x33, 0x10, 0x10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        val body = TextView(this).apply {
            this.text = text
            setTextColor(AndroidColor.WHITE)
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setPadding(24, 24, 24, 24)
            setTextIsSelectable(true)
        }
        scroll.addView(body)
        val clearBtn = Button(this).apply {
            this.text = "Clear & continue"
            gravity = Gravity.CENTER
            setOnClickListener {
                runCatching { crashFile.delete() }
                recreate()
            }
        }
        root.addView(title)
        root.addView(hint)
        root.addView(scroll)
        root.addView(clearBtn)
        return root
    }
}

@Composable
private fun App(vm: ListenViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf<Detection?>(null) }

    val sel = selected
    if (sel != null) {
        SpeciesDetailScreen(
            detection = sel,
            species = vm.species[sel.commonName],
            summary = vm.summaries[sel.scientificName],
            onBack = { selected = null },
        )
    } else {
        ListenScreen(
            state = state,
            startListening = vm::startListening,
            stopListening = vm::stopListening,
            hasPermission = vm::hasMicPermission,
            dismissError = vm::dismissError,
            onTapDetection = { selected = it },
        )
    }
}

@Composable
private fun ListenScreen(
    state: ListenViewModel.UiState,
    startListening: () -> Unit,
    stopListening: () -> Unit,
    hasPermission: () -> Boolean,
    dismissError: () -> Unit,
    onTapDetection: (Detection) -> Unit,
) {
    var permissionGranted by remember { mutableStateOf(hasPermission()) }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionGranted = granted
        if (granted) startListening()
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = ForestGreen,
    ) {
        Column(modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 16.dp)
        ) {
            Text(
                text = "Bioacoustic ID",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = Cream,
            )
            Text(
                text = "Listening · 6,522 species worldwide",
                fontSize = 13.sp,
                color = Cream.copy(alpha = 0.7f),
            )
            Spacer(Modifier.height(16.dp))

            if (state.errorMessage != null) {
                ErrorBanner(state.errorMessage, dismiss = dismissError)
                Spacer(Modifier.height(12.dp))
            } else if (state.loading) {
                LoadingBanner()
                Spacer(Modifier.height(12.dp))
            }

            CurrentDetectionCard(state.current)

            Spacer(Modifier.height(16.dp))

            Button(
                onClick = {
                    if (state.listening) stopListening()
                    else if (permissionGranted) startListening()
                    else permLauncher.launch(Manifest.permission.RECORD_AUDIO)
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (state.listening) Color(0xFFB85C5C) else Accent,
                    contentColor = ForestGreen,
                ),
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .height(56.dp)
                    .fillMaxWidth(0.7f)
            ) {
                Text(
                    text = if (state.listening) "Stop" else "Listen",
                    fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                )
            }

            Spacer(Modifier.height(20.dp))

            Text(
                text = "History",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = Cream.copy(alpha = 0.8f),
            )
            Spacer(Modifier.height(8.dp))

            if (state.detections.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (state.listening) "Waiting for a bird…" else "Press Listen to start",
                        color = Cream.copy(alpha = 0.5f),
                    )
                }
            } else {
                val listState = rememberLazyListState()
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.detections, key = { it.timestampMs.toString() + it.commonName }) { d ->
                        DetectionRow(d, onClick = { onTapDetection(d) })
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorBanner(message: String, dismiss: () -> Unit) {
    Surface(
        color = Color(0xFF7A2E2E),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Something went wrong", color = Cream, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(message, color = Cream.copy(alpha = 0.85f), fontSize = 12.sp)
            }
            TextButton(onClick = dismiss) { Text("Dismiss", color = Cream, fontSize = 12.sp) }
        }
    }
}

@Composable
private fun LoadingBanner() {
    Surface(
        color = Moss.copy(alpha = 0.6f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                color = Accent,
                strokeWidth = 2.dp,
                modifier = Modifier.height(16.dp).width(16.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text("Loading model…", color = Cream.copy(alpha = 0.85f), fontSize = 13.sp)
        }
    }
}

@Composable
private fun CurrentDetectionCard(current: Detection?) {
    Surface(
        color = Moss,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 120.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            if (current == null) {
                Text(
                    text = "—",
                    color = Cream.copy(alpha = 0.4f),
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "No detection yet",
                    color = Cream.copy(alpha = 0.5f),
                    fontSize = 13.sp,
                )
            } else {
                Text(
                    text = current.commonName,
                    color = Cream,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = current.scientificName,
                    color = Cream.copy(alpha = 0.7f),
                    fontSize = 14.sp,
                )
                Spacer(Modifier.height(8.dp))
                Row {
                    ConfidenceChip("BirdNET", current.birdnetConfidence)
                    Spacer(Modifier.width(8.dp))
                    ConfidenceChip("Reference", current.referenceSimilarity)
                }
            }
        }
    }
}

@Composable
private fun ConfidenceChip(label: String, value: Float) {
    Surface(
        color = ForestGreen,
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, color = Cream.copy(alpha = 0.7f), fontSize = 12.sp)
            Spacer(Modifier.width(6.dp))
            Text(
                String.format(Locale.US, "%.2f", value),
                color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

private val TIME_FMT = SimpleDateFormat("HH:mm:ss", Locale.US)

@Composable
private fun DetectionRow(d: Detection, onClick: () -> Unit) {
    Surface(
        color = Moss.copy(alpha = 0.8f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = d.commonName,
                    color = Cream,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = d.scientificName,
                    color = Cream.copy(alpha = 0.6f),
                    fontSize = 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = TIME_FMT.format(Date(d.timestampMs)),
                    color = Cream.copy(alpha = 0.7f),
                    fontSize = 12.sp,
                )
                Text(
                    text = String.format(Locale.US, "%.2f", d.birdnetConfidence),
                    color = Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun SpeciesDetailScreen(
    detection: Detection,
    species: Species?,
    summary: SpeciesSummary?,
    onBack: () -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize(), color = ForestGreen) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) {
                    Text("← Back", color = Accent, fontSize = 14.sp)
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(detection.commonName, color = Cream, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text(
                detection.scientificName.ifBlank { "—" },
                color = Cream.copy(alpha = 0.7f),
                fontSize = 14.sp,
            )

            val family = species?.family?.takeIf { it.isNotBlank() }
                ?: summary?.family?.takeIf { it.isNotBlank() }
            if (family != null) {
                Spacer(Modifier.height(4.dp))
                Text(family, color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(20.dp))

            LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (species != null) {
                    // Rich curated entry — show every populated field.
                    item { DetailBlock("Voice", species.voice) }
                    item { DetailBlock("Behaviour", species.behavior) }
                    item { DetailBlock("Habitat", species.habitat) }
                    item { DetailBlock("Range", species.range) }
                    if (species.lengthCm != null) {
                        item { DetailBlock("Length", "${species.lengthCm} cm") }
                    }
                    if (species.iucnStatus.isNotEmpty()) {
                        item { DetailBlock("Conservation", species.iucnStatus) }
                    }
                    if (species.fact.isNotEmpty()) {
                        item { DetailBlock("Did you know?", species.fact) }
                    }
                } else if (summary != null && summary.description.isNotBlank()) {
                    // Wikipedia-sourced summary.
                    item { DetailBlock("About", summary.description) }
                } else {
                    // Nothing bundled for this species yet. Tell the user how
                    // to get it, since we want this to be offline.
                    item {
                        DetailBlock(
                            title = "No description bundled",
                            body = "Run analysis/fetch_species_details.py to " +
                                "download Wikipedia descriptions for every BirdNET " +
                                "species into the app. Once bundled, this screen " +
                                "will show real info for every detection, offline.",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailBlock(title: String, body: String) {
    Surface(color = Moss, shape = RoundedCornerShape(12.dp)) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(title, color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(body, color = Cream, fontSize = 14.sp, lineHeight = 20.sp)
        }
    }
}
