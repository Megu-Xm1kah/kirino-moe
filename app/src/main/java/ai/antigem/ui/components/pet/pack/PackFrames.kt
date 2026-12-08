package ai.antigem.ui.components.pet.pack

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.CRC32
import kotlin.math.max
import kotlin.math.min

/*
 * Pictures for packs made by a model through pet_mcp (or any frames): pixel-art text grids, SVG, PNG/JPEG/WebP frames,
 * a sprite sheet to cut, an animated GIF or APNG. [PackBuilder] turns them into a normal schema-1 pack (one sheet per
 * animation, identical frames stored once), so what a model makes opens in dsh-Go too and goes through the same checks
 * and bake as any import.
 */

internal class Frames(val bitmaps: List<Bitmap>, val ms: List<Int>, /** Picture px per art px. */ val scale: Int)

/** Reads a path on this phone, a file:// / http(s) link or a data: URI (at most [max] bytes). */
internal object PackSource {
    suspend fun bytes(context: Context, src: String, max: Long = 24L * 1024 * 1024): ByteArray = withContext(Dispatchers.IO) {
        val s = src.trim()
        when {
            s.startsWith("data:") -> {
                val comma = s.indexOf(',')
                if (comma < 0 || !s.substring(0, comma).contains("base64")) throw PackError("source", "a data: URI must be base64")
                Base64.decode(s.substring(comma + 1), Base64.DEFAULT).also { if (it.size > max) throw PackError("source", "too big") }
            }
            s.startsWith("http://") || s.startsWith("https://") -> {
                val c = URL(s).openConnection() as HttpURLConnection
                c.connectTimeout = 15000
                c.readTimeout = 30000
                c.instanceFollowRedirects = true
                try {
                    if (c.responseCode !in 200..299) throw PackError("source", "HTTP ${c.responseCode} for $s")
                    c.inputStream.use { PackImport.readCapped(it, max, s) }
                } finally {
                    c.disconnect()
                }
            }
            s.startsWith("/") || s.startsWith("file://") -> {
                val f = File(s.removePrefix("file://"))
                if (!f.isFile) throw PackError("source", "no file at $s")
                if (!f.canRead()) throw PackError("source", "the app can't read $s: put it in Kirino's home folder")
                if (f.length() > max) throw PackError("source", "$s is too big")
                f.readBytes()
            }
            else -> throw PackError("source", "give an absolute path on this phone, an http(s) link or a data: URI (got \"${s.take(60)}\")")
        }
    }

    suspend fun file(context: Context, src: String, max: Long, suffix: String): Pair<File, Boolean> {
        val s = src.trim()
        if (s.startsWith("/") || s.startsWith("file://")) {
            val f = File(s.removePrefix("file://"))
            if (!f.isFile) throw PackError("source", "no file at $s")
            if (!f.canRead()) throw PackError("source", "the app can't read $s: put it in Kirino's home folder")
            return f to false
        }
        val b = bytes(context, s, max)
        val t = File(context.cacheDir, "pet-src-${System.nanoTime()}$suffix")
        withContext(Dispatchers.IO) { t.writeBytes(b) }
        return t to true
    }
}

internal object PackFrames {
    private const val MAX_FRAMES = 256
    private const val MAX_SIDE = 1024

