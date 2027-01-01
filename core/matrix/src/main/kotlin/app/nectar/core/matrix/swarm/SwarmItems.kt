package app.nectar.core.matrix.swarm

import app.nectar.core.matrix.search.SearchQuery
import org.json.JSONArray
import org.json.JSONObject

enum class SwarmKind { Project, Doc, Chat }

/** One message of a chat, or the whole text of something else. */
data class SwarmPart(val text: String, val at: Long, /** For a message: whether you wrote it, rather than the AI. */ val isOwn: Boolean? = null)

/** Something in Swarm that can be found and read. */
data class SwarmItem(
    val id: String,
    val kind: SwarmKind,
    val title: String,
    /** The project it's in, unless it's one itself. */
    val project: String?,
    val at: Long,
    val parts: List<SwarmPart>,
) {
    val key: String get() = "$kind:$id"
}

/** An item with the words in it. */
data class SwarmHit(
    val item: SwarmItem,
    /** Where in [SwarmItem.parts] they are; null if they're only in the title. */
    val part: Int?,
) {
    val at: Long get() = part?.let { item.parts[it].at } ?: item.at

    /** What kind of thing it is, and where: "Doc in Weekend". */
    val place: String
        get() = when (item.kind) {
            SwarmKind.Project -> "Project"
            SwarmKind.Doc -> "Doc"
            SwarmKind.Chat -> "Chat"
        } + (item.project?.let { " in $it" } ?: "")
}

object SwarmSearch {
    /** Items with every word of [query] in the title or in one part, those with it in the title first, then the latest. */
    fun find(items: List<SwarmItem>, query: String): List<SwarmHit> {
        if (!SearchQuery.isSearchable(query)) return emptyList()
        val words = SearchQuery.words(query)
        // Splitting a long text into words is slow, so first see if they're in there at all.
        fun has(text: String) = words.all { text.contains(it, ignoreCase = true) } && SearchQuery.matches(text, query)
        return items.mapNotNull { item ->
            val part = item.parts.indexOfLast { has(it.text) }.takeIf { it >= 0 }
            val titled = has(item.title)
            if (part != null || titled) Triple(titled, SwarmHit(item, part), item) else null
        }.sortedWith(compareByDescending<Triple<Boolean, SwarmHit, SwarmItem>> { it.first }.thenByDescending { it.second.at }).map { it.second }
    }
}

/** A paragraph or so of an item, for a page that only lays out what's on screen. */
data class SwarmBlock(val text: String, /** "You" or "AI", above the first block of a message. */ val speaker: String?)

/** All of an item's text in blocks, and the first block with the words that were searched for. */
class SwarmPage(val blocks: List<SwarmBlock>, val target: Int) {
    companion object {
        private val GAP = Regex("\\n\\s*\\n")
        private const val MAX_BLOCK = 4_000

        fun of(hit: SwarmHit, query: String): SwarmPage {
            val blocks = ArrayList<SwarmBlock>()
            var target = 0
            hit.item.parts.forEachIndexed { i, part ->
                val first = blocks.size
                part.text.split(GAP).map { it.trim('\n') }.filter { it.isNotBlank() }.flatMap { it.chunked(MAX_BLOCK) }.forEach { text ->
                    blocks += SwarmBlock(text, if (part.isOwn == null || blocks.size > first) null else if (part.isOwn) "You" else "AI")
                }
                if (i == hit.part) {
                    // The words may be spread over several paragraphs, so the one with the most of them.
                    val words = SearchQuery.words(query)
                    target = (first until blocks.size).maxByOrNull { b -> words.count { SearchQuery.matches(blocks[b].text, it) } } ?: first
                }
            }
            return SwarmPage(blocks, target)
        }
    }
}

/** Reads what Swarm stores, leaving out everything Nectar has no use for. Swarm's own Model.kt defines it. */
internal object SwarmReader {

    data class Doc(val name: String, /** The SHA-256 of its text, which is also how it's stored. */ val file: String, val at: Long)

    data class Project(val id: String, val name: String, val instructions: String, val files: List<String>, val docs: List<Doc>, val at: Long)

    /** Projects, and the chats that were deleted. */
    data class Shelf(val projects: List<Project>, val deleted: Set<String>)

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

    fun shelf(json: JSONObject) = Shelf(
        projects = json.optJSONArray("projects").objects().filter { !it.optBoolean("deleted") }.map { p ->
            Project(
                id = p.optString("id"),
                name = p.optString("name"),
                instructions = p.optString("instructions"),
                files = p.optJSONArray("files").objects().map { it.optString("name") },
                docs = p.optJSONArray("docs").objects().filter { !it.optBoolean("gone") }
                    .map { Doc(it.optString("name"), it.optString("file"), it.optLong("at")) },
                at = listOf("namedAt", "instructedAt").maxOf { p.optLong(it) },
            )
        },
        deleted = json.optJSONObject("deleted")?.keys()?.asSequence()?.toSet().orEmpty(),
    )

    fun project(p: Project) = SwarmItem(
        id = p.id, kind = SwarmKind.Project, title = p.name, project = null, at = p.at,
        parts = listOfNotNull(
            p.instructions.takeIf { it.isNotBlank() }?.let { SwarmPart(it, p.at) },
            (p.docs.map { it.name } + p.files).takeIf { it.isNotEmpty() }?.let { SwarmPart("Files: " + it.joinToString(), p.at) },
        ),
    )

    fun doc(p: Project, doc: Doc, text: String) =
        SwarmItem("${p.id}/${doc.name}", SwarmKind.Doc, doc.name, p.name, doc.at, listOf(SwarmPart(text, doc.at)))

    /** The version of a chat that Swarm shows, without what its tools did; null for what stays behind of a deleted one. */
    fun chat(json: JSONObject, projects: Map<String, Project>): SwarmItem? {
        val id = json.optString("id").ifEmpty { return null }
        val messages = json.optJSONArray("messages").objects().associateBy { it.optString("id") }
        val path = ArrayDeque<JSONObject>()
        val seen = HashSet<String>()
        var at = messages[json.optString("leafId")]
        while (at != null && seen.add(at.optString("id"))) {
            path.addFirst(at)
            at = if (at.isNull("parentId")) null else messages[at.optString("parentId")]
        }
        return SwarmItem(
            id = id,
            kind = SwarmKind.Chat,
            title = json.optString("title"),
            project = if (json.isNull("projectId")) null else projects[json.optString("projectId")]?.name,
            at = json.optLong("updatedAt"),
            parts = path.mapNotNull { m ->
                val text = (m.optJSONArray("steps").objects().map { it.optString("text") } + m.optString("text"))
                    .filter { it.isNotBlank() }.joinToString("\n\n")
                // Coordinators and threads write to each other as if they were you.
                val isOwn = m.optString("role") == "USER" && !m.optString("id").endsWith("-team")
                if (text.isEmpty()) null else SwarmPart(text, m.optLong("createdAt"), isOwn)
            },
        )
    }
}
