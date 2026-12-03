package org.hello.reader.core.util

import android.util.Log

/**
 * Logging that never throws. Unit tests run with `isReturnDefaultValues = false`, so a raw
 * [Log] call would crash under the JVM; production code reporting a swallowed error must not
 * turn that into a new failure. Never pass secrets (tokens, passwords, full URLs with
 * credentials) as [msg].
 */
object AppLog {
    fun w(tag: String, msg: String, t: Throwable? = null) {
        try {
            if (t != null) Log.w(tag, msg, t) else Log.w(tag, msg)
        } catch (_: Throwable) {
            // No android.util.Log available (JVM unit test); logging is best-effort.
        }
    }

    fun e(tag: String, msg: String, t: Throwable? = null) {
        try {
            if (t != null) Log.e(tag, msg, t) else Log.e(tag, msg)
        } catch (_: Throwable) {
            // No android.util.Log available (JVM unit test); logging is best-effort.
        }
    }
}
