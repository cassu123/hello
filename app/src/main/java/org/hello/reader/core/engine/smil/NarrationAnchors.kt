package org.hello.reader.core.engine.smil

/**
 * Finds the narration for any place in a readaloud. Pictures, front matter and other unnarrated
 * items map to the next narrated sentence (or the last one before), never to the start of the book.
 */
class NarrationAnchors(items: List<Pair<String, String>>, nodes: List<SmilParNode>) {

    private val nodeAt: List<SmilParNode?>
    private val indexById = HashMap<String, Int>(items.size)
    private val narrated = BooleanArray(items.size)

    init {
        val audible = nodes.filter { it.audioSrc.isNotBlank() }
        val byKey = HashMap<Pair<String, String>, SmilParNode>(audible.size)
        audible.forEach { byKey.putIfAbsent(it.fragmentId to it.textHref, it) }

        val own = items.map { byKey[it] }
        items.forEachIndexed { i, (id, _) ->
            indexById.putIfAbsent(id, i)
            narrated[i] = own[i] != null
        }
        val resolved = own.toMutableList()
        var next: SmilParNode? = null
        for (i in items.indices.reversed()) {
            if (own[i] != null) next = own[i]
            resolved[i] = next
        }
        val last = own.lastOrNull { it != null }
        nodeAt = resolved.map { it ?: last }
    }

    /** The narration to use for [elementId], or null if it's unknown or the book has no narration. */
    fun nodeFor(elementId: String): SmilParNode? = indexById[elementId]?.let(nodeAt::get)

    fun isNarrated(elementId: String): Boolean = indexById[elementId]?.let { narrated[it] } == true
}