    /** The frames one animation spec describes (see pet_format). */
    suspend fun of(context: Context, name: String, a: JSONObject, shared: JSONObject): Frames {
        val fps = a.optDouble("fps", shared.optDouble("fps", 8.0)).coerceIn(0.5, 60.0)
        val defMs = (1000.0 / fps).toInt().coerceAtLeast(16)
        fun msList(n: Int, own: List<Int>?): List<Int> {
            val arr = a.optJSONArray("ms")
            if (arr != null) return (0 until n).map { i -> arr.optInt(min(i, arr.length() - 1), defMs).coerceIn(16, 60_000) }
            if (a.has("ms")) return List(n) { a.optInt("ms", defMs).coerceIn(16, 60_000) }
            return own ?: List(n) { defMs }
        }
        val frames: Frames = when {
            a.has("pixels") -> pixels(name, a.optJSONObject("pixels") ?: throw PackError("frames", "$name.pixels must be an object"), shared).let { Frames(it, msList(it.size, null), 1) }
            a.has("svg") -> {
                val list = strings(a.opt("svg"))
                val w = a.optInt("width", shared.optInt("width", 0))
                val h = a.optInt("height", shared.optInt("height", 0))
                val scale = a.optInt("scale", shared.optInt("scale", 4)).coerceIn(1, 16)
                if (w <= 0 || h <= 0) throw PackError("frames", "$name: svg frames need width and height (art px)")
                val bmps = list.map { svg(context, it, w * scale, h * scale) }
                Frames(bmps, msList(bmps.size, null), scale)
            }
            a.has("gif") -> gif(PackSource.bytes(context, a.getString("gif"))).let { (b, d) -> Frames(b, msList(b.size, d), a.optInt("scale", 1).coerceIn(1, 64)) }
            a.has("apng") -> apng(PackSource.bytes(context, a.getString("apng"))).let { (b, d) -> Frames(b, msList(b.size, d), a.optInt("scale", 1).coerceIn(1, 64)) }
            a.has("sheet") -> {
                val sh = a.optJSONObject("sheet") ?: throw PackError("frames", "$name.sheet must be an object")
                val bmp = decode(PackSource.bytes(context, sh.getString("src")), name)
                val fw = sh.optInt("frameW", 0)
                val fh = sh.optInt("frameH", 0)
                if (fw <= 0 || fh <= 0) throw PackError("frames", "$name.sheet needs frameW and frameH")
                val cols = sh.optInt("cols", max(1, bmp.width / fw)).coerceAtLeast(1)
                val count = sh.optInt("count", cols * (bmp.height / fh)).coerceIn(1, MAX_FRAMES)
                val list = (0 until count).mapNotNull { i ->
                    val x = (i % cols) * fw
                    val y = (i / cols) * fh
                    if (x + fw > bmp.width || y + fh > bmp.height) null else Bitmap.createBitmap(bmp, x, y, fw, fh)
                }
                Frames(list, msList(list.size, null), a.optInt("scale", 1).coerceIn(1, 64))
            }
            a.has("png") || a.has("images") || a.has("image") -> {
                val list = strings(a.opt("png") ?: a.opt("images") ?: a.opt("image"))
                val bmps = list.map { decode(PackSource.bytes(context, it), name) }
                Frames(bmps, msList(bmps.size, null), a.optInt("scale", 1).coerceIn(1, 64))
            }
            else -> throw PackError("frames", "$name: give pixels, svg, png, sheet, gif or apng")
        }
        if (frames.bitmaps.isEmpty()) throw PackError("frames", "$name has no frames")
        if (frames.bitmaps.size > MAX_FRAMES) throw PackError("frames", "$name has more than $MAX_FRAMES frames")
        // a frame order may repeat or bounce frames ("order": [0,1,2,1])
        val order = a.optJSONArray("order")
        if (order != null && order.length() > 0) {
            val idx = (0 until order.length()).map { order.optInt(it, 0).coerceIn(0, frames.bitmaps.size - 1) }
            val ms = msList(idx.size, idx.map { frames.ms[it] })
            return Frames(idx.map { frames.bitmaps[it] }, ms, frames.scale)
        }
        return frames
    }

    private fun strings(v: Any?): List<String> = when (v) {
        is String -> listOf(v)
        is JSONArray -> (0 until v.length()).map { v.optString(it) }.filter { it.isNotBlank() }
        else -> emptyList()
    }

