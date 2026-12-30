package io.github.ravindren_sm.cindercast.data

import io.github.ravindren_sm.cindercast.provider.EpgProgramme
import io.github.ravindren_sm.cindercast.provider.LiveChannel
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPOutputStream

data class XmltvImportSummary(
    val matchedChannels: Int,
    val unmatchedChannels: Int,
    val programmes: Int,
)

/**
 * Standard XMLTV (`.xml` / `.xml.gz`) streaming exporter and XXE-safe importer for live TV guides.
 */
object XmltvCodec {
    const val FILE_EXTENSION_GZ = ".xml.gz"
    const val MAX_PROGRAMMES_PER_CHANNEL = 120
    const val MAX_DECOMPRESSED_BYTES = 256L * 1024 * 1024
    private const val RECENT_LOOKBACK_SEC = 6L * 3600L

    private val TIME_REGEX = Regex("""^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})?(?:\s*([Zz]|UTC|[+-]\d{4}))?$""")

    /** True when [file] starts with `<` after optional GZIP decompression, UTF-8 BOM, and whitespace. */
    fun looksLikeXml(file: File): Boolean {
        if (!file.isFile || file.length() == 0L) return false
        return try {
            CatalogSnapshotCodec.openBoundedStream(file, 4096L).use { input ->
                val buf = ByteArray(512)
                val n = input.read(buf)
                if (n <= 0) return false
                var idx = 0
                if (n >= 3 && buf[0] == 0xEF.toByte() && buf[1] == 0xBB.toByte() && buf[2] == 0xBF.toByte()) {
                    idx = 3
                }
                while (idx < n && buf[idx].toInt().toChar().isWhitespace()) idx++
                idx < n && buf[idx] == '<'.code.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    /** Writes cached TV guides to [targetFile] in standard XMLTV format. Returns the programme count written. */
    fun exportToFile(
        targetFile: File,
        guides: List<GuideLoader.CachedGuide>,
        gzip: Boolean = true,
    ): Int {
        targetFile.parentFile?.mkdirs()
        val tmp = File(targetFile.parentFile, "${targetFile.name}.tmp")
        var programmeCount = 0
        val fmt = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        try {
            val rawOut: OutputStream = BufferedOutputStream(FileOutputStream(tmp), 32 * 1024)
            val stream: OutputStream = if (gzip) GZIPOutputStream(rawOut) else rawOut
            stream.use { outStream ->
                BufferedWriter(OutputStreamWriter(outStream, Charsets.UTF_8), 32 * 1024).use { out ->
                    out.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                    out.write("<tv generator-info-name=\"Cindercast\">\n")
                    for (cg in guides) {
                        val idAttr = escapeXml(cg.channel.id)
                        out.write("  <channel id=\"$idAttr\">\n")
                        out.write("    <display-name>${escapeXml(cg.channel.name)}</display-name>\n")
                        if (cg.channel.number.isNotBlank()) {
                            out.write("    <display-name>${escapeXml(cg.channel.number)}</display-name>\n")
                        }
                        out.write("  </channel>\n")
                    }
                    for (cg in guides) {
                        val idAttr = escapeXml(cg.channel.id)
                        for (p in cg.programmes.sortedBy { it.startSec }.take(MAX_PROGRAMMES_PER_CHANNEL)) {
                            if (p.stopSec <= p.startSec) continue
                            val startStr = fmt.format(Date(p.startSec * 1000L))
                            val stopStr = fmt.format(Date(p.stopSec * 1000L))
                            out.write("  <programme start=\"$startStr\" stop=\"$stopStr\" channel=\"$idAttr\">\n")
                            out.write("    <title>${escapeXml(p.name)}</title>\n")
                            p.description?.takeIf { it.isNotBlank() }?.let {
                                out.write("    <desc>${escapeXml(it)}</desc>\n")
                            }
                            p.category?.takeIf { it.isNotBlank() }?.let {
                                out.write("    <category>${escapeXml(it)}</category>\n")
                            }
                            out.write("  </programme>\n")
                            programmeCount++
                        }
                    }
                    out.write("</tv>\n")
                    out.flush()
                }
            }
            if (!tmp.renameTo(targetFile)) {
                if (targetFile.exists()) targetFile.delete()
                if (!tmp.renameTo(targetFile)) {
                    tmp.delete()
                    throw IOException("Could not finalize XMLTV export file.")
                }
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        return programmeCount
    }

    /**
     * Parses an XMLTV `.xml` or `.xml.gz` file safely (no DOCTYPE/entity expansion) and matches channels
     * against [knownChannels] by exact id first, then folded display name.
     */
    fun importFromFile(
        sourceFile: File,
        knownChannels: List<LiveChannel>,
        nowSec: Long = System.currentTimeMillis() / 1000L,
        maxDecompressedBytes: Long = MAX_DECOMPRESSED_BYTES,
    ): Result<Pair<List<Pair<LiveChannel, List<EpgProgramme>>>, XmltvImportSummary>> {
        if (!sourceFile.isFile || sourceFile.length() == 0L) {
            return Result.failure(IllegalArgumentException("XMLTV file is empty or missing."))
        }
        val byExactId = knownChannels.associateBy { it.id }
        val byFoldedName = HashMap<String, LiveChannel>()
        for (ch in knownChannels) {
            val folded = SearchRanking.foldForMatch(ch.name)
            if (folded.isNotEmpty()) byFoldedName.putIfAbsent(folded, ch)
        }

        val displayNamesByXmlId = LinkedHashMap<String, MutableList<String>>()
        val progsByChannelId = LinkedHashMap<String, MutableList<EpgProgramme>>()
        val unmatchedXmlIds = HashSet<String>()
        val matchedChannelMap = LinkedHashMap<String, LiveChannel>()

        fun resolveChannel(xmlId: String): LiveChannel? {
            byExactId[xmlId]?.let { return it }
            val names = displayNamesByXmlId[xmlId].orEmpty()
            for (n in names) {
                val folded = SearchRanking.foldForMatch(n)
                if (folded.isNotEmpty()) {
                    byFoldedName[folded]?.let { return it }
                }
            }
            val foldedId = SearchRanking.foldForMatch(xmlId)
            if (foldedId.isNotEmpty()) {
                byFoldedName[foldedId]?.let { return it }
            }
            return null
        }

        return try {
            CatalogSnapshotCodec.openBoundedStream(sourceFile, maxDecompressedBytes).use { input ->
                val factory = XmlPullParserFactory.newInstance().apply {
                    isNamespaceAware = false
                    runCatching { setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
                    runCatching { setFeature(XmlPullParser.FEATURE_VALIDATION, false) }
                }
                val parser = factory.newPullParser()
                parser.setInput(input, "UTF-8")

                var currentChannelId: String? = null
                var currentProgChannelId: String? = null
                var currentProgStart: Long? = null
                var currentProgStop: Long? = null
                var currentTitle: String? = null
                var currentDesc: String? = null
                var currentCategory: String? = null
                var activeTag: String? = null
                val textBuf = StringBuilder()

                var event = parser.eventType
                var seenTvRoot = false
                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> {
                            val name = parser.name?.lowercase(Locale.US)
                            textBuf.setLength(0)
                            when (name) {
                                "tv" -> seenTvRoot = true
                                "channel" -> {
                                    currentChannelId = parser.getAttributeValue(null, "id")?.trim()?.takeIf { it.isNotEmpty() }
                                }
                                "display-name" -> if (currentChannelId != null) activeTag = "display-name"
                                "programme" -> {
                                    currentProgChannelId = parser.getAttributeValue(null, "channel")?.trim()?.takeIf { it.isNotEmpty() }
                                    currentProgStart = parser.getAttributeValue(null, "start")?.let(::parseXmltvTime)
                                    currentProgStop = parser.getAttributeValue(null, "stop")?.let(::parseXmltvTime)
                                    currentTitle = null
                                    currentDesc = null
                                    currentCategory = null
                                }
                                "title", "desc", "category" -> if (currentProgChannelId != null) activeTag = name
                            }
                        }
                        XmlPullParser.TEXT -> {
                            if (activeTag != null) textBuf.append(parser.text.orEmpty())
                        }
                        XmlPullParser.END_TAG -> {
                            val name = parser.name?.lowercase(Locale.US)
                            val value = textBuf.toString().trim()
                            when (name) {
                                "display-name" -> {
                                    val cid = currentChannelId
                                    if (cid != null && value.isNotEmpty()) {
                                        displayNamesByXmlId.getOrPut(cid) { ArrayList() }.add(value)
                                    }
                                    activeTag = null
                                }
                                "channel" -> currentChannelId = null
                                "title" -> {
                                    if (currentTitle == null && value.isNotEmpty()) currentTitle = value
                                    activeTag = null
                                }
                                "desc" -> {
                                    if (currentDesc == null && value.isNotEmpty()) currentDesc = value
                                    activeTag = null
                                }
                                "category" -> {
                                    if (currentCategory == null && value.isNotEmpty()) currentCategory = value
                                    activeTag = null
                                }
                                "programme" -> {
                                    val xmlChId = currentProgChannelId
                                    val start = currentProgStart
                                    val stop = currentProgStop
                                    val title = currentTitle
                                    if (xmlChId != null && start != null && stop != null && title != null &&
                                        stop > start && stop > nowSec - RECENT_LOOKBACK_SEC
                                    ) {
                                        val ch = matchedChannelMap[xmlChId] ?: resolveChannel(xmlChId)?.also {
                                            matchedChannelMap[xmlChId] = it
                                        }
                                        if (ch != null) {
                                            val list = progsByChannelId.getOrPut(ch.id) { ArrayList() }
                                            if (list.size < MAX_PROGRAMMES_PER_CHANNEL) {
                                                list += EpgProgramme(
                                                    name = title,
                                                    description = currentDesc,
                                                    category = currentCategory,
                                                    startSec = start,
                                                    stopSec = stop,
                                                )
                                            }
                                        } else {
                                            unmatchedXmlIds += xmlChId
                                        }
                                    }
                                    currentProgChannelId = null
                                    currentProgStart = null
                                    currentProgStop = null
                                    currentTitle = null
                                    currentDesc = null
                                    currentCategory = null
                                }
                            }
                            textBuf.setLength(0)
                        }
                    }
                    event = parser.next()
                }
                if (!seenTvRoot) {
                    return Result.failure(IllegalArgumentException("Not a valid XMLTV guide file."))
                }
            }
            val channelById = matchedChannelMap.values.associateBy { it.id }
            val entries = progsByChannelId.mapNotNull { (chId, progs) ->
                val ch = channelById[chId] ?: return@mapNotNull null
                val sorted = progs.sortedBy { it.startSec }
                if (sorted.isEmpty()) null else ch to sorted
            }
            val totalProgs = entries.sumOf { it.second.size }
            Result.success(
                entries to XmltvImportSummary(
                    matchedChannels = entries.size,
                    unmatchedChannels = unmatchedXmlIds.size,
                    programmes = totalProgs,
                ),
            )
        } catch (e: IOException) {
            Result.failure(e)
        } catch (_: Exception) {
            Result.failure(IllegalArgumentException("Could not parse XMLTV guide file."))
        }
    }

    /** Parses XMLTV timestamps (`YYYYMMDDHHmmss [+/-HHMM|Z|UTC]` or `YYYYMMDDHHmm`) into UTC epoch seconds. */
    fun parseXmltvTime(raw: String): Long? {
        val trimmed = raw.trim()
        val m = TIME_REGEX.matchEntire(trimmed) ?: return null
        val year = m.groupValues[1].toIntOrNull() ?: return null
        val month = (m.groupValues[2].toIntOrNull() ?: return null) - 1
        val day = m.groupValues[3].toIntOrNull() ?: return null
        val hour = m.groupValues[4].toIntOrNull() ?: return null
        val minute = m.groupValues[5].toIntOrNull() ?: return null
        val second = m.groupValues[6].toIntOrNull() ?: 0
        if (month !in 0..11 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null

        val offsetToken = m.groupValues[7].trim()
        val tzOffsetMinutes = when {
            offsetToken.isEmpty() || offsetToken.equals("Z", true) || offsetToken.equals("UTC", true) -> 0
            offsetToken.length == 5 -> {
                val sign = if (offsetToken[0] == '-') -1 else 1
                val oh = offsetToken.substring(1, 3).toIntOrNull() ?: return null
                val om = offsetToken.substring(3, 5).toIntOrNull() ?: return null
                if (oh > 18 || om > 59) return null
                sign * (oh * 60 + om)
            }
            else -> return null
        }

        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
            clear()
            isLenient = false
            set(year, month, day, hour, minute, second)
        }
        return try {
            (cal.timeInMillis / 1000L) - (tzOffsetMinutes * 60L)
        } catch (_: Exception) {
            null
        }
    }

    private fun escapeXml(input: String): String = buildString(input.length) {
        for (ch in input) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                '\t', '\n', '\r' -> append(ch)
                else -> if (ch.code >= 0x20 && ch.code != 0xFFFE && ch.code != 0xFFFF) append(ch)
            }
        }
    }
}
