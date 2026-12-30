package app.oriel.playback.lab

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/** Bytes made up as they're read: [parts] are either literal or a run of zeros. */
class Blob(private val parts: List<Any>) {
    val size: Long = parts.sumOf { if (it is ByteArray) it.size.toLong() else it as Long }

    fun read(position: Long, into: ByteArray, length: Int): Int {
        var at = 0L
        var done = 0
        for (part in parts) {
            val n = if (part is ByteArray) part.size.toLong() else part as Long
            val from = maxOf(position + done, at)
            val to = minOf(position + length, at + n)
            if (from < to) {
                val count = (to - from).toInt()
                if (part is ByteArray) part.copyInto(into, done, (from - at).toInt(), (from - at).toInt() + count) else into.fill(0, done, done + count)
                done += count
            }
            at += n
            if (done == length) break
        }
        return done
    }
}

/**
 * A video that never existed: fragmented MP4 whose samples are zeros, labelled VP9 so nothing parses them.
 * Robolectric's stand-in decoders pass samples through, so the player buffers, adapts and plays it as it
 * would a real one. One [Rung] per height, each in [SEGMENT_MS] segments of the same size.
 */
object InventedMedia {
    const val SEGMENT_MS = 5_000L
    private const val TIMESCALE = 1_000
    private const val FRAME_MS = 40
    private const val FRAMES = (SEGMENT_MS / FRAME_MS).toInt()

    class Rung(val height: Int, val bitrate: Int, val peak: Int = 0) {
        val width = (height * 8 + 4) / 9 * 2
        val segmentBytes = bitrate / 8 * SEGMENT_MS / 1000
    }

    /** About what YouTube's H.264 ladder asks for. */
    val LADDER = listOf(Rung(144, 110_000), Rung(240, 250_000), Rung(360, 550_000), Rung(480, 1_100_000), Rung(720, 2_400_000), Rung(1080, 4_500_000))

    fun master(): String = buildString {
        append("#EXTM3U\n#EXT-X-INDEPENDENT-SEGMENTS\n")
        for (r in LADDER) {
            append("#EXT-X-STREAM-INF:BANDWIDTH=${r.bitrate * 12 / 10},AVERAGE-BANDWIDTH=${r.bitrate},RESOLUTION=${r.width}x${r.height},CODECS=\"vp09.00.40.08\",FRAME-RATE=25\n")
            append("v/${r.height}/index.m3u8\n")
        }
    }

    fun playlist(segments: Int): String = buildString {
        append("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:5\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-MAP:URI=\"init.mp4\"\n")
        repeat(segments) { append("#EXTINF:5.0,\n$it.m4s\n") }
        append("#EXT-X-ENDLIST\n")
    }

    fun init(rung: Rung): ByteArray = ftyp() + moov(video(rung), "vide", rung.width, rung.height)

    fun segment(rung: Rung, index: Int): Blob {
        val head = fragment(index, FRAMES, FRAME_MS, rung.segmentBytes, keyframes = true)
        return Blob(listOf(head, rung.segmentBytes - head.size))
    }

    /** The whole of [rung] as one file with an index, as googlevideo serves a fixed quality. */
    fun file(rung: Rung, segments: Int): Blob {
        val head = init(rung)
        val index = sidx(segments, rung.segmentBytes)
        val parts = ArrayList<Any>(segments * 2 + 1)
        parts += head + index
        repeat(segments) { i ->
            val fragment = fragment(i, FRAMES, FRAME_MS, rung.segmentBytes, keyframes = true)
            parts += fragment
            parts += rung.segmentBytes - fragment.size
        }
        return Blob(parts)
    }

    /** Sound for the fixed-quality path's second stream: AAC by its label, zeros inside. */
    fun audioFile(segments: Int): Blob {
        val bytes = 128_000 / 8 * SEGMENT_MS / 1000
        val head = ftyp() + moov(audio(), "soun", 0, 0) + sidx(segments, bytes)
        val parts = ArrayList<Any>(segments * 2 + 1)
        parts += head
        repeat(segments) { i ->
            val fragment = fragment(i, 125, 40, bytes, keyframes = false)
            parts += fragment
            parts += bytes - fragment.size
        }
        return Blob(parts)
    }