    private fun decode(b: ByteArray, name: String): Bitmap {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        if (o.outWidth <= 0) throw PackError("frames", "$name: not a picture the phone can open")
        if (o.outWidth > PackLimits.SHEET_SIDE || o.outHeight > PackLimits.SHEET_SIDE) throw PackError("frames", "$name: picture over 4096 px")
        return BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inScaled = false })
            ?: throw PackError("frames", "$name: could not decode a picture")
    }

    // ---------------------------------------------------------------------------------------- pixel text

    /**
     * {"palette": {"a": "#ff8800", "b": "#000000aa"}, "frames": [["..aa..", ".abba."], ...]}: one character per pixel;
     * "." and " " are see-through unless the palette says otherwise. The palette may be given once for the whole pack.
     */
    private fun pixels(name: String, p: JSONObject, shared: JSONObject): List<Bitmap> {
        val pal = HashMap<Char, Int>()
        pal['.'] = 0
        pal[' '] = 0
        for (src in listOf(shared.optJSONObject("palette"), p.optJSONObject("palette"))) {
            src ?: continue
            for (k in src.keys()) {
                if (k.length != 1) throw PackError("frames", "palette keys are single characters (got \"$k\")")
                pal[k[0]] = color(src.optString(k)) ?: throw PackError("frames", "palette \"$k\": not a colour (#rgb, #rrggbb or #rrggbbaa)")
            }
        }
        val fr = p.optJSONArray("frames") ?: throw PackError("frames", "$name.pixels.frames")
        val out = ArrayList<Bitmap>()
        var w0 = -1
        var h0 = -1
        for (i in 0 until fr.length()) {
            val rows = fr.optJSONArray(i) ?: throw PackError("frames", "$name.pixels.frames[$i] must be an array of rows")
            val h = rows.length()
            val w = (0 until h).maxOfOrNull { rows.optString(it).length } ?: 0
            if (w == 0 || h == 0) throw PackError("frames", "$name frame $i is empty")
            if (w > MAX_SIDE || h > MAX_SIDE) throw PackError("frames", "$name frame $i is over $MAX_SIDE px")
            if (w0 >= 0 && (w != w0 || h != h0)) throw PackError("frames", "$name: every frame must be ${w0}×$h0 (frame $i is ${w}×$h)")
            w0 = w
            h0 = h
            val px = IntArray(w * h)
            for (y in 0 until h) {
                val row = rows.optString(y)
                for (x in row.indices) {
                    val c = row[x]
                    px[y * w + x] = pal[c] ?: throw PackError("frames", "$name frame $i: \"$c\" is not in the palette")
                }
            }
            out += Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        }
        return out
    }

    /** #rgb, #rgba, #rrggbb, #rrggbbaa (CSS order) or "transparent". */
    fun color(v: String): Int? {
        val s = v.trim().lowercase()
        if (s == "transparent" || s == "none") return 0
        val h = s.removePrefix("#")
        if (!h.all { it in "0123456789abcdef" }) return null
        val full = when (h.length) {
            3 -> h.map { "$it$it" }.joinToString("") + "ff"
            4 -> h.map { "$it$it" }.joinToString("")
            6 -> h + "ff"
            8 -> h
            else -> return null
        }
        val r = full.substring(0, 2).toInt(16)
        val g = full.substring(2, 4).toInt(16)
        val b = full.substring(4, 6).toInt(16)
        val a = full.substring(6, 8).toInt(16)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    // ---------------------------------------------------------------------------------------- SVG

    private var svgLoader: coil.ImageLoader? = null

    private suspend fun svg(context: Context, src: String, w: Int, h: Int): Bitmap {
        if (w > MAX_SIDE * 2 || h > MAX_SIDE * 2) throw PackError("frames", "svg frames are over ${MAX_SIDE * 2} px (lower scale)")
        val text = if (src.trimStart().startsWith("<")) src else String(PackSource.bytes(context, src, 4L * 1024 * 1024))
        val f = File(context.cacheDir, "pet-svg-${System.nanoTime()}.svg")
        try {
            withContext(Dispatchers.IO) { f.writeText(text) }
            val loader = svgLoader ?: coil.ImageLoader.Builder(context.applicationContext)
                .components { add(coil.decode.SvgDecoder.Factory()) }
                .build().also { svgLoader = it }
            val req = coil.request.ImageRequest.Builder(context)
                .data(f)
                .size(w, h)
                .scale(coil.size.Scale.FIT)
                .allowHardware(false)
                .memoryCachePolicy(coil.request.CachePolicy.DISABLED)
                .diskCachePolicy(coil.request.CachePolicy.DISABLED)
                .build()
            val r = loader.execute(req)
            val d = (r as? coil.request.SuccessResult)?.drawable ?: throw PackError("frames", "an SVG frame could not be drawn: ${(r as? coil.request.ErrorResult)?.throwable?.message ?: "?"}")
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val dw = d.intrinsicWidth.takeIf { it > 0 } ?: w
            val dh = d.intrinsicHeight.takeIf { it > 0 } ?: h
            val s = min(w.toFloat() / dw, h.toFloat() / dh)
            val ox = ((w - dw * s) / 2f).toInt()
            val oy = ((h - dh * s) / 2f).toInt()
            d.setBounds(ox, oy, ox + (dw * s).toInt(), oy + (dh * s).toInt())
            d.draw(c)
            return bmp
        } finally {
            f.delete()
        }
    }

    // ---------------------------------------------------------------------------------------- GIF

    /** An animated GIF's full frames (disposal applied) and their delays (ms). */
    fun gif(b: ByteArray): Pair<List<Bitmap>, List<Int>> {
        if (b.size < 13 || String(b, 0, 3) != "GIF") throw PackError("frames", "not a GIF")
        var p = 6
        fun u8() = b[p++].toInt() and 0xff
        fun u16(): Int { val v = (b[p].toInt() and 0xff) or ((b[p + 1].toInt() and 0xff) shl 8); p += 2; return v }
        val w = u16()
        val h = u16()
        if (w <= 0 || h <= 0 || w > MAX_SIDE || h > MAX_SIDE) throw PackError("frames", "GIF size ${w}×$h")
        val flags = u8()
        val bgIndex = u8()
        u8()
        var global: IntArray? = null
        if (flags and 0x80 != 0) global = table(b, p, 2 shl (flags and 7)).also { p += 3 * (2 shl (flags and 7)) }
        val canvas = IntArray(w * h)
        var previous: IntArray? = null
        val frames = ArrayList<Bitmap>()
        val delays = ArrayList<Int>()
        var delay = 100
        var transparent = -1
        var dispose = 0
        while (p < b.size) {
            when (u8()) {
                0x21 -> { // extension
                    val label = u8()
                    if (label == 0xF9) {
                        val size = u8()
                        val pf = u8()
                        delay = u16() * 10
                        val ti = u8()
                        p += size - 4
                        u8() // terminator
                        dispose = (pf shr 2) and 7
                        transparent = if (pf and 1 != 0) ti else -1
                    } else {
                        while (true) { val n = u8(); if (n == 0) break; p += n }
                    }
                }
                0x2C -> { // image
                    val fx = u16(); val fy = u16(); val fw = u16(); val fh = u16()
                    val lf = u8()
                    val table = if (lf and 0x80 != 0) table(b, p, 2 shl (lf and 7)).also { p += 3 * (2 shl (lf and 7)) } else global
                        ?: throw PackError("frames", "GIF without colours")
                    val interlaced = lf and 0x40 != 0
                    val minCode = u8()
                    val data = ByteArrayOutputStream()
                    while (true) { val n = u8(); if (n == 0) break; data.write(b, p, n); p += n }
                    val idx = lzw(data.toByteArray(), minCode, fw * fh)
                    if (dispose == 3) previous = canvas.copyOf()
                    for (i in 0 until fw * fh) {
                        val c = idx[i].toInt() and 0xff
                        if (c == transparent) continue
                        var row = i / fw
                        if (interlaced) row = deinterlace(row, fh)
                        val x = fx + i % fw
                        val y = fy + row
                        if (x < w && y < h && c < table.size) canvas[y * w + x] = table[c]
                    }
                    frames += Bitmap.createBitmap(canvas, w, h, Bitmap.Config.ARGB_8888)
                    delays += if (delay <= 10) 100 else delay
                    if (frames.size > MAX_FRAMES) throw PackError("frames", "GIF has over $MAX_FRAMES frames")
                    when (dispose) {
                        2 -> for (y in fy until min(h, fy + fh)) for (x in fx until min(w, fx + fw)) canvas[y * w + x] = 0
                        3 -> previous?.copyInto(canvas)
                    }
                    delay = 100
                    transparent = -1
                    dispose = 0
                }
                0x3B -> break
                else -> break
            }
        }
        if (frames.isEmpty()) throw PackError("frames", "the GIF has no frames")
        @Suppress("UNUSED_VARIABLE") val unused = bgIndex
        return frames to delays
    }

    private fun table(b: ByteArray, at: Int, n: Int): IntArray = IntArray(n) { i ->
        val o = at + i * 3
        if (o + 2 >= b.size) 0 else (0xff shl 24) or ((b[o].toInt() and 0xff) shl 16) or ((b[o + 1].toInt() and 0xff) shl 8) or (b[o + 2].toInt() and 0xff)
    }

    private fun deinterlace(row: Int, h: Int): Int {
        val p1 = (h + 7) / 8
        val p2 = (h + 3) / 8
        val p3 = (h + 1) / 4
        return when {
            row < p1 -> row * 8
            row < p1 + p2 -> (row - p1) * 8 + 4
            row < p1 + p2 + p3 -> (row - p1 - p2) * 4 + 2
            else -> (row - p1 - p2 - p3) * 2 + 1
        }
    }

    private fun lzw(data: ByteArray, minCode: Int, n: Int): ByteArray {
        val out = ByteArray(n)
        val clear = 1 shl minCode
        val end = clear + 1
        val prefix = IntArray(4096)
        val suffix = ByteArray(4096)
        val stack = ByteArray(4097)
        var codeSize = minCode + 1
        var next = clear + 2
        var old = -1
        var first = 0
        var bits = 0
        var acc = 0
        var o = 0
        var i = 0
        for (k in 0 until clear) suffix[k] = k.toByte()
        while (o < n) {
            while (bits < codeSize) {
                if (i >= data.size) return out
                acc = acc or ((data[i++].toInt() and 0xff) shl bits)
                bits += 8
            }
            val code = acc and ((1 shl codeSize) - 1)
            acc = acc ushr codeSize
            bits -= codeSize
            if (code == clear) {
                codeSize = minCode + 1
                next = clear + 2
                old = -1
                continue
            }
            if (code == end) break
            if (old == -1) {
                out[o++] = suffix[code]
                old = code
                first = code
                continue
            }
            var c = code
            var sp = 0
            if (c >= next) {
                stack[sp++] = first.toByte()
                c = old
            }
            while (c >= clear) {
                stack[sp++] = suffix[c]
                c = prefix[c]
            }
            first = suffix[c].toInt() and 0xff
            stack[sp++] = first.toByte()
            if (next < 4096) {
                prefix[next] = old
                suffix[next] = first.toByte()
                next++
                if (next == (1 shl codeSize) && codeSize < 12) codeSize++
            }
            old = code
            while (sp > 0 && o < n) out[o++] = stack[--sp]
        }
        return out
    }

    // ---------------------------------------------------------------------------------------- APNG

    /** An APNG's full frames (blend and dispose applied) and delays (ms); a plain PNG is one frame. */
    fun apng(b: ByteArray): Pair<List<Bitmap>, List<Int>> {
        val sig = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
        if (b.size < 8 || !b.copyOfRange(0, 8).contentEquals(sig)) throw PackError("frames", "not a PNG")
        class Chunk(val type: String, val data: ByteArray)
        val chunks = ArrayList<Chunk>()
        var p = 8
        while (p + 8 <= b.size) {
            val len = ((b[p].toInt() and 0xff) shl 24) or ((b[p + 1].toInt() and 0xff) shl 16) or ((b[p + 2].toInt() and 0xff) shl 8) or (b[p + 3].toInt() and 0xff)
            val type = String(b, p + 4, 4, Charsets.ISO_8859_1)
            if (len < 0 || p + 12 + len > b.size) break
            chunks += Chunk(type, b.copyOfRange(p + 8, p + 8 + len))
            p += 12 + len
            if (type == "IEND") break
        }
        val ihdr = chunks.firstOrNull { it.type == "IHDR" } ?: throw PackError("frames", "PNG without IHDR")
        fun be32(d: ByteArray, o: Int) = ((d[o].toInt() and 0xff) shl 24) or ((d[o + 1].toInt() and 0xff) shl 16) or ((d[o + 2].toInt() and 0xff) shl 8) or (d[o + 3].toInt() and 0xff)
        fun be16(d: ByteArray, o: Int) = ((d[o].toInt() and 0xff) shl 8) or (d[o + 1].toInt() and 0xff)
        val w = be32(ihdr.data, 0)
        val h = be32(ihdr.data, 4)
        if (w <= 0 || h <= 0 || w > MAX_SIDE || h > MAX_SIDE) throw PackError("frames", "PNG size ${w}×$h")
        if (chunks.none { it.type == "acTL" }) {
            return listOf(decode(b, "png")) to listOf(100)
        }
        val head = chunks.filter { it.type in setOf("PLTE", "tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "sBIT") }
        val canvas = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(canvas)
        val clear = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
        val src = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
        val frames = ArrayList<Bitmap>()
        val delays = ArrayList<Int>()
        var i = 0
        while (i < chunks.size) {
            val c = chunks[i]
            if (c.type != "fcTL") { i++; continue }
            val d = c.data
            val fw = be32(d, 4); val fh = be32(d, 8); val fx = be32(d, 12); val fy = be32(d, 16)
            val num = be16(d, 20); val den = be16(d, 22).let { if (it == 0) 100 else it }
            val dispose = d[24].toInt(); val blend = d[25].toInt()
            val data = ByteArrayOutputStream()
            var j = i + 1
            while (j < chunks.size && chunks[j].type != "fcTL" && chunks[j].type != "IEND") {
                when (chunks[j].type) {
                    "IDAT" -> data.write(chunks[j].data)
                    "fdAT" -> data.write(chunks[j].data, 4, chunks[j].data.size - 4)
                }
                j++
            }
            val png = ByteArrayOutputStream()
            png.write(sig)
            val hd = ihdr.data.copyOf()
            for (k in 0..3) { hd[k] = (fw ushr (24 - 8 * k)).toByte(); hd[4 + k] = (fh ushr (24 - 8 * k)).toByte() }
            chunk(png, "IHDR", hd)
            head.forEach { chunk(png, it.type, it.data) }
            chunk(png, "IDAT", data.toByteArray())
            chunk(png, "IEND", ByteArray(0))
            val bytes = png.toByteArray()
            val part = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw PackError("frames", "an APNG frame could not be decoded")
            val before = if (dispose == 2) canvas.copy(Bitmap.Config.ARGB_8888, true) else null
            val r = Rect(fx, fy, fx + fw, fy + fh)
            cv.drawBitmap(part, null, r, if (blend == 0) src else null)
            frames += canvas.copy(Bitmap.Config.ARGB_8888, false)
            delays += max(16, num * 1000 / den)
            when (dispose) {
                1 -> cv.drawRect(r, clear)
                2 -> before?.let { cv.drawBitmap(it, 0f, 0f, src) }
            }
            part.recycle()
            before?.recycle()
            if (frames.size > MAX_FRAMES) throw PackError("frames", "APNG has over $MAX_FRAMES frames")
            i = j
        }
        if (frames.isEmpty()) throw PackError("frames", "the APNG has no frames")
        return frames to delays
    }

    private fun chunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val t = type.toByteArray(Charsets.ISO_8859_1)
        val len = data.size
        out.write(byteArrayOf((len ushr 24).toByte(), (len ushr 16).toByte(), (len ushr 8).toByte(), len.toByte()))
        out.write(t)
        out.write(data)
        val crc = CRC32()
        crc.update(t)
        crc.update(data)
        val v = crc.value
        out.write(byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte()))
    }
}

