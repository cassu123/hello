package org.hello.reader.core.util

import java.io.IOException

/** A book Hello won't open, for a [reason] the reader can be told. */
class BookContentException(val reason: Reason, cause: Throwable? = null) : IOException(reason.name, cause) {
    enum class Reason { TOO_MANY_FILES, PASSWORD_PROTECTED }
}
