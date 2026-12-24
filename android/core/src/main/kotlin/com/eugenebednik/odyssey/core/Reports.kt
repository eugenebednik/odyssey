package com.eugenebednik.odyssey.core

/**
 * What somebody can say is wrong, in the words of the buttons. No words of their own: nobody has to
 * read them, and nothing is kept that somebody wrote in anger.
 */
enum class ReportReason(val wire: String, val label: String) {
    Unkind("unkind", "Unkind or threatening"),
    Offensive("offensive", "Offensive name or words"),
    Stranger("stranger", "Nobody knows this person"),
    Other("other", "Something else"),
}

/** Of a day nobody is a stranger. */
fun reasonsFor(day: Boolean): List<ReportReason> = ReportReason.entries.filter { !day || it != ReportReason.Stranger }

/** "offensive name or words, something else": for the host, in a sentence. One that is not known yet is something else. */
fun reported(reasons: List<String>): String? = reasons
    .map { reason -> (ReportReason.entries.firstOrNull { it.wire == reason } ?: ReportReason.Other).label.replaceFirstChar(Char::lowercase) }
    .distinct().joinToString(", ").ifEmpty { null }
