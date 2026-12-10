package com.example.bruceimg

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

class MainActivity : Activity() {

    companion object {
        const val PORT = 8080
        const val REQ_PICK = 1
        const val OUT_W = 240
        const val OUT_H = 135
    }

    @Volatile private var jpeg: ByteArray? = null
    @Volatile private var version = 0
    private var server: ServerSocket? = null
    private var source: Bitmap? = null
    private var cropMode = true

    private lateinit var preview: ImageView
    private lateinit var status: TextView
    private lateinit var ipText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        startServer()
    }

    override fun onResume() {
        super.onResume()
        refreshIps()
    }

    override fun onDestroy() {
        super.onDestroy()
        try { server?.close() } catch (_: Exception) {}
    }

    // ---------------- UI ----------------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(14, 16, 26))
            setPadding(dp(20), dp(40), dp(20), dp(20))
        }

        val title = TextView(this).apply {
            text = "Bruce Image"
            textSize = 26f
            setTextColor(Color.WHITE)
        }
        root.addView(title)

        ipText = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.rgb(0, 180, 255))
            setPadding(0, dp(8), 0, dp(16))
        }
        root.addView(ipText)

        preview = ImageView(this).apply {
            setBackgroundColor(Color.BLACK)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        root.addView(
            preview,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(200))
        )

        status = TextView(this).apply {
            text = "Выбери картинку"
            textSize = 14f
            setTextColor(Color.rgb(140, 140, 160))
            setPadding(0, dp(12), 0, dp(12))
        }
        root.addView(status)

        val crop = CheckBox(this).apply {
            text = "Заполнить экран (обрезать края)"
            setTextColor(Color.WHITE)
            isChecked = true
            setOnCheckedChangeListener { _, checked ->
                cropMode = checked
                process()
            }
        }
        root.addView(crop)

        val pick = Button(this).apply {
            text = "Выбрать картинку"
            setOnClickListener {
                val i = Intent(Intent.ACTION_GET_CONTENT).apply {
                    type = "image/*"
                    addCategory(Intent.CATEGORY_OPENABLE)
                }
                startActivityForResult(Intent.createChooser(i, "Картинка"), REQ_PICK)
            }
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(16)
        root.addView(pick, lp)

        val hint = TextView(this).apply {
            text = "Держи приложение открытым: сервер работает, пока оно на экране."
            textSize = 12f
            setTextColor(Color.rgb(110, 110, 130))
            gravity = Gravity.START
            setPadding(0, dp(16), 0, 0)
        }
        root.addView(hint)

        setContentView(root)
    }

    private fun refreshIps() {
        val ips = localIps()
        ipText.text = if (ips.isEmpty()) {
            "Нет сети. Включи Wi-Fi или хотспот."
        } else {
            "IP телефона (порт $PORT):\n" + ips.joinToString("\n")
        }
    }

    private fun localIps(): List<String> {
        val result = ArrayList<String>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return result
            for (nif in ifaces) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address) {
                        result.add("${addr.hostAddress}  (${nif.name})")
                    }
                }
            }
        } catch (_: Exception) {}
        return result
    }

    // ---------------- Картинка ----------------

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        status.text = "Обработка..."
        thread {
            val bmp = loadBitmap(uri)
            runOnUiThread {
                if (bmp == null) {
                    status.text = "Не удалось открыть картинку"
                } else {
                    source = bmp
                    process()
                }
            }
        }
    }

    private fun loadBitmap(uri: Uri): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= OUT_W * 2 &&
                bounds.outHeight / (sample * 2) >= OUT_H * 2
            ) sample *= 2

            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return null

            var orientation = ExifInterface.ORIENTATION_NORMAL
            try {
                contentResolver.openInputStream(uri)?.use {
                    orientation = ExifInterface(it).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                }
            } catch (_: Exception) {}

            val m = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
                else -> return bmp
            }
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        } catch (_: Throwable) {
            null
        }
    }

    // Масштабирование до 240x135 и упаковка в JPEG
    private fun process() {
        val src = source ?: return
        val out = Bitmap.createBitmap(OUT_W, OUT_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)

        val sx = OUT_W.toFloat() / src.width
        val sy = OUT_H.toFloat() / src.height
        val scale = if (cropMode) max(sx, sy) else min(sx, sy)
        val w = src.width * scale
        val h = src.height * scale
        val dst = RectF(
            (OUT_W - w) / 2f, (OUT_H - h) / 2f,
            (OUT_W + w) / 2f, (OUT_H + h) / 2f
        )
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmap(src, null, dst, paint)

        val bos = ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.JPEG, 75, bos)
        jpeg = bos.toByteArray()
        version++

        preview.setImageBitmap(out)
        status.text = "Готово: ${jpeg!!.size / 1024} КБ, версия $version"
    }

    // ---------------- HTTP-сервер ----------------

    private fun startServer() {
        thread(isDaemon = true) {
            try {
                val ss = ServerSocket(PORT)
                server = ss
                while (!ss.isClosed) {
                    val client = ss.accept()
                    thread(isDaemon = true) { handle(client) }
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Сервер: ${e.message}" }
            }
        }
    }

    private fun handle(socket: Socket) {
        try {
            socket.use { s ->
                s.soTimeout = 5000
                val reader = s.getInputStream().bufferedReader()
                val requestLine = reader.readLine() ?: return
                while (true) {
                    val l = reader.readLine()
                    if (l == null || l.isEmpty()) break
                }
                val path = requestLine.split(" ").getOrNull(1) ?: "/"
                val out = s.getOutputStream()
                val route = path.substringBefore('?')
                val query = path.substringAfter('?', "")
                val data = jpeg
                when {
                    route == "/v" ->
                        respond(
                            out, 200, "text/plain",
                            "$version,${data?.size ?: 0}".toByteArray()
                        )
                    route.startsWith("/img") && data != null -> {
                        var off = 0
                        var len = data.size
                        for (kv in query.split("&")) {
                            val kvp = kv.split("=")
                            if (kvp.size == 2) {
                                if (kvp[0] == "o") off = kvp[1].toIntOrNull() ?: 0
                                if (kvp[0] == "n") len = kvp[1].toIntOrNull() ?: len
                            }
                        }
                        off = off.coerceIn(0, data.size)
                        val end = minOf(data.size, off + maxOf(len, 0))
                        respond(out, 200, "image/jpeg", data.copyOfRange(off, end))
                    }
                    else ->
                        respond(out, 404, "text/plain", "not found".toByteArray())
                }
            }
        } catch (_: Exception) {}
    }

    private fun respond(out: OutputStream, code: Int, type: String, body: ByteArray) {
        val text = if (code == 200) "OK" else "Not Found"
        val head = "HTTP/1.1 $code $text\r\n" +
            "Content-Type: $type\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray())
        out.write(body)
        out.flush()
    }
}
