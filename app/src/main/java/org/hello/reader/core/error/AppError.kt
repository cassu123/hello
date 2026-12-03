package org.hello.reader.core.error

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.hello.reader.R

enum class ErrorCategory(val code: Int) {
    NETWORK(1),
    AUTH(2),
    DOWNLOAD_STORAGE(3),
    CONTENT(4),
    PLAYBACK(5),
    SYNC(6),
    LOCAL_DATA(7),
    PLATFORM(8),
    SECURITY(9),
    CRASH(10),
}

enum class ErrorSeverity {
    SILENT,
    INLINE,
    SNACKBAR,
    BLOCKING,
}

enum class ErrorRecovery {
    NONE,
    RETRY,
    SIGN_IN,
    FREE_SPACE,
    OPEN_SETTINGS,
    REPORT,
}

sealed interface AppError {
    val category: ErrorCategory
    val severity: ErrorSeverity
    val recovery: ErrorRecovery

    @get:StringRes
    val messageRes: Int
    val formatArgs: List<Any> get() = emptyList()

    // 1: Network & Server
    sealed interface Network : AppError {
        override val category: ErrorCategory get() = ErrorCategory.NETWORK

        data object Offline : Network {
            override val severity: ErrorSeverity get() = ErrorSeverity.SNACKBAR
            override val recovery: ErrorRecovery get() = ErrorRecovery.RETRY
            override val messageRes: Int get() = R.string.error_offline
        }

        data object HostNotFound : Network {
            override val severity: ErrorSeverity get() = ErrorSeverity.SNACKBAR
            override val recovery: ErrorRecovery get() = ErrorRecovery.RETRY
            override val messageRes: Int get() = R.string.error_host_not_found
        }

        data object Unreachable : Network {
            override val severity: ErrorSeverity get() = ErrorSeverity.SNACKBAR
            override val recovery: ErrorRecovery get() = ErrorRecovery.RETRY
            override val messageRes: Int get() = R.string.error_unreachable
        }

        data object Timeout : Network {
            override val severity: ErrorSeverity get() = ErrorSeverity.SNACKBAR
            override val recovery: ErrorRecovery get() = ErrorRecovery.RETRY
            override val messageRes: Int get() = R.string.error_timeout
        }

        data object TlsFailure : Network {
            override val severity: ErrorSeverity get() = ErrorSeverity.SNACKBAR
            override val recovery: ErrorRecovery get() = ErrorRecovery.RETRY
            override val messageRes: Int get() = R.string.error_tls
        }

        data object DowngradeBlocked : Network {
            override val severity: ErrorSeverity get() = ErrorSeverity.BLOCKING
            override val recovery: ErrorRecovery get() = ErrorRecovery.NONE
            override val messageRes: Int get() = R.string.error_downgrade_blocked
        }

        data object InsecureHttpBlocked : Network {
            override val severity: ErrorSeverity get() = ErrorSeverity.BLOCKING
            override val recovery: ErrorRecovery get() = ErrorRecovery.OPEN_SETTINGS
            override val messageRes: Int get() = R.string.error_insecure_http_blocked
        }

        data object NotStoryteller : Network {
            override val severity: ErrorSeverity get() = ErrorSeverity.SNACKBAR
            override val recovery: ErrorRecovery get() = ErrorRecovery.NONE
            override val messageRes: Int get() = R.string.error_not_storyteller
        }

        data class Server(val code: Int) : Network {
            override val severity: ErrorSeverity get() = ErrorSeverity.SNACKBAR
            override val recovery: ErrorRecovery get() = ErrorRecovery.RETRY
            override val messageRes: Int get() = R.string.error_http
            override val formatArgs: List<Any> get() = listOf(code)
        }

        data class Generic(val detail: String? = null) : Network {
            override val severity: ErrorSeverity get() = ErrorSeverity.SNACKBAR
            override val recovery: ErrorRecovery get() = ErrorRecovery.RETRY
            override val messageRes: Int get() = R.string.error_network
            override val formatArgs: List<Any> get() = emptyList()
        }
    }

    // 2: Auth & Session
    sealed interface Auth : AppError {
        override val category: ErrorCategory get() = ErrorCategory.AUTH

        data class SessionExpired(val code: Int = 401) : Auth {
            override val severity: ErrorSeverity get() = ErrorSeverity.SNACKBAR
            override val recovery: ErrorRecovery get() = ErrorRecovery.SIGN_IN
            override val messageRes: Int get() = R.string.session_expired
        }

        data object VaultUnreadable : Auth {
            override val severity: ErrorSeverity get() = ErrorSeverity.BLOCKING
            override val recovery: ErrorRecovery get() = ErrorRecovery.SIGN_IN
            override val messageRes: Int get() = R.string.error_vault_unreadable
        }

