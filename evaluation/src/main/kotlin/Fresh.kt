import dev.lifecache.engine.*
import java.io.File

/** Reads student-written days. Line: HH:MM or HH:MM-HH:MM | type | who (chat only) | text | group */
fun freshScenarios(dir: File = File("evaluation/fresh")): List<Scenario> =
    dir.listFiles().orEmpty().filter { it.extension == "txt" && it.name != "TEMPLATE.txt" }.sorted().map { f ->
        val rows = f.readLines().mapIndexed { i, l -> i + 1 to l.trim() }.filter { (_, l) -> l.isNotEmpty() && !l.startsWith("#") }.map { (no, l) ->
            val c = l.split("|").map { it.trim() }
            require(c.size == 5) { "${f.name} line $no needs 5 columns separated by |" }
            val mod = runCatching { Modality.valueOf(c[1].uppercase()) }.getOrNull()
            require(mod != null && mod != Modality.GPS) { "${f.name} line $no: type must be photo, screenshot, calendar, chat, document, app or voice" }
            val times = c[0].split("-").map { t ->
                val (h, m) = Regex("(\\d{1,2}):(\\d{2})").matchEntire(t.trim())?.destructured ?: error("${f.name} line $no: bad time $t")
                tm(h.toInt(), m.toInt())
            }
            val id = "r$no"
            val src = when (mod) { Modality.CHAT -> "chat:${c[2]}"; Modality.CALENDAR -> "calendar"; Modality.DOCUMENT -> id; else -> mod.name }
            Signal(id, id, mod, c[3], c[0], Span(times.first(), times.last()), "Asia/Kolkata", MIN, src,
                sender = c[2].takeIf { mod == Modality.CHAT }, cancelled = mod == Modality.CALENDAR && c[2].equals("cancelled", true)) to c[4]
        }
        require(rows.size >= 2) { "${f.name} needs at least two rows" }
        Scenario(f.nameWithoutExtension, true, rows.map { it.first }, Truth(rows.groupBy({ it.second }, { it.first.id }).values.map { it.toSet() }))
    }
