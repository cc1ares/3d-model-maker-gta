package com.xkisaport.playerstudio

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.view.MotionEvent
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

enum class ToolMode { ORBIT, GRAB, SMOOTH, INFLATE, DEFLATE, SCALE }

class ViewportView(context: Context) : GLSurfaceView(context) {
    val renderer = PlayerRenderer()

    var toolMode: ToolMode = ToolMode.ORBIT
    var brushRadius: Float = 0.25f
    var brushStrength: Float = 0.08f
    var mirrorX: Boolean = true

    private var prevX = 0f
    private var prevY = 0f
    private var prevDist = 0f
    private var strokeStarted = false

    init {
        setEGLContextClientVersion(3)
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                prevX = event.x
                prevY = event.y
                strokeStarted = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount == 2) {
                    prevDist = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount == 2) {
                    val dist = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                    val delta = dist - prevDist
                    prevDist = dist
                    renderer.zoom(delta * 0.008f)
                } else {
                    val dx = event.x - prevX
                    val dy = event.y - prevY
                    prevX = event.x
                    prevY = event.y
                    if (toolMode == ToolMode.ORBIT) {
                        renderer.orbit(dx * 0.5f, dy * 0.5f)
                    } else {
                        if (!strokeStarted) {
                            renderer.saveUndo()
                            strokeStarted = true
                        }
                        renderer.applySculpt(
                            normX = (event.x / width.coerceAtLeast(1)) * 2f - 1f,
                            normY = 1f - (event.y / height.coerceAtLeast(1)) * 2f,
                            dx = dx / width.coerceAtLeast(1),
                            dy = -dy / height.coerceAtLeast(1),
                            mode = toolMode,
                            radius = brushRadius,
                            strength = brushStrength,
                            mirrorX = mirrorX
                        )
                    }
                }
            }
        }
        return true
    }
}

class PlayerRenderer : GLSurfaceView.Renderer {
    private var program = 0
    private var textureId = 0
    private var pendingBitmap: Bitmap? = null
    private var mesh: DffMesh? = null
    private var originalVerts: FloatArray? = null
    private var vertexBuffer: FloatBuffer? = null
    private var indexBuffer: IntBuffer? = null

    var wireframe = false
    private var yaw = 0f
    private var pitch = 10f
    private var distance = 3.0f
    private var centerX = 0f
    private var centerY = 0f
    private var centerZ = 0f

    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val mvp = FloatArray(16)

    fun setMesh(newMesh: DffMesh) {
        mesh = newMesh
        originalVerts = newMesh.vertices.copyOf()
        recomputeBoundsAndFrame(newMesh.vertices)
        uploadBuffers()
    }

    private fun recomputeBoundsAndFrame(v: FloatArray) {
        if (v.isEmpty()) return
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var minZ = Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        for (i in v.indices step 3) {
            val gx = v[i]
            val gy = v[i + 2]
            val gz = -v[i + 1]
            if (gx < minX) minX = gx; if (gx > maxX) maxX = gx
            if (gy < minY) minY = gy; if (gy > maxY) maxY = gy
            if (gz < minZ) minZ = gz; if (gz > maxZ) maxZ = gz
        }
        centerX = (minX + maxX) * 0.5f
        centerY = (minY + maxY) * 0.5f
        centerZ = (minZ + maxZ) * 0.5f
        val size = maxOf(maxX - minX, maxY - minY, maxZ - minZ).coerceAtLeast(0.2f)
        distance = (size * 1.9f).coerceIn(0.6f, 12.0f)
        yaw = 0f
        pitch = 8f
    }

    fun setPreviewBitmap(bitmap: Bitmap) {
        pendingBitmap = bitmap
    }

    fun saveUndo() {
        mesh?.saveUndo()
    }

    fun undo() {
        if (mesh?.undo() == true) uploadBuffers()
    }

    fun resetToOriginal() {
        val m = mesh ?: return
        val orig = originalVerts ?: return
        m.saveUndo()
        orig.copyInto(m.vertices)
        recomputeBoundsAndFrame(m.vertices)
        uploadBuffers()
    }

    fun orbit(dYaw: Float, dPitch: Float) {
        yaw += dYaw
        pitch = (pitch + dPitch).coerceIn(-80f, 80f)
    }

    fun zoom(delta: Float) {
        distance = (distance - delta).coerceIn(0.3f, 20.0f)
    }

