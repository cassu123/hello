package org.hello.reader.app

import org.hello.reader.core.util.SafePaths

/**
 * SU7: MainActivity is exported (it is the launcher activity), so any installed app can start it
 * with [MainActivity.EXTRA_OPEN_BOOK_ID]. Only a well-formed book id is accepted; the reader then
 * opens it only if the active profile actually has that book. Nothing is returned to the caller.
 */
object ExternalBookRequest {
    fun sanitize(raw: String?): String? = raw?.takeIf { SafePaths.isSafeId(it) }
}
