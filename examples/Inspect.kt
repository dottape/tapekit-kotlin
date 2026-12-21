package example

import dev.dottape.tapekit.Tape
import java.io.File

/** Call on a worker thread with a local file that will remain unchanged. */
fun inspect(file: File): String {
    val tape = Tape.read(file)
    return buildString {
        appendLine(tape.title)
        appendLine(tape.publisher)
        for (side in 0..1) {
            appendLine("Side ${"AB"[side]} (${tape.programmeMs[side]} ms)")
            tape.sequence(side).forEach { appendLine(it) }
        }
        tape.booklet.mapNotNull { it.alt }.forEach { appendLine(it) }
    }
}
