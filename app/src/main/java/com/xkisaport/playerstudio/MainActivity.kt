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
import androidx.compose.foundation.layout.*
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
    val imgFile = remember { File(gameDir, "models/player.img") }
    val backupDir = remember { File(gameDir, "backup_player") }

    var status by remember { mutableStateOf("Siap. Sambung ke /sdcard/XkiSaPort/") }
    var dffEntries by remember { mutableStateOf(listOf<ImgEntry>()) }
    var selectedEntry by remember { mutableStateOf<ImgEntry?>(null) }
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
                status = "Gambar dimuat. Sesuaikan di slider lalu Simpan ModLoader."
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
            Button(onClick = {
                val all = RwFiles.parseImgEntries(imgFile)
                dffEntries = all.filter { it.name.endsWith(".dff", ignoreCase = true) }
                status = if (dffEntries.isEmpty()) {
                    "player.img tidak ditemukan di ${imgFile.absolutePath}"
                } else {
                    "Ditemukan ${dffEntries.size} model .dff"
                }
            }) { Text("Muat Game") }

            OutlinedButton(onClick = {
                val ok = RwFiles.restoreBackup(imgFile, backupDir)
                status = if (ok) "Backup berhasil dikembalikan." else "Belum ada backup."
            }) { Text("Restore") }
        }

        if (dffEntries.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                dffEntries.take(4).forEach { entry ->
                    FilterChip(
                        selected = selectedEntry?.name == entry.name,
                        onClick = {
                            selectedEntry = entry
                            val raw = RwFiles.extractEntry(imgFile, entry)
                            val mesh = RwFiles.parseDffFirstMesh(raw)
                            currentMesh = mesh
                            if (mesh != null) {
                                viewportRef?.renderer?.setMesh(mesh)
                                status = "Model aktif: ${entry.name} (${mesh.vertexCount} vertex)"
                            } else {
                                status = "Gagal membaca mesh dari ${entry.name}"
                            }
                        },
                        label = { Text(entry.name.removeSuffix(".dff")) }
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp),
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
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ToolMode.entries.forEach { m ->
                FilterChip(selected = mode == m, onClick = { mode = m }, label = { Text(m.name) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = mirrorX, onClick = { mirrorX = !mirrorX }, label = { Text("Mirror X") })
            FilterChip(selected = wireframe, onClick = { wireframe = !wireframe }, label = { Text("Wire") })
            OutlinedButton(onClick = { viewportRef?.renderer?.undo() }) { Text("Undo") }
        }

        Text("Radius: ${"%.2f".format(brushRadius)}", color = Color.White)
        Slider(value = brushRadius, onValueChange = { brushRadius = it }, valueRange = 0.05f..0.8f)
        Text("Strength: ${"%.2f".format(brushStrength)}", color = Color.White)
        Slider(value = brushStrength, onValueChange = { brushStrength = it }, valueRange = 0.01f..0.3f)

        Spacer(Modifier.height(8.dp))
        Text("Editor Gambar → TXD", style = MaterialTheme.typography.titleSmall, color = Color.White)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = { imagePicker.launch("image/*") }) { Text("Pilih Gambar") }
            listOf(256, 512, 1024).forEach { s ->
                FilterChip(selected = texSize == s, onClick = { texSize = s }, label = { Text("${s}px") })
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

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = {
                val entry = selectedEntry ?: return@Button
                val mesh = currentMesh ?: return@Button
                val outDff = mesh.exportModifiedDff()
                val f = RwFiles.saveToModLoader(gameDir, entry.name, outDff)
                adjustedBmp?.let { bmp ->
                    val txdName = entry.name.replace(".dff", ".txd", ignoreCase = true)
                    val txdBytes = RwFiles.buildSingleTextureTxd(entry.name.removeSuffix(".dff"), bmp)
                    RwFiles.saveToModLoader(gameDir, txdName, txdBytes)
                }
                status = "Tersimpan otomatis ke ModLoader: ${f.name}"
            }) { Text("Simpan ModLoader") }

            OutlinedButton(onClick = {
                val entry = selectedEntry ?: return@OutlinedButton
                val mesh = currentMesh ?: return@OutlinedButton
                val ok = RwFiles.replaceInImgWithBackup(
                    imgFile,
                    backupDir,
                    entry.name,
                    mesh.exportModifiedDff()
                )
                status = if (ok) "Berhasil replace player.img (backup dibuat)." else "Gagal/ukuran melebihi slot asli."
            }) { Text("Replace Langsung") }
        }
    }
}
