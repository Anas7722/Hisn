package com.hisn.app.browser

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Built-in local self-test page served at https://hisn-test.local/ inside WebView.
 * Generates minimal valid RGB PNG bytes without Bitmap or Canvas so users and CI can
 * exercise the full shouldInterceptRequest -> AImageDecoder -> dHash LRU Cache pipeline offline.
 */
object HisnLocalTestPage {

    fun html(): String = """
        <!DOCTYPE html>
        <html lang="ar" dir="rtl">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1" />
          <style>
            body { font-family: sans-serif; background: #101418; color: #eaeef2; margin: 0; padding: 16px; }
            h1 { font-size: 18px; margin: 0 0 8px 0; }
            p { font-size: 13px; color: #a7b3bf; line-height: 1.5; margin: 0 0 12px 0; }
            .grid { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; }
            .card { background: #1b222a; border-radius: 10px; padding: 10px; }
            .card img { width: 100%; height: 110px; object-fit: cover; border-radius: 6px; display: block; }
            .label { font-size: 12px; margin-top: 6px; color: #cdd6df; }
          </style>
        </head>
        <body>
          <h1>صفحة اختبار حصن (Zero-Leak)</h1>
          <p>تبدأ جميع الصور مطموسة افتراضياً قبل العرض، ثم تُفحص محلياً داخل C++20 مع كاش dHash LRU. أعد تحميل الصفحة أو مرّر لمشاهدة زيادة Cache Hits.</p>
          <div class="grid">
            <div class="card">
              <img src="https://hisn-test.local/img/gradient_a.png" alt="test A" />
              <div class="label">صورة اختبار 1 (فريدة)</div>
            </div>
            <div class="card">
              <img src="https://hisn-test.local/img/gradient_b.png" alt="test B" />
              <div class="label">صورة اختبار 2 (فريدة)</div>
            </div>
            <div class="card">
              <img src="https://hisn-test.local/img/gradient_a_dup.png" alt="test A dup" />
              <div class="label">صورة اختبار 3 (تكرار لـ 1 → Cache Hit)</div>
            </div>
            <div class="card">
              <img src="https://hisn-test.local/img/gradient_c.png" alt="test C" />
              <div class="label">صورة اختبار 4 (فريدة)</div>
            </div>
          </div>
          <p style="margin-top:16px;">يمكنك إدخال أي رابط ويب في الأعلى لتجربة التصفح الفعلي.</p>
        </body>
        </html>
    """.trimIndent()

    fun imageBytesForPath(path: String): ByteArray {
        val variant = when {
            path.contains("gradient_a") -> 0
            path.contains("gradient_b") -> 1
            else -> 2
        }
        return encodeSimplePng(width = 64, height = 64, variant = variant)
    }

    private fun encodeSimplePng(width: Int, height: Int, variant: Int): ByteArray {
        val rawScanlines = ByteArray(height * (1 + width * 3))
        var offset = 0
        for (y in 0 until height) {
            rawScanlines[offset++] = 0 // filter type None
            for (x in 0 until width) {
                val r: Int
                val g: Int
                val b: Int
                when (variant) {
                    0 -> {
                        r = (x * 4).coerceAtMost(255)
                        g = (y * 4).coerceAtMost(255)
                        b = 120
                    }
                    1 -> {
                        r = ((width - x) * 4).coerceAtMost(255)
                        g = 90
                        b = (y * 4).coerceAtMost(255)
                    }
                    else -> {
                        r = 40
                        g = ((x + y) * 2).coerceAtMost(255)
                        b = ((width - y) * 4).coerceAtMost(255)
                    }
                }
                rawScanlines[offset++] = r.toByte()
                rawScanlines[offset++] = g.toByte()
                rawScanlines[offset++] = b.toByte()
            }
        }

        val deflater = Deflater(Deflater.BEST_SPEED)
        deflater.setInput(rawScanlines)
        deflater.finish()
        val idatStream = ByteArrayOutputStream()
        val tmp = ByteArray(1024)
        while (!deflater.finished()) {
            val count = deflater.deflate(tmp)
            if (count > 0) idatStream.write(tmp, 0, count)
        }
        deflater.end()

        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))

        val ihdr = ByteBuffer.allocate(13)
            .putInt(width)
            .putInt(height)
            .put(8.toByte()) // bit depth
            .put(2.toByte()) // color type RGB
            .put(0.toByte()) // compression
            .put(0.toByte()) // filter
            .put(0.toByte()) // interlace
            .array()
        writeChunk(out, "IHDR", ihdr)
        writeChunk(out, "IDAT", idatStream.toByteArray())
        writeChunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun writeChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        val crc = CRC32()
        crc.update(typeBytes)
        crc.update(data)
        out.write(ByteBuffer.allocate(4).putInt(data.size).array())
        out.write(typeBytes)
        out.write(data)
        out.write(ByteBuffer.allocate(4).putInt(crc.value.toInt()).array())
    }
}