    fun applySculpt(
        normX: Float,
        normY: Float,
        dx: Float,
        dy: Float,
        mode: ToolMode,
        radius: Float,
        strength: Float,
        mirrorX: Boolean
    ) {
        val m = mesh ?: return
        val v = m.vertices

        if (mode == ToolMode.SCALE) {
            val factor = (1f + dy * strength * 4f).coerceIn(0.95f, 1.05f)
            for (i in 0 until m.vertexCount) {
                val idx = i * 3
                v[idx] *= factor
                v[idx + 1] *= factor
                v[idx + 2] *= factor
            }
            uploadBuffers()
            return
        }

        val targetX = centerX + normX * (distance * 0.35f)
        val targetZ = centerY + normY * (distance * 0.45f)

        for (i in 0 until m.vertexCount) {
            val idx = i * 3
            val vx = v[idx]
            val vy = v[idx + 1]
            val vz = v[idx + 2]
            val dist = sqrt((vx - targetX) * (vx - targetX) + (vz - targetZ) * (vz - targetZ))
            val mirrorDist = if (mirrorX) {
                sqrt((-vx - targetX) * (-vx - targetX) + (vz - targetZ) * (vz - targetZ))
            } else Float.MAX_VALUE

            val hitPrimary = dist < radius
            val hitMirror = mirrorX && mirrorDist < radius
            if (!hitPrimary && !hitMirror) continue

            val falloff = (1f - (minOf(dist, mirrorDist) / radius)).coerceIn(0f, 1f)
            val signX = if (hitMirror && !hitPrimary) -1f else 1f

            when (mode) {
                ToolMode.GRAB -> {
                    v[idx] += dx * strength * 4f * falloff * signX
                    v[idx + 2] += dy * strength * 4f * falloff
                }
                ToolMode.INFLATE -> {
                    val len = sqrt(vx * vx + vy * vy + 0.0001f)
                    v[idx] += (vx / len) * strength * 0.2f * falloff
                    v[idx + 1] += (vy / len) * strength * 0.2f * falloff
                }
                ToolMode.DEFLATE -> {
                    val len = sqrt(vx * vx + vy * vy + 0.0001f)
                    v[idx] -= (vx / len) * strength * 0.2f * falloff
                    v[idx + 1] -= (vy / len) * strength * 0.2f * falloff
                }
                ToolMode.SMOOTH -> {
                    v[idx] *= (1f - 0.05f * strength * falloff)
                    v[idx + 1] *= (1f - 0.05f * strength * falloff)
                }
                else -> Unit
            }
        }
        uploadBuffers()
    }

    private fun uploadBuffers() {
        val m = mesh ?: return
        vertexBuffer = ByteBuffer.allocateDirect(m.vertices.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(m.vertices)
                position(0)
            }
        indexBuffer = ByteBuffer.allocateDirect(m.triangleIndices.size * 4)
            .order(ByteOrder.nativeOrder()).asIntBuffer().apply {
                put(m.triangleIndices)
                position(0)
            }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0.11f, 0.12f, 0.14f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)

        val vShader = """
            #version 300 es
            uniform mat4 uMvp;
            layout(location = 0) in vec3 aPos;
            out float vShade;
            void main() {
                gl_Position = uMvp * vec4(aPos.x, aPos.z, -aPos.y, 1.0);
                vShade = clamp(0.45 + (aPos.z + 1.0) * 0.28, 0.28, 1.0);
            }
        """.trimIndent()
        val fShader = """
            #version 300 es
            precision mediump float;
            uniform vec3 uColor;
            in float vShade;
            out vec4 outColor;
            void main() {
                outColor = vec4(uColor * vShade, 1.0);
            }
        """.trimIndent()

        program = createProgram(vShader, fShader)
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        textureId = tex[0]
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        Matrix.perspectiveM(proj, 0, 45f, width.toFloat() / height.coerceAtLeast(1), 0.05f, 150f)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        pendingBitmap?.let { bmp ->
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
            pendingBitmap = null
        }

        val m = mesh ?: return
        val vb = vertexBuffer ?: return
        val ib = indexBuffer ?: return

        val radY = Math.toRadians(yaw.toDouble())
        val radP = Math.toRadians(pitch.toDouble())
        val cx = centerX + (distance * cos(radP) * sin(radY)).toFloat()
        val cy = centerY + (distance * sin(radP)).toFloat()
        val cz = centerZ + (distance * cos(radP) * cos(radY)).toFloat()
        Matrix.setLookAtM(view, 0, cx, cy, cz, centerX, centerY, centerZ, 0f, 1f, 0f)
        Matrix.multiplyMM(mvp, 0, proj, 0, view, 0)

        GLES30.glUseProgram(program)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(program, "uMvp"), 1, false, mvp, 0)
        GLES30.glUniform3f(
            GLES30.glGetUniformLocation(program, "uColor"),
            if (wireframe) 0.35f else 0.90f,
            if (wireframe) 0.85f else 0.68f,
            if (wireframe) 1.0f else 0.45f
        )
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, vb)
        val drawMode = if (wireframe) GLES30.GL_LINES else GLES30.GL_TRIANGLES
        GLES30.glDrawElements(drawMode, m.triangleIndices.size, GLES30.GL_UNSIGNED_INT, ib)
        GLES30.glDisableVertexAttribArray(0)
    }

    private fun createProgram(vs: String, fs: String): Int {
        fun compile(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, compile(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(p, compile(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(p)
        return p
    }
}
