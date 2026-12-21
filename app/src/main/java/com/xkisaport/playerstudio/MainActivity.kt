package com.xkisaport.playerstudio

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            }
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (_: Exception) {
            }
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PlayerStudioScreen()
            }
        }
    }
}

@Composable
fun PlayerStudioScreen() {
    val context = LocalContext.current
    val gameDir = remember { File(RwFiles.DEFAULT_GAME_PATH) }
    val gta3Img = remember { File(gameDir, "models/gta3.img") }
    val playerImg = remember { File(gameDir, "models/player.img") }
    val backupDir = remember { File(gameDir, "backup_player") }

    // Default langsung ke Peds/NPC (1 badan utuh di gta3.img)
    var useNpcArchive by remember { mutableStateOf(true) }
    val activeImg = if (useNpcArchive) gta3Img else playerImg

    var status by remember { mutableStateOf("Siap. Pilih sumber lalu tekan Muat Game.") }
    var dffEntries by remember { mutableStateOf(listOf<ImgEntry>()) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedEntry by remember { mutableStateOf<ImgEntry?>(null) }
    var targetReplaceName by remember { mutableStateOf("") }
    var currentMesh by remember { mutableStateOf<DffMesh?>(null) }
    var viewportRef by remember { mutableStateOf<ViewportView?>(null) }

    var mode by remember { mutableStateOf(ToolMode.ORBIT) }
    var brushRadius by remember { mutableFloatStateOf(0.25f) }
    var brushStrength by remember { mutableFloatStateOf(0.08f) }
    var mirrorX by remember { mutableStateOf(true) }
    var wireframe by remember { mutableStateOf(false) }

    var sourceBmp by remember { mutableStateOf<Bitmap?>(null) }
    var texScale by remember { mutableFloatStateOf(1f) }
    var texRotate by remember { mutableFloatStateOf(0f) }
    var texBrightness by remember { mutableFloatStateOf(0f) }
    var texContrast by remember { mutableFloatStateOf(1f) }
    var texOffsetX by remember { mutableFloatStateOf(0f) }
    var texOffsetY by remember { mutableFloatStateOf(0f) }
    var texSize by remember { mutableIntStateOf(512) }

    val filteredEntries = remember(dffEntries, searchQuery) {
        if (searchQuery.isBlank()) dffEntries
        else dffEntries.filter { it.name.contains(searchQuery.trim(), ignoreCase = true) }
    }

    val adjustedBmp = remember(sourceBmp, texScale, texRotate, texBrightness, texContrast, texOffsetX, texOffsetY, texSize) {
        val src = sourceBmp ?: return@remember null
        val out = Bitmap.createBitmap(texSize, texSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val cm = ColorMatrix(
            floatArrayOf(
                texContrast, 0f, 0f, 0f, texBrightness,
                0f, texContrast, 0f, 0f, texBrightness,
                0f, 0f, texContrast, 0f, texBrightness,
                0f, 0f, 0f, 1f, 0f
            )
        )
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(cm)
        }
        canvas.save()
        canvas.translate(texSize / 2f + texOffsetX, texSize / 2f + texOffsetY)
        canvas.rotate(texRotate)
        canvas.scale(texScale, texScale)
        canvas.drawBitmap(src, -src.width / 2f, -src.height / 2f, paint)
        canvas.restore()
        out
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                sourceBmp = BitmapFactory.decodeStream(stream)
                status = "Gambar dimuat. Sesuaikan di slider lalu Simpan."
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF1A1C20))
            .padding(8.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Text("XkiSaPort Player Studio", style = MaterialTheme.typography.titleMedium, color = Color.White)
        Text(status, style = MaterialTheme.typography.bodySmall, color = Color(0xFFB0BEC5))

        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = useNpcArchive,
                onClick = { useNpcArchive = true; dffEntries = emptyList(); selectedEntry = null },
                label = { Text("Peds/NPC (1 Badan)", maxLines = 1) }
            )
            FilterChip(
                selected = !useNpcArchive,
                onClick = { useNpcArchive = false; dffEntries = emptyList(); selectedEntry = null },
                label = { Text("CJ Parts", maxLines = 1) }
            )
        }

        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = {
                val all = RwFiles.parseImgEntries(activeImg)
                dffEntries = all.filter { it.name.endsWith(".dff", ignoreCase = true) }
                status = if (dffEntries.isEmpty()) {
                    "${activeImg.name} tidak ditemukan di ${activeImg.absolutePath}"
                } else {
                    "Dimuat ${dffEntries.size} model dari ${activeImg.name}"
                }
            }) { Text("Muat Game", maxLines = 1) }

            OutlinedButton(onClick = {
                val ok = RwFiles.restoreBackup(activeImg, backupDir)
                status = if (ok) "Backup ${activeImg.name} dikembalikan." else "Belum ada backup."
            }) { Text("Restore", maxLines = 1) }
        }

        if (dffEntries.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Cari nama (mis: sweet, ballas1, fam1, torso)") }
            )
            Spacer(Modifier.height(4.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(filteredEntries.take(80)) { entry ->
                    FilterChip(
                        selected = selectedEntry?.name == entry.name,
                        onClick = {
                            selectedEntry = entry
                            targetReplaceName = entry.name.removeSuffix(".dff")
                            val raw = RwFiles.extractEntry(activeImg, entry)
                            val mesh = RwFiles.parseDffFirstMesh(raw)
                            currentMesh = mesh
                            if (mesh != null) {
                                viewportRef?.renderer?.setMesh(mesh)
                                status = "Model aktif: ${entry.name} (${mesh.vertexCount} vertex)"
                            } else {
                                status = "Gagal membaca mesh dari ${entry.name}"
                            }
                        },
                        label = { Text(entry.name.removeSuffix(".dff"), maxLines = 1) }
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .height(310.dp),
            factory = { ctx ->
                ViewportView(ctx).also { viewportRef = it }
            },
            update = { view ->
                view.toolMode = mode
                view.brushRadius = brushRadius
                view.brushStrength = brushStrength
                view.mirrorX = mirrorX
                view.renderer.wireframe = wireframe
                adjustedBmp?.let { view.renderer.setPreviewBitmap(it) }
            }
        )

        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ToolMode.entries.forEach { m ->
                FilterChip(
                    selected = mode == m,
                    onClick = { mode = m },
                    label = { Text(m.name, maxLines = 1) }
                )
            }
        }
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(selected = mirrorX, onClick = { mirrorX = !mirrorX }, label = { Text("Mirror X", maxLines = 1) })
            FilterChip(selected = wireframe, onClick = { wireframe = !wireframe }, label = { Text("Wire", maxLines = 1) })
            OutlinedButton(onClick = { viewportRef?.renderer?.undo() }) { Text("Undo", maxLines = 1) }
            OutlinedButton(onClick = { viewportRef?.renderer?.resetToOriginal() }) { Text("Reset", maxLines = 1) }
        }

        Text("Radius: ${"%.2f".format(brushRadius)}", color = Color.White)
        Slider(value = brushRadius, onValueChange = { brushRadius = it }, valueRange = 0.05f..1.0f)
        Text("Strength: ${"%.2f".format(brushStrength)}", color = Color.White)
        Slider(value = brushStrength, onValueChange = { brushStrength = it }, valueRange = 0.01f..0.3f)

        Spacer(Modifier.height(8.dp))
        Text("Editor Gambar → TXD", style = MaterialTheme.typography.titleSmall, color = Color.White)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Button(onClick = { imagePicker.launch("image/*") }) { Text("Pilih Gambar", maxLines = 1) }
            listOf(256, 512, 1024).forEach { s ->
                FilterChip(selected = texSize == s, onClick = { texSize = s }, label = { Text("${s}px", maxLines = 1) })
            }
        }

        adjustedBmp?.let { bmp ->
            Spacer(Modifier.height(6.dp))
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Preview TXD",
                modifier = Modifier.size(140.dp)
            )
            Text("Scale / Rotate / Brightness / Contrast", color = Color.LightGray)
            Slider(value = texScale, onValueChange = { texScale = it }, valueRange = 0.3f..3.0f)
            Slider(value = texRotate, onValueChange = { texRotate = it }, valueRange = -180f..180f)
            Slider(value = texBrightness, onValueChange = { texBrightness = it }, valueRange = -100f..100f)
            Slider(value = texContrast, onValueChange = { texContrast = it }, valueRange = 0.5f..2.0f)
            Text("Geser X / Y", color = Color.LightGray)
            Slider(value = texOffsetX, onValueChange = { texOffsetX = it }, valueRange = -256f..256f)
            Slider(value = texOffsetY, onValueChange = { texOffsetY = it }, valueRange = -256f..256f)
        }

        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = targetReplaceName,
            onValueChange = { targetReplaceName = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Simpan / Ganti NPC target (tanpa .dff, mis: fam1)") }
        )

        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Button(onClick = {
                val mesh = currentMesh ?: return@Button
                val cleanName = targetReplaceName.trim().removeSuffix(".dff")
                if (cleanName.isEmpty()) return@Button
                val outDff = mesh.exportModifiedDff()
                val f = RwFiles.saveToModLoader(gameDir, "$cleanName.dff", outDff)
                adjustedBmp?.let { bmp ->
                    val txdBytes = RwFiles.buildSingleTextureTxd(cleanName, bmp)
                    RwFiles.saveToModLoader(gameDir, "$cleanName.txd", txdBytes)
                }
                status = "Tersimpan ke ModLoader: ${f.name}"
            }) { Text("Simpan ModLoader", maxLines = 1) }

            OutlinedButton(onClick = {
                val mesh = currentMesh ?: return@OutlinedButton
                val cleanName = targetReplaceName.trim().removeSuffix(".dff")
                if (cleanName.isEmpty()) return@OutlinedButton
                val ok = RwFiles.replaceInImgWithBackup(
                    activeImg,
                    backupDir,
                    "$cleanName.dff",
                    mesh.exportModifiedDff()
                )
                status = if (ok) "Berhasil replace $cleanName.dff (backup dibuat)." else "Gagal / ukuran melebihi slot asli."
            }) { Text("Replace Langsung", maxLines = 1) }
        }
    }
}
