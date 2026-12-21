package app.takt.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.takt.BuildConfig
import app.takt.TaktApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.math.roundToInt

const val MAX_SCREENSHOTS = 8

/**
 * The form's content, kept while the app runs: someone can leave the form to take a screenshot of the problem
 * and come back to the same draft. Cleared after a successful send.
 */
private object FeedbackDraft {
    var bug by mutableStateOf(true)
    var title by mutableStateOf("")
    var text by mutableStateOf("")
    val images = mutableStateListOf<Uri>()
    var withDevice by mutableStateOf(true)
    /** Sent with the feedback; the server stores the same id only once. Kept for repeated taps on "Senden" after an
     *  error (the first try may have arrived), new as soon as anything is changed. */
    var id: String? = null
    fun changed() { id = null }
    fun clear() { bug = true; title = ""; text = ""; images.clear(); withDevice = true; id = null }
}

private fun deviceInfo() = Triple(
    "Takt ${BuildConfig.VERSION_NAME}",
    "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
    "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedbackScreen(nav: Nav) {
    val app = TaktApp.instance
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val d = FeedbackDraft
    var sending by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<String?>(null) }
    var error by mutableStateOfSaveable<String?>(null)
    var note by mutableStateOfSaveable<String?>(null)
    var sent by mutableStateOfSaveable<String?>(null)

    // system photo picker (no storage permission); without it Android falls back to the file chooser, which
    // knows no limit, so the count is cut here
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_SCREENSHOTS)) { uris ->
        val fresh = uris.filter { it !in d.images }
        val room = MAX_SCREENSHOTS - d.images.size
        d.images.addAll(fresh.take(room))
        if (fresh.isNotEmpty()) d.changed()
        note = if (fresh.size > room) "Höchstens $MAX_SCREENSHOTS Screenshots – ${fresh.size - room} weggelassen." else null
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Feedback") }, navigationIcon = { IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } })
    }) { pad ->
        Column(Modifier.padding(pad).imePadding().padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState())) {
            val done = sent
            if (done != null) {
                Column(Modifier.fillMaxWidth().padding(top = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.CheckCircle, null, tint = Palette.ok, modifier = Modifier.size(56.dp))
                    Text("Danke!", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
                    Text(done, fontSize = 14.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 6.dp))
                    Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { sent = null }) { Text("Weiteres Feedback") }
                        Button(onClick = nav::back) { Text("Fertig") }
                    }
                }
            } else {
                Text("Art", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = d.bug, onClick = { if (!d.bug) { d.bug = true; d.changed() } }, label = { Text("Fehler melden") },
                        leadingIcon = { Icon(Icons.Rounded.BugReport, null, modifier = Modifier.size(18.dp)) })
                    FilterChip(selected = !d.bug, onClick = { if (d.bug) { d.bug = false; d.changed() } }, label = { Text("Funktion wünschen") },
                        leadingIcon = { Icon(Icons.Rounded.Lightbulb, null, modifier = Modifier.size(18.dp)) })
                }

                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    d.title, { d.title = it.replace('\n', ' ').take(150); d.changed() },
                    label = { Text(if (d.bug) "Was geht nicht?" else "Was wünschst du dir?") },
                    placeholder = { Text(if (d.bug) "z. B. Abfahrten am Hauptbahnhof laden nicht" else "z. B. Wecker vor dem Aussteigen") },
                    singleLine = true, enabled = !sending, modifier = Modifier.fillMaxWidth(),
                    supportingText = { Text("${d.title.length}/150") },
                )
                OutlinedTextField(
                    d.text, { d.text = it.take(10_000); d.changed() },
                    label = { Text("Beschreibung") },
                    placeholder = {
                        Text(
                            if (d.bug) "Was hast du gemacht, was ist passiert, was hättest du erwartet? Haltestelle, Linie und Uhrzeit helfen beim Nachstellen."
                            else "Was soll die App können, und in welcher Situation würde es dir helfen?",
                        )
                    },
                    minLines = 5, enabled = !sending, modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )

                Spacer(Modifier.height(16.dp))
                Text("Screenshots (${d.images.size}/$MAX_SCREENSHOTS)", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((i, uri) in d.images.withIndex()) Thumb(uri, "Screenshot ${i + 1}", enabled = !sending) {
                        d.images.remove(uri); d.changed(); note = null
                    }
                    if (d.images.size < MAX_SCREENSHOTS) Box(
                        Modifier.size(width = 84.dp, height = 150.dp).clip(RoundedCornerShape(10.dp))
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
                            .clickable(enabled = !sending, onClickLabel = "Screenshots hinzufügen") {
                                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Rounded.AddPhotoAlternate, null, tint = MaterialTheme.colorScheme.primary)
                            Text("Hinzufügen", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
                Text("Bis zu $MAX_SCREENSHOTS Bilder. Sie werden verkleinert, Ortsangaben und andere Bilddaten entfernt.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 6.dp))
                note?.let { Text(it, fontSize = 13.sp, color = Palette.warn, modifier = Modifier.padding(top = 4.dp)) }

                Spacer(Modifier.height(12.dp))
                val (appV, androidV, model) = deviceInfo()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(d.withDevice, { d.withDevice = it; d.changed() }, enabled = !sending)
                    Column {
                        Text("Geräteinfos mitsenden", fontSize = 14.sp)
                        Text("$appV · $androidV · $model", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                    }
                }
                Text("Geht an deinen Takt-Server. Der Betreiber sieht, mit welchem Zugang es geschickt wurde.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 4.dp))

                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = !sending && d.title.isNotBlank(),
                        onClick = {
                            sending = true; error = null
                            val id = d.id ?: UUID.randomUUID().toString().also { d.id = it }
                            scope.launch {
                                try {
                                    val images = d.images.toList()
                                    val encoded = images.mapIndexed { i, uri ->
                                        progress = if (images.size == 1) "Screenshot wird vorbereitet …" else "Screenshot ${i + 1} von ${images.size} wird vorbereitet …"
                                        withContext(Dispatchers.Default) { encodeScreenshot(ctx, uri) }
                                            ?: throw IllegalStateException("Screenshot ${i + 1} ließ sich nicht lesen – bitte entfernen und neu auswählen.")
                                    }
                                    progress = "wird gesendet …"
                                    val body = withContext(Dispatchers.Default) {
                                        buildJsonObject {
                                            put("id", id)
                                            put("type", if (d.bug) "bug" else "feature")
                                            put("title", d.title.trim())
                                            put("text", d.text.trim())
                                            if (d.withDevice) put("device", buildJsonObject { put("app", BuildConfig.VERSION_NAME); put("android", androidV.removePrefix("Android ")); put("model", model) })
                                            put("images", buildJsonArray { encoded.forEach { add(JsonPrimitive(it)) } })
                                        }.toString()
                                    }
                                    app.api.postJson("/api/v1/feedback", body)
                                    sent = if (d.bug) "Die Fehlermeldung ist angekommen." else "Der Wunsch ist angekommen."
                                    d.clear(); note = null
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = e.message ?: "Senden fehlgeschlagen"
                                } finally {
                                    sending = false; progress = null
                                }
                            }
                        },
                    ) { Text("Senden") }
                    if (sending) {
                        CircularProgressIndicator(Modifier.padding(start = 12.dp).size(20.dp), strokeWidth = 2.dp)
                        progress?.let { Text(it, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp)) }
                    }
                }
                if (d.title.isBlank() && !sending) Text("Bitte zuerst eine kurze Überschrift eingeben.", fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 6.dp))
                error?.let { Text("Nicht gesendet: $it", fontSize = 13.sp, color = Palette.bad, modifier = Modifier.padding(top = 8.dp)) }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/** Survives rotation, like rememberSaveable { mutableStateOf(v) }. */
@Composable
private fun <T> mutableStateOfSaveable(v: T) = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(v) }

