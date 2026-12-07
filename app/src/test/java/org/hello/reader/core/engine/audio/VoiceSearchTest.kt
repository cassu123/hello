package org.hello.reader.core.engine.audio

import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.LocalLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSearchTest {

    private fun book(
        id: String,
        title: String,
        authors: List<String> = emptyList(),
        serverId: String = SERVER,
        userId: String = USER,
        mediaType: BookMediaType = BookMediaType.AUDIO_ONLY,
        hasReadaloud: Boolean = false,
        hasAudiobook: Boolean = false,
    ) = Book(
        id = id,
        serverId = serverId,
        userId = userId,
        title = title,
        authors = authors,
        mediaType = mediaType,
        hasReadaloud = hasReadaloud,
        hasAudiobook = hasAudiobook,
    )

    private fun ids(books: List<Book>) = books.map { it.id }

    private fun rank(text: String, books: List<Book>, title: String? = null, author: String? = null) =
        ids(VoiceSearch.rank(VoiceSearch.query(text, title, author), books))

    // --- sanitize ---------------------------------------------------------------------------

    @Test
    fun sanitize_nullBlankAndInvisibleOnly_returnNull() {
        assertNull(VoiceSearch.sanitize(null))
        assertNull(VoiceSearch.sanitize(""))
        assertNull(VoiceSearch.sanitize("   \t\n  "))
        assertNull(VoiceSearch.sanitize("\u0000\u0007\u200B\u202E"))
    }

    @Test
    fun sanitize_dropsControlAndFormatChars_collapsesWhitespace() {
        assertEquals("The Hobbit", VoiceSearch.sanitize("  The\u0000 \n\tHob\u200Bbit\u202E  "))
        assertEquals("a b", VoiceSearch.sanitize("a\u00A0\u2003b"))
    }

    @Test
    fun sanitize_capsLengthAt200() {
        val result = VoiceSearch.sanitize("x".repeat(5_000))!!
        assertEquals(200, result.length)
    }

    @Test
    fun sanitize_doesNotSplitSurrogatePairAtTheCap() {
        // 199 letters, then an emoji (two chars) that would straddle the 200-char cap.
        val raw = "a".repeat(199) + "\uD83D\uDE00" + "tail"
        val result = VoiceSearch.sanitize(raw)!!
        assertEquals("a".repeat(199), result)
        assertFalse(Character.isHighSurrogate(result.last()))
    }

    @Test
    fun query_sanitizesTextAndHints_andEmptyMeansPlayAnything() {
        val q = VoiceSearch.query(" dune\n", "\u0000", "  Frank   Herbert ")
        assertEquals(VoiceQuery(text = "dune", title = null, author = "Frank Herbert"), q)
        assertTrue(VoiceSearch.query("", null, null).isEmpty)
        assertTrue(VoiceSearch.query(null, " ", "\u200B").isEmpty)
        assertFalse(VoiceSearch.query(null, "Dune", null).isEmpty)
    }

    // --- normalize --------------------------------------------------------------------------

    @Test
    fun normalize_removesAccentsApostrophesAndPunctuation() {
        assertEquals("enders game", VoiceSearch.normalize("Ender\u2019s Game"))
        assertEquals("les miserables", VoiceSearch.normalize("Les Mis\u00E9rables!"))
        assertEquals("dune book one", VoiceSearch.normalize("Dune: Book One"))
        assertEquals("", VoiceSearch.normalize(" ... "))
    }

    @Test
    fun formatCharInTitle_matchesQueryThatHadItStripped() {
        // A Persian word with a zero-width non-joiner (U+200C) inside: sanitize() drops it from the
        // query, so normalize() must drop it from the title too, not split the word there.
        val title = "\u0645\u06CC\u200C\u062E\u0648\u0627\u0647\u0645"
        assertEquals("\u0645\u06CC\u062E\u0648\u0627\u0647\u0645", VoiceSearch.normalize(title))
        val persian = book("fa", title)
        assertEquals(listOf("fa"), rank(title, listOf(persian)))
        assertEquals(listOf("fa"), rank("\u0645\u06CC\u062E\u0648\u0627\u0647\u0645", listOf(persian)))
    }

    // --- candidates: eligibility and profile isolation ---------------------------------------

    @Test
    fun candidates_keepOnlyActiveProfileAndLocalAudioBooks_inContinueThenLibraryOrder() {
        val mineAudio = book("mine1", "Mine One")
        val mineReadaloudFlag = book("mine2", "Mine Two", mediaType = BookMediaType.EBOOK_ONLY, hasReadaloud = true)
        val mineEbook = book("mine3", "Mine Ebook", mediaType = BookMediaType.EBOOK_ONLY)
        val otherServer = book("other1", "Other Server", serverId = "server-b")
        val otherUserSameServer = book("other2", "Other User", userId = "user-b")
        val local = book("local_1", "Imported", serverId = LocalLibrary.SERVER_ID, userId = LocalLibrary.USER_ID)

        val result = VoiceSearch.candidates(
            continueReading = listOf(local, mineAudio),
            library = listOf(mineAudio, mineReadaloudFlag, mineEbook, otherServer, otherUserSameServer, local),
            activeServerId = SERVER,
            activeUserId = USER,
        )

        assertEquals(listOf("local_1", "mine1", "mine2"), ids(result))
    }

    @Test
    fun candidates_withNoActiveProfile_onlyLocalBooks() {
        val serverBook = book("s1", "Server Book")
        val local = book("local_1", "Imported", serverId = LocalLibrary.SERVER_ID, userId = LocalLibrary.USER_ID)
        val result = VoiceSearch.candidates(emptyList(), listOf(serverBook, local), null, null)
        assertEquals(listOf("local_1"), ids(result))
    }

    @Test
    fun crossProfile_sameTitleInAnotherProfile_isNeverReturned() {
        val otherProfileCopy = book("x", "The Way of Kings", serverId = "server-b", userId = "user-b")
        val candidates = VoiceSearch.candidates(emptyList(), listOf(otherProfileCopy), SERVER, USER)
        assertEquals(emptyList<String>(), rank("the way of kings", candidates))
    }

    // --- ranking ----------------------------------------------------------------------------

    @Test
    fun rank_exactBeatsPrefixBeatsPhraseBeatsScatteredWords() {
        val words = book("words", "Kings of the Way")
        val phrase = book("phrase", "Return to the Way of Kings Saga")
        val prefix = book("prefix", "The Way of Kings: Part Two")
        val exact = book("exact", "The Way of Kings")
        val unrelated = book("none", "Oathbringer")

        // "Kings of the Way" has every word but not the phrase, so it comes last.
        assertEquals(
            listOf("exact", "prefix", "phrase", "words"),
            rank("the way of kings", listOf(unrelated, words, phrase, prefix, exact)),
        )
        // "way kings" isn't a phrase in any title, but all its words are in four of them.
        assertEquals(
            listOf("words", "phrase", "prefix", "exact"),
            rank("way kings", listOf(unrelated, words, phrase, prefix, exact)),
        )
    }

    @Test
    fun rank_isCaseAccentAndApostropheInsensitive() {
        val enders = book("e", "Ender's Game")
        val miserables = book("m", "Les Mis\u00E9rables")
        assertEquals(listOf("e"), rank("ENDERS GAME", listOf(miserables, enders)))
        assertEquals(listOf("m"), rank("les miserables", listOf(enders, miserables)))
    }

    @Test
    fun rank_tiesKeepCandidateOrder_soRecentBooksWin() {
        val recent = book("recent", "Dune")
        val older = book("older", "Dune")
        assertEquals(listOf("recent", "older"), rank("dune", listOf(recent, older)))
        assertEquals(listOf("older", "recent"), rank("dune", listOf(older, recent)))
    }

    @Test
    fun rank_authorOnlyQuery_returnsThatAuthorsBooks_belowTitleMatches() {
        val a1 = book("a1", "Mistborn", listOf("Brandon Sanderson"))
        val a2 = book("a2", "Elantris", listOf("Brandon Sanderson"))
        val titled = book("t", "Sanderson: A Biography", listOf("Someone Else"))
        val other = book("o", "Dune", listOf("Frank Herbert"))
        assertEquals(listOf("t", "a1", "a2"), rank("sanderson", listOf(a1, other, a2, titled)))
        assertEquals(listOf("a1", "a2"), rank("brandon sanderson", listOf(a1, other, a2, titled)))
    }

    @Test
    fun rank_titleByAuthor_picksTheRightAuthorsCopy() {
        val pratchett = book("p", "Good Omens", listOf("Terry Pratchett"))
        val fake = book("f", "Good Omens", listOf("Another Writer"))
        assertEquals(listOf("p", "f"), rank("good omens by terry pratchett", listOf(fake, pratchett)))
    }

    @Test
    fun rank_titleContainingBy_stillMatchesAsPlainTitle() {
        val stand = book("s", "Stand by Me", listOf("Stephen King"))
        assertEquals(listOf("s"), rank("stand by me", listOf(stand)))
    }

    @Test
    fun rank_structuredHints_authorConfirmsOrContradicts() {
        val right = book("right", "Dune", listOf("Frank Herbert"))
        val wrong = book("wrong", "Dune", listOf("Brian Herbert", "Kevin J. Anderson"))
        val noTitle = book("other", "Children of Dune", listOf("Frank Herbert"))
        // Title and author hints: the exact title by that author first, then a title phrase by
        // that author, and last the exact title by a different author.
        assertEquals(
            listOf("right", "other", "wrong"),
            rank("", listOf(wrong, noTitle, right), title = "Dune", author = "Frank Herbert"),
        )
        // Author hint alone lists that author's books.
        assertEquals(listOf("right", "other"), rank("", listOf(wrong, right, noTitle), author = "frank herbert"))
    }

    @Test
    fun rank_mixedTitleAndAuthorWords_match() {
        val mistborn = book("m", "Mistborn", listOf("Brandon Sanderson"))
        val dune = book("d", "Dune", listOf("Frank Herbert"))
        assertEquals(listOf("m"), rank("mistborn sanderson", listOf(dune, mistborn)))
    }

    @Test
    fun rank_singleLetterQuery_matchesOnlyAnExactTitle() {
        val it = book("it", "It", listOf("Stephen King"))
        val a = book("a", "A")
        val many = book("many", "A Game of Thrones")
        assertEquals(listOf("a"), rank("a", listOf(it, many, a)))
    }

    @Test
    fun rank_noMatch_isEmpty() {
        assertEquals(emptyList<String>(), rank("zzz nothing", listOf(book("1", "Dune"), book("2", "Emma"))))
    }

    @Test
    fun rank_emptyQuery_fallsBackToContinueListening_inRecencyOrder() {
        val c1 = book("c1", "Recent One")
        val c2 = book("c2", "Recent Two")
        val notStarted = book("n", "Never Opened")
        // Same id as c1 but another library: being in progress on one server says nothing here.
        val sameIdElsewhere = book("c1", "Recent One", serverId = LocalLibrary.SERVER_ID, userId = LocalLibrary.USER_ID)
        val result = VoiceSearch.rank(
            VoiceSearch.query("  ", null, null),
            listOf(c1, notStarted, sameIdElsewhere, c2),
            continueReading = setOf(SERVER to "c2", SERVER to "c1"),
        )
        assertEquals(listOf(SERVER to "c1", SERVER to "c2"), result.map(VoiceSearch::key))
    }

    @Test
    fun score_zeroForNoMatch_positiveForMatch() {
        val dune = book("d", "Dune", listOf("Frank Herbert"))
        assertEquals(0, VoiceSearch.score(VoiceSearch.query("emma"), dune))
        assertEquals(100, VoiceSearch.score(VoiceSearch.query("Dune"), dune))
    }

    private companion object {
        const val SERVER = "server-a"
        const val USER = "user-a"
    }
}