/**
 * Builds a schema-1 pack folder from frame specs (pet_create / pet_update): one sheet per animation (identical frames
 * stored once), boxes bottom-aligned and centred on one canvas, anchor and contentBox measured from the idle picture.
 * States, reactions, moves and the roam animation are bound by name when the model didn't say (an animation called
 * "thinking" is the thinking state's, "tapLeft" the left-tap reaction's, "dance" the dance move's...).
 */
internal object PackBuilder {
    private val ROAM_NAMES = listOf("roam", "walk", "run", "swim", "fly", "hop")

    class Built(val json: JSONObject, val dir: File, val notes: List<String>)

    suspend fun build(context: Context, args: JSONObject, base: JSONObject?, baseDir: File?, work: File): Built {
        work.deleteRecursively()
        work.mkdirs()
        val notes = ArrayList<String>()
        val json = JSONObject((base ?: JSONObject()).toString())
        json.put("schema", 1)
        args.optString("id").takeIf { it.isNotBlank() }?.let { json.put("id", it) }
        if (json.optString("id").isBlank()) json.put("id", args.optString("name", "my-pet").ifBlank { "my-pet" })
        for (k in listOf("name", "author", "license", "source", "description")) args.optString(k).takeIf { it.isNotBlank() }?.let { json.put(k, it.trim()) }
        if (!json.has("name")) json.put("name", json.optString("id"))
        if (args.has("pixel_art")) json.put("pixelArt", args.optBoolean("pixel_art"))

        val anims = json.optJSONObject("animations") ?: JSONObject()
        // keep the base's sheets for animations not given again
        if (baseDir != null) for (k in anims.keys()) {
            val sheet = anims.optJSONObject(k)?.optString("sheet") ?: continue
            File(baseDir, sheet).takeIf { it.isFile }?.copyTo(File(work, sheet), overwrite = true)
        }
        args.optJSONArray("remove")?.let { r -> for (i in 0 until r.length()) anims.remove(r.optString(i)) }

        val given = args.optJSONObject("animations") ?: JSONObject()
        class Made(val name: String, val frames: Frames, val loop: Boolean)
        val made = ArrayList<Made>()
        for (name in given.keys()) {
            if (!Regex("^[A-Za-z0-9_-]{1,40}$").matches(name)) throw PackError("frames", "animation names are letters, digits, - and _ (got \"$name\")")
            val spec = given.optJSONObject(name) ?: throw PackError("frames", "animations.$name must be an object")
            made += Made(name, PackFrames.of(context, name, spec, args), spec.optBoolean("loop", !name.startsWith("react") && name !in listOf("waking", "tapLeft", "tapRight", "tickle")))
        }
        if (anims.length() == 0 && made.isEmpty()) throw PackError("frames", "a pack needs at least an idle animation")

        // one canvas for everything (art px): as big as the biggest frame, frames bottom-aligned and centred
        var cw = json.optJSONObject("canvas")?.optDouble("w", 0.0)?.toFloat() ?: 0f
        var ch = json.optJSONObject("canvas")?.optDouble("h", 0.0)?.toFloat() ?: 0f
        for (mm in made) {
            val f = mm.frames
            cw = max(cw, f.bitmaps.maxOf { it.width }.toFloat() / f.scale)
            ch = max(ch, f.bitmaps.maxOf { it.height }.toFloat() / f.scale)
        }
        args.optJSONObject("canvas")?.let { c -> cw = c.optDouble("w", cw.toDouble()).toFloat(); ch = c.optDouble("h", ch.toDouble()).toFloat() }
        json.put("canvas", JSONObject().put("w", num(cw)).put("h", num(ch)))
        var maxScale = json.optInt("scale", 1)
        for (mm in made) {
            val f = mm.frames
            val fw = f.bitmaps.maxOf { it.width }
            val fh = f.bitmaps.maxOf { it.height }
            maxScale = max(maxScale, f.scale)
            // identical frames stored once
            val cells = ArrayList<Bitmap>()
            val keys = HashMap<String, Int>()
            val order = f.bitmaps.map { b ->
                val px = IntArray(b.width * b.height)
                b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
                val key = "${b.width}x${b.height}:" + px.contentHashCode() + ":" + px.sum()
                keys.getOrPut(key) { cells += b; cells.size - 1 }
            }
            val cols = max(1, min(cells.size, PackLimits.SHEET_SIDE / fw))
            val rows = (cells.size + cols - 1) / cols
            if (rows * fh > PackLimits.SHEET_SIDE) throw PackError("frames", "${mm.name}: too many or too big frames for one 4096 px sheet")
            val sheet = Bitmap.createBitmap(cols * fw, rows * fh, Bitmap.Config.ARGB_8888)
            val cv = Canvas(sheet)
            cells.forEachIndexed { i, b -> cv.drawBitmap(b, ((i % cols) * fw + (fw - b.width) / 2).toFloat(), ((i / cols) * fh + (fh - b.height)).toFloat(), null) }
            val sheetName = "${mm.name}.png"
            withContext(Dispatchers.IO) { File(work, sheetName).outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            sheet.recycle()
            val bw = fw.toFloat() / f.scale
            val bh = fh.toFloat() / f.scale
            anims.put(mm.name, JSONObject().apply {
                put("sheet", sheetName); put("frameW", fw); put("frameH", fh); put("cols", cols)
                put("box", PBox((cw - bw) / 2f, ch - bh, bw, bh).toJson())
                put("loop", mm.loop)
                put("frames", JSONArray().apply { order.forEachIndexed { i, c -> put(JSONObject().put("i", c).put("ms", f.ms.getOrElse(i) { 125 })) } })
            })
        }
        json.put("animations", anims)
        if (!json.has("pixelArt")) json.put("pixelArt", made.all { it.frames.scale == 1 && it.frames.bitmaps.first().width <= 128 })
        json.put("scale", maxScale)

        // states / reactions / moves: as given, else bound by animation name
        val names = anims.keys().asSequence().toList()
        // given keys change, the rest stay (pet_update gives only what changes)
        val states = merged(json.optJSONObject("states"), args.optJSONObject("states"))
        if (!states.has("idle")) states.put("idle", JSONArray().put(if ("idle" in names) "idle" else names.first()))
        for (s in PackStates.ALL) if (!states.has(s) && s in names) states.put(s, JSONArray().put(s))
        json.put("states", states)
        val reactions = merged(json.optJSONObject("reactions"), args.optJSONObject("reactions"))
        for (r in PackStates.REACTIONS) if (!reactions.has(r) && r in names) reactions.put(r, r)
        json.put("reactions", reactions)
        args.optJSONObject("roam")?.let { json.put("roam", it) } ?: run {
            if (!json.has("roam")) ROAM_NAMES.firstOrNull { it in names }?.let { json.put("roam", JSONObject().put("anim", it).put("faces", "right")) }
        }
        for (k in listOf("tiers", "timings", "idlePool", "bonus", "hitBoxes", "sleep")) args.optJSONObject(k)?.let { json.put(k, it) }

        val ext = json.optJSONObject("antigem") ?: JSONObject()
        args.optJSONObject("antigem")?.let { a ->
            for (k in a.keys()) {
                val v = a.get(k)
                val old = ext.opt(k)
                // objects (lines, moves, events, motion, special) merge one level: a new "wake" line keeps "done"
                if (v is JSONObject && old is JSONObject) for (kk in v.keys()) old.put(kk, v.get(kk)) else ext.put(k, v)
            }
        }
        ext.put("version", 1)
        val moves = ext.optJSONObject("moves") ?: JSONObject()
        for (mv in PackStates.MOVES) if (!moves.has(mv) && mv in names) moves.put(mv, mv)
        if (moves.length() > 0) ext.put("moves", moves)
        json.put("antigem", ext)

        // anchor and contentBox from the idle picture (unless given)
        val idleName = states.optJSONArray("idle")?.optString(0) ?: names.first()
        val idleMade = made.firstOrNull { it.name == idleName }
        if (idleMade != null && (args.has("animations") && (!json.has("contentBox") || args.optBoolean("measure", true)))) {
            val b = idleMade.frames.bitmaps.first()
            val s = idleMade.frames.scale.toFloat()
            val box = anims.getJSONObject(idleName).getJSONObject("box")
            val ox = box.getDouble("x").toFloat() + (b.width.let { (idleMade.frames.bitmaps.maxOf { x -> x.width } - it) / 2f } / s)
            val oy = box.getDouble("y").toFloat() + ((idleMade.frames.bitmaps.maxOf { x -> x.height } - b.height) / s)
            val r = opaque(b)
            if (r != null) {
                val cb = PBox(ox + r.left / s, oy + r.top / s, r.width() / s, r.height() / s)
                if (!args.has("contentBox")) json.put("contentBox", cb.toJson())
                if (!args.has("anchor")) json.put("anchor", JSONObject().put("x", num(cb.x + cb.w / 2f)).put("baseline", num(cb.bottom)))
            }
        }
        args.optJSONObject("contentBox")?.let { json.put("contentBox", it) }
        args.optJSONObject("anchor")?.let { json.put("anchor", it) }
        if (!json.has("contentBox")) json.put("contentBox", PBox(0f, 0f, cw, ch).toJson())
        if (!json.has("anchor")) json.put("anchor", JSONObject().put("x", num(cw / 2f)).put("baseline", num(ch)))
        made.forEach { m -> m.frames.bitmaps.forEach { if (!it.isRecycled) it.recycle() } }
        return Built(json, work, notes)
    }

    /** [base] with [changes] on top (a key set to null removes it). */
    private fun merged(base: JSONObject?, changes: JSONObject?): JSONObject {
        val out = JSONObject((base ?: JSONObject()).toString())
        changes?.let { c -> for (k in c.keys()) if (c.isNull(k)) out.remove(k) else out.put(k, c.get(k)) }
        return out
    }

    private fun opaque(b: Bitmap): Rect? {
        val w = b.width
        val h = b.height
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        var l = w; var t = h; var r = -1; var bt = -1
        for (y in 0 until h) for (x in 0 until w) if (px[y * w + x] ushr 24 != 0) {
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; bt = y
        }
        return if (r < 0) null else Rect(l, t, r + 1, bt + 1)
    }
}
