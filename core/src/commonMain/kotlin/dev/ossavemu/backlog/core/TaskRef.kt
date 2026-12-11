package dev.ossavemu.backlog.core

/*
 * The tag protocol. Every task the app touches has a short tag, [scheme:code], e.g. [jira:k2x7]:
 * the scheme says where the task lives, the code is 4 lowercase letters or digits. Claude writes
 * the tag at the start of every report title and in commit and PR titles for that task, so the
 * app can paint the task with what Claude is doing on it.
 *
 * The code is derived, not stored: FNV-1a over "scheme:id", in base 36. The phone, the hub and
 * Claude compute the same tag with no database change, and it works for Jira, where we cannot add
 * columns. Two tasks sharing a code is possible (36^4 codes); the hub's resolver answers 409 with
 * the candidates instead of guessing.
 */

/** Where a tag points. [OTHER_PC] is reserved for a future second computer. */
enum class RefScheme(val key: String, val kind: SourceKind?) {
    CEL("cel", SourceKind.PHONE),
    JIRA("jira", SourceKind.JIRA),
    MAC("mac", SourceKind.MAC),
    OTHER_PC("otherpc", null),
    ;

    companion object {
        fun of(key: String): RefScheme? = entries.firstOrNull { it.key == key }
        fun of(kind: SourceKind): RefScheme = entries.first { it.kind == kind }
    }
}

data class TaskRef(val scheme: RefScheme, val code: String) {
    init {
        require(CODE.matches(code)) { "A tag code is 4 lowercase letters or digits: $code" }
    }

    override fun toString() = "[${scheme.key}:$code]"

    companion object {
        private val CODE = Regex("^[a-z0-9]{4}$")
        private val TAG = Regex("""\[(cel|jira|mac|otherpc):([a-z0-9]{4})]""")
        private const val SPACE = 36 * 36 * 36 * 36

        /** The tag of a task in [kind] with source id [id]. */
        fun of(kind: SourceKind, id: String): TaskRef {
            val scheme = RefScheme.of(kind)
            return TaskRef(scheme, code("${scheme.key}:$id"))
        }

        /** Parses "[jira:k2x7]" or "jira:k2x7"; null when it is not a tag. */
        fun parse(text: String): TaskRef? {
            val t = text.trim()
            val m = TAG.matchEntire(if (t.startsWith("[")) t else "[$t]") ?: return null
            return RefScheme.of(m.groupValues[1])?.let { TaskRef(it, m.groupValues[2]) }
        }

        /** Every tag inside free text, with where it sits (for painting it). */
        fun findAll(text: String): List<Pair<IntRange, TaskRef>> =
            TAG.findAll(text).mapNotNull { m -> RefScheme.of(m.groupValues[1])?.let { m.range to TaskRef(it, m.groupValues[2]) } }.toList()

        private fun code(key: String): String {
            var h = 0x811C9DC5.toInt()
            for (b in key.encodeToByteArray()) {
                h = h xor (b.toInt() and 0xFF)
                h *= 0x01000193
            }
            return (h.toUInt() % SPACE.toUInt()).toString(36).padStart(4, '0')
        }
    }
}

val TaskItem.ref: TaskRef get() = TaskRef.of(source, id)

/** Tags a report is about: the ones written in it, plus the task it names with source and taskId. */
fun Report.refs(): Set<TaskRef> {
    val named = source?.let(RefScheme::of)?.kind?.let { kind -> taskId?.let { TaskRef.of(kind, it) } }
    return (TaskRef.findAll("$title\n$body").map { it.second } + listOfNotNull(named)).toSet()
}

/** For each task tag, the newest report about it: what Claude is doing on that task right now. */
fun latestReportByRef(reports: List<Report>): Map<TaskRef, Report> {
    val out = mutableMapOf<TaskRef, Report>()
    for (r in reports.sortedByDescending { it.id }) for (ref in r.refs()) out.getOrPut(ref) { r }
    return out
}
