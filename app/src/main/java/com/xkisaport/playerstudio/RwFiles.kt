package com.xkisaport.playerstudio

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class ImgEntry(
    val name: String,
    val offsetBytes: Long,
    val sizeBytes: Long
)

class DffMesh(
    val rawBytes: ByteArray,
    val vertexOffsetInBytes: Int,
    val vertexCount: Int,
    val triangleIndices: IntArray,
    val vertices: FloatArray
) {
    private val undoStack = ArrayDeque<FloatArray>()

    fun saveUndo() {
        if (undoStack.size >= 20) undoStack.removeFirst()
        undoStack.addLast(vertices.copyOf())
    }

    fun undo(): Boolean {
        val prev = undoStack.removeLastOrNull() ?: return false
        prev.copyInto(vertices)
        return true
    }

    fun exportModifiedDff(): ByteArray {
        val out = rawBytes.copyOf()
        val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in vertices.indices) {
            buf.putFloat(vertexOffsetInBytes + i * 4, vertices[i])
        }
        return out
    }
}

object RwFiles {
    const val DEFAULT_GAME_PATH = "/sdcard/XkiSaPort"
    private const val SECTOR_SIZE = 2048L

    fun parseImgEntries(imgFile: File): List<ImgEntry> {
        if (!imgFile.exists()) return emptyList()
        RandomAccessFile(imgFile, "r").use { raf ->
            val header = ByteArray(8)
            if (raf.read(header) < 8) return emptyList()
            val magic = String(header, 0, 4, Charsets.US_ASCII)
            if (magic != "VER2") return emptyList()
            val count = ByteBuffer.wrap(header, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val list = ArrayList<ImgEntry>(count)
            val rec = ByteArray(32)
            for (i in 0 until count) {
                if (raf.read(rec) < 32) break
                val bb = ByteBuffer.wrap(rec).order(ByteOrder.LITTLE_ENDIAN)
                val offsetSec = bb.int.toLong() and 0xFFFFFFFFL
                val streamSize = bb.short.toLong() and 0xFFFFL
                val archiveSize = bb.short.toLong() and 0xFFFFL
                val sizeSec = if (archiveSize > 0) archiveSize else streamSize
                val nameBytes = ByteArray(24)
                bb.get(nameBytes)
                val nul = nameBytes.indexOf(0.toByte())
                val name = String(nameBytes, 0, if (nul >= 0) nul else 24, Charsets.US_ASCII).trim()
                if (name.isNotEmpty()) {
                    list.add(ImgEntry(name, offsetSec * SECTOR_SIZE, sizeSec * SECTOR_SIZE))
                }
            }
            return list
        }
    }

    fun extractEntry(imgFile: File, entry: ImgEntry): ByteArray {
        RandomAccessFile(imgFile, "r").use { raf ->
            raf.seek(entry.offsetBytes)
            val data = ByteArray(entry.sizeBytes.toInt())
            raf.readFully(data)
            return data
        }
    }

    fun saveToModLoader(gameDir: File, fileName: String, data: ByteArray): File {
        val dir = File(gameDir, "modloader/XkiPlayerStudio")
        dir.mkdirs()
        val out = File(dir, fileName)
        out.writeBytes(data)
        return out
    }

    fun replaceInImgWithBackup(
        imgFile: File,
        backupDir: File,
        targetName: String,
        newData: ByteArray
    ): Boolean {
        backupDir.mkdirs()
        val backupFile = File(backupDir, "${imgFile.name}.bak")
        if (!backupFile.exists()) {
            imgFile.copyTo(backupFile, overwrite = true)
        }
        val entries = parseImgEntries(imgFile)
        val target = entries.find { it.name.equals(targetName, ignoreCase = true) } ?: return false
        val paddedSize = ((newData.size + SECTOR_SIZE.toInt() - 1) / SECTOR_SIZE.toInt()) * SECTOR_SIZE.toInt()
        if (paddedSize <= target.sizeBytes.toInt()) {
            RandomAccessFile(imgFile, "rw").use { raf ->
                raf.seek(target.offsetBytes)
                val padded = ByteArray(target.sizeBytes.toInt())
                System.arraycopy(newData, 0, padded, 0, newData.size)
                raf.write(padded)
            }
            return true
        }
        return false
    }

    fun restoreBackup(imgFile: File, backupDir: File): Boolean {
        val bak = File(backupDir, "${imgFile.name}.bak")
        if (!bak.exists()) return false
        bak.copyTo(imgFile, overwrite = true)
        return true
    }

    fun parseDffFirstMesh(dff: ByteArray): DffMesh? {
        val bb = ByteBuffer.wrap(dff).order(ByteOrder.LITTLE_ENDIAN)
        fun findChunk(start: Int, end: Int, targetType: Int): Pair<Int, Int>? {
            var pos = start
            while (pos + 12 <= end) {
                val type = bb.getInt(pos)
                val size = bb.getInt(pos + 4)
                val dataStart = pos + 12
                val dataEnd = (dataStart + size).coerceAtMost(end)
                if (type == targetType) return dataStart to dataEnd
                if (type == 0x10 || type == 0x1A || type == 0x0F || type == 0x0E) {
                    val nested = findChunk(dataStart, dataEnd, targetType)
                    if (nested != null) return nested
                }
                if (size < 0 || dataEnd <= pos) break
                pos = dataEnd
            }
            return null
        }

        val geom = findChunk(0, dff.size, 0x0F) ?: return null
        val struct = findChunk(geom.first, geom.second, 0x01) ?: return null
        var p = struct.first
        if (p + 16 > struct.second) return null

        val flags = bb.getInt(p); p += 4
        val numTris = bb.getInt(p); p += 4
        val numVerts = bb.getInt(p); p += 4
        p += 4 // numMorphTargets
        if (numVerts <= 0 || numVerts > 100_000) return null

        val hasPreLit = (flags and 0x08) != 0
        val hasUV1 = (flags and 0x04) != 0
        val hasUV2 = (flags and 0x80) != 0
        val numTexSets = when {
            hasUV2 -> ((flags ushr 16) and 0xFF).coerceAtLeast(1)
            hasUV1 -> 1
            else -> 0
        }

        if (hasPreLit) p += numVerts * 4
        if (numTexSets > 0) p += numTexSets * numVerts * 8

        val indices = IntArray(numTris * 3)
        for (i in 0 until numTris) {
            if (p + 8 > struct.second) break
            val v2 = bb.getShort(p).toInt() and 0xFFFF
            val v1 = bb.getShort(p + 2).toInt() and 0xFFFF
            val v3 = bb.getShort(p + 6).toInt() and 0xFFFF
            indices[i * 3] = v1
            indices[i * 3 + 1] = v2
            indices[i * 3 + 2] = v3
            p += 8
        }

        if (p + 24 > struct.second) return null
        p += 16
        val hasVerts = bb.getInt(p) != 0; p += 4
        p += 4 // hasNormals
        if (!hasVerts || p + numVerts * 12 > struct.second) return null

        val vertOffset = p
        val verts = FloatArray(numVerts * 3)
        for (i in verts.indices) {
            verts[i] = bb.getFloat(vertOffset + i * 4)
        }
        return DffMesh(dff, vertOffset, numVerts, indices, verts)
    }

    fun buildSingleTextureTxd(textureName: String, bitmap: Bitmap): ByteArray {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val bgra = ByteArray(w * h * 4)
        for (i in pixels.indices) {
            val c = pixels[i]
            bgra[i * 4] = (c and 0xFF).toByte()
            bgra[i * 4 + 1] = ((c shr 8) and 0xFF).toByte()
            bgra[i * 4 + 2] = ((c shr 16) and 0xFF).toByte()
            bgra[i * 4 + 3] = ((c shr 24) and 0xFF).toByte()
        }

        val rwVersion = 0x1803FFFF
        fun chunk(type: Int, payload: ByteArray): ByteArray {
            val bb = ByteBuffer.allocate(12 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            bb.putInt(type)
            bb.putInt(payload.size)
            bb.putInt(rwVersion)
            bb.put(payload)
            return bb.array()
        }

        val texStruct = ByteArrayOutputStream()
        val hdr = ByteBuffer.allocate(92).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putInt(9) // D3D9
        hdr.putInt(0x1106)
        val nameBytes = ByteArray(32)
        val srcName = textureName.take(31).toByteArray(Charsets.US_ASCII)
        System.arraycopy(srcName, 0, nameBytes, 0, srcName.size)
        hdr.put(nameBytes)
        hdr.put(ByteArray(32))
        hdr.putInt(0x0500) // RASTER_8888
        hdr.putInt(0x15) // D3DFMT_A8R8G8B8
        hdr.putShort(w.toShort())
        hdr.putShort(h.toShort())
        hdr.put(32.toByte())
        hdr.put(1.toByte())
        hdr.put(4.toByte())
        hdr.put(0x01.toByte())
        hdr.putInt(bgra.size)
        texStruct.write(hdr.array())
        texStruct.write(bgra)

        val texNative = chunk(0x15, chunk(0x01, texStruct.toByteArray()) + chunk(0x03, ByteArray(0)))
        val dictHeader = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(1.toShort()).putShort(2.toShort()).array()
        val dictBody = chunk(0x01, dictHeader) + texNative + chunk(0x03, ByteArray(0))
        return chunk(0x16, dictBody)
    }
}