@Composable
private fun Thumb(uri: Uri, label: String, enabled: Boolean, onRemove: () -> Unit) {
    val ctx = LocalContext.current
    val bmp by produceState<ImageBitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching { ctx.contentResolver.loadThumbnail(uri, Size(240, 420), null).asImageBitmap() }.getOrNull()
                ?: runCatching { decode(ctx, uri, 420).asImageBitmap() }.getOrNull()
        }
    }
    Box(Modifier.size(width = 84.dp, height = 150.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        bmp?.let { Image(it, label, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            ?: Text("?", modifier = Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.outline)
        if (enabled) Box(
            Modifier.align(Alignment.TopEnd).padding(4.dp).size(28.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f))
                .clickable(onClickLabel = "$label entfernen", onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Close, "$label entfernen", tint = Color.White, modifier = Modifier.size(18.dp)) }
    }
}

/** The picture at most [maxSide] px on its longer side, as a plain software bitmap (rotation from EXIF applied). */
private fun decode(ctx: Context, uri: Uri, maxSide: Int): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { dec, info, _ ->
        dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val w = info.size.width; val h = info.size.height
        val long = maxOf(w, h)
        if (long > maxSide) {
            val f = maxSide.toFloat() / long
            dec.setTargetSize((w * f).roundToInt().coerceAtLeast(1), (h * f).roundToInt().coerceAtLeast(1))
        }
    }

/**
 * JPEG as base64, at most 2400 px (a phone screenshot keeps its full size) and well below the server's 4 MB.
 * Re-encoding drops EXIF, so no location or camera data leaves the phone. null if the picture cannot be read.
 */
private fun encodeScreenshot(ctx: Context, uri: Uri): String? = runCatching {
    var side = 2400
    repeat(4) {
        val bmp = decode(ctx, uri, side)
        // transparent areas would turn black in a JPEG
        val opaque = if (bmp.hasAlpha()) Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888).also {
            val c = android.graphics.Canvas(it); c.drawColor(android.graphics.Color.WHITE); c.drawBitmap(bmp, 0f, 0f, null)
        } else bmp
        try {
            for (q in intArrayOf(85, 70, 55)) {
                val out = ByteArrayOutputStream()
                opaque.compress(Bitmap.CompressFormat.JPEG, q, out)
                if (out.size() <= 3_000_000) return@runCatching Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            }
        } finally {
            if (opaque !== bmp) opaque.recycle()
            bmp.recycle()
        }
        side = side * 2 / 3
    }
    null
}.getOrNull()