    private fun bytes(write: DataOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().also { DataOutputStream(it).write() }.toByteArray()

    private fun box(type: String, vararg content: ByteArray): ByteArray = bytes {
        writeInt(8 + content.sumOf { it.size })
        writeBytes(type)
        content.forEach { write(it) }
    }

    private fun ftyp() = box("ftyp", bytes { writeBytes("iso5"); writeInt(0); writeBytes("iso5iso6mp41") })

    private val matrix = bytes { for (v in intArrayOf(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000)) writeInt(v) }

    private fun moov(entry: ByteArray, handler: String, width: Int, height: Int): ByteArray {
        val mvhd = box(
            "mvhd",
            bytes {
                writeInt(0); writeInt(0); writeInt(0); writeInt(TIMESCALE); writeInt(0); writeInt(0x10000); writeShort(0x100)
                write(ByteArray(10)); write(matrix); write(ByteArray(24)); writeInt(2)
            },
        )
        val tkhd = box(
            "tkhd",
            bytes {
                writeInt(7); writeInt(0); writeInt(0); writeInt(1); writeInt(0); writeInt(0); write(ByteArray(8)); writeShort(0); writeShort(0)
                writeShort(if (handler == "soun") 0x100 else 0); writeShort(0); write(matrix); writeInt(width shl 16); writeInt(height shl 16)
            },
        )
        val mdhd = box("mdhd", bytes { writeInt(0); writeInt(0); writeInt(0); writeInt(TIMESCALE); writeInt(0); writeShort(0x55C4); writeShort(0) })
        val hdlr = box("hdlr", bytes { writeInt(0); writeInt(0); writeBytes(handler); write(ByteArray(12)); writeByte(0) })
        val header = if (handler == "soun") box("smhd", ByteArray(8)) else box("vmhd", bytes { writeInt(1); write(ByteArray(8)) })
        val dinf = box("dinf", box("dref", bytes { writeInt(0); writeInt(1) }, box("url ", bytes { writeInt(1) })))
        val stbl = box(
            "stbl",
            box("stsd", bytes { writeInt(0); writeInt(1) }, entry),
            box("stts", ByteArray(8)), box("stsc", ByteArray(8)), box("stsz", ByteArray(12)), box("stco", ByteArray(8)),
        )
        val trak = box("trak", tkhd, box("mdia", mdhd, hdlr, box("minf", header, dinf, stbl)))
        val mvex = box("mvex", box("trex", bytes { writeInt(0); writeInt(1); writeInt(1); writeInt(0); writeInt(0); writeInt(0) }))
        return box("moov", mvhd, trak, mvex)
    }

    private fun video(rung: Rung) = box(
        "vp09",
        bytes {
            write(ByteArray(6)); writeShort(1); write(ByteArray(16)); writeShort(rung.width); writeShort(rung.height)
            writeInt(0x480000); writeInt(0x480000); writeInt(0); writeShort(1); write(ByteArray(32)); writeShort(0x18); writeShort(0xFFFF)
        },
        if (rung.peak > 0) box("btrt", bytes { writeInt(0); writeInt(rung.peak); writeInt(rung.bitrate) }) else ByteArray(0),
        box("vpcC", bytes { writeInt(1 shl 24); writeByte(0); writeByte(40); writeByte(0x82); writeByte(1); writeByte(1); writeByte(1); writeShort(0) }),
    )

    private fun audio() = box(
        "mp4a",
        bytes { write(ByteArray(6)); writeShort(1); write(ByteArray(8)); writeShort(2); writeShort(16); writeInt(0); writeInt(44_100 shl 16) },
        box(
            "esds",
            bytes {
                writeInt(0)
                writeByte(3); writeByte(25); writeShort(1); writeByte(0)
                writeByte(4); writeByte(17); writeByte(0x40); writeByte(0x15); write(ByteArray(3)); writeInt(128_000); writeInt(128_000)
                writeByte(5); writeByte(2); writeByte(0x12); writeByte(0x10)
                writeByte(6); writeByte(1); writeByte(2)
            },
        ),
    )

    private fun sidx(segments: Int, segmentBytes: Long) = box(
        "sidx",
        bytes {
            writeInt(0); writeInt(1); writeInt(TIMESCALE); writeInt(0); writeInt(0); writeShort(0); writeShort(segments)
            repeat(segments) { writeInt(segmentBytes.toInt()); writeInt(SEGMENT_MS.toInt()); writeInt(0x90000000.toInt()) }
        },
    )

    /** One segment's `moof` and the head of its `mdat`; the samples after it are zeros. */
    private fun fragment(index: Int, frames: Int, frameMs: Int, total: Long, keyframes: Boolean): ByteArray {
        val moofSize = 8 + 16 + 8 + 16 + 20 + (20 + frames * 12)
        val payload = total - moofSize - 8
        val each = (payload / frames).toInt()
        val traf = box(
            "traf",
            box("tfhd", bytes { writeInt(0x020000); writeInt(1) }),
            box("tfdt", bytes { writeInt(1 shl 24); writeLong(index * SEGMENT_MS) }),
            box(
                "trun",
                bytes {
                    writeInt(0x000701); writeInt(frames); writeInt(moofSize + 8)
                    repeat(frames) { i ->
                        writeInt(frameMs)
                        writeInt(if (i == frames - 1) (payload - each.toLong() * (frames - 1)).toInt() else each)
                        writeInt(if (!keyframes || i == 0) 0x02000000 else 0x01010000)
                    }
                },
            ),
        )
        val moof = box("moof", box("mfhd", bytes { writeInt(0); writeInt(index + 1) }), traf)
        check(moof.size == moofSize) { "moof ${moof.size} != $moofSize" }
        return moof + bytes { writeInt((payload + 8).toInt()); writeBytes("mdat") }
    }
}