        data object InvalidCredentials : Auth {
            override val severity: ErrorSeverity get() = ErrorSeverity.INLINE
            override val recovery: ErrorRecovery get() = ErrorRecovery.SIGN_IN
            override val messageRes: Int get() = R.string.error_invalid_credentials
        }

        data object InvalidToken : Auth {
            override val severity: ErrorSeverity get() = ErrorSeverity.INLINE
            override val recovery: ErrorRecovery get() = ErrorRecovery.SIGN_IN
            override val messageRes: Int get() = R.string.error_invalid_token
        }
    }

    // 3: Download & Storage
    // 4: Book content
    sealed interface Content : AppError {
        override val category: ErrorCategory get() = ErrorCategory.CONTENT
        override val severity: ErrorSeverity get() = ErrorSeverity.BLOCKING

        data object BookNotFound : Content {
            override val recovery: ErrorRecovery get() = ErrorRecovery.NONE
            override val messageRes: Int get() = R.string.error_book_not_found
        }

        /** The EPUB / narration files are damaged or in a form Hello can't read. */
        data object Unreadable : Content {
            override val recovery: ErrorRecovery get() = ErrorRecovery.RETRY
            override val messageRes: Int get() = R.string.error_book_unreadable
        }

        data object PasswordProtected : Content {
            override val recovery: ErrorRecovery get() = ErrorRecovery.NONE
            override val messageRes: Int get() = R.string.error_book_password
        }

        data object TooManyFiles : Content {
            override val recovery: ErrorRecovery get() = ErrorRecovery.NONE
            override val messageRes: Int get() = R.string.error_book_too_many_files
        }

        data object OpenFailed : Content {
            override val recovery: ErrorRecovery get() = ErrorRecovery.RETRY
            override val messageRes: Int get() = R.string.error_book_open_failed
        }
    }

    // 5: Playback
    sealed interface Playback : AppError {
        override val category: ErrorCategory get() = ErrorCategory.PLAYBACK
        override val severity: ErrorSeverity get() = ErrorSeverity.SNACKBAR

        /** The audio service couldn't be reached, so Play would otherwise do nothing. */
        data object StartFailed : Playback {
            override val recovery: ErrorRecovery get() = ErrorRecovery.RETRY
            override val messageRes: Int get() = R.string.error_playback_start
        }

        /** The audio file is missing or can't be read. */
        data object SourceError : Playback {
            override val recovery: ErrorRecovery get() = ErrorRecovery.RETRY
            override val messageRes: Int get() = R.string.error_playback_source
        }

        /** The audio format isn't supported on this device. */
        data object DecoderError : Playback {
            override val recovery: ErrorRecovery get() = ErrorRecovery.NONE
            override val messageRes: Int get() = R.string.error_playback_decoder
        }

        data object Generic : Playback {
            override val recovery: ErrorRecovery get() = ErrorRecovery.RETRY
            override val messageRes: Int get() = R.string.error_playback_generic
        }
    }

    sealed interface Storage : AppError {
        override val category: ErrorCategory get() = ErrorCategory.DOWNLOAD_STORAGE

        data object DiskFull : Storage {
            override val severity: ErrorSeverity get() = ErrorSeverity.SNACKBAR
            override val recovery: ErrorRecovery get() = ErrorRecovery.FREE_SPACE
            override val messageRes: Int get() = R.string.error_disk_full
        }

        data object CorruptFile : Storage {
            override val severity: ErrorSeverity get() = ErrorSeverity.SNACKBAR
            override val recovery: ErrorRecovery get() = ErrorRecovery.RETRY
            override val messageRes: Int get() = R.string.error_download_corrupt
        }

        data object Interrupted : Storage {
            override val severity: ErrorSeverity get() = ErrorSeverity.SNACKBAR
            override val recovery: ErrorRecovery get() = ErrorRecovery.RETRY
            override val messageRes: Int get() = R.string.error_download_interrupted
        }

        data object UnsafeIdentifier : Storage {
            override val severity: ErrorSeverity get() = ErrorSeverity.BLOCKING
            override val recovery: ErrorRecovery get() = ErrorRecovery.NONE
            override val messageRes: Int get() = R.string.error_download_unsafe
        }

        data class Generic(val detail: String? = null) : Storage {
            override val severity: ErrorSeverity get() = ErrorSeverity.SNACKBAR
            override val recovery: ErrorRecovery get() = ErrorRecovery.RETRY
            override val messageRes: Int get() = R.string.download_failed
        }
    }
}

class AppErrorException(
    val error: AppError,
    cause: Throwable? = null,
) : Exception(cause?.message, cause)

@Composable
fun AppError.text(): String {
    return if (formatArgs.isEmpty()) {
        stringResource(messageRes)
    } else {
        stringResource(messageRes, *formatArgs.toTypedArray())
    }
}

fun AppError.formatMessage(context: Context): String {
    return if (formatArgs.isEmpty()) {
        context.getString(messageRes)
    } else {
        context.getString(messageRes, *formatArgs.toTypedArray())
    }
}
