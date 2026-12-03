package org.hello.reader.core.error

import kotlinx.serialization.SerializationException
import org.hello.reader.core.data.ConnectionError
import org.hello.reader.core.network.DowngradeRedirectException
import org.hello.reader.core.util.BookContentException
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

object ErrorMapper {

    fun fromThrowable(throwable: Throwable): AppError {
        if (throwable is AppErrorException) return throwable.error

        return when (throwable) {
            is DowngradeRedirectException -> AppError.Network.DowngradeBlocked
            is org.hello.reader.core.network.InsecureHttpBlockedException -> AppError.Network.InsecureHttpBlocked
            is UnknownHostException -> AppError.Network.HostNotFound
            is ConnectException -> AppError.Network.Unreachable
            is SocketTimeoutException -> AppError.Network.Timeout
            is SSLException -> AppError.Network.TlsFailure
            is SerializationException -> AppError.Network.NotStoryteller
            is HttpException -> fromHttpCode(throwable.code())
            else -> {
                val message = throwable.message.orEmpty()
                val httpMatch = Regex("""HTTP\s+(\d{3})""", RegexOption.IGNORE_CASE).find(message)
                val code = httpMatch?.groupValues?.get(1)?.toIntOrNull()
                if (code != null) {
                    fromHttpCode(code)
                } else if (throwable is IOException) {
                    AppError.Network.Generic(throwable.message)
                } else {
                    AppError.Network.Generic(throwable.localizedMessage ?: throwable.message)
                }
            }
        }
    }

    fun fromStorageThrowable(throwable: Throwable): AppError {
        if (throwable is AppErrorException) return throwable.error

        val message = throwable.message.orEmpty().lowercase()
        return when {
            "enospc" in message || "no space left" in message -> AppError.Storage.DiskFull
            "corrupt" in message || "not a valid zip" in message || "sha-256 mismatch" in message -> AppError.Storage.CorruptFile
            "interrupted" in message || "connection reset" in message -> AppError.Storage.Interrupted
            "unsafe identifier" in message || "path traversal" in message -> AppError.Storage.UnsafeIdentifier
            throwable is SocketTimeoutException -> AppError.Network.Timeout
            throwable is UnknownHostException -> AppError.Network.HostNotFound
            throwable is ConnectException -> AppError.Network.Unreachable
            else -> {
                val base = fromThrowable(throwable)
                if (base is AppError.Network.Generic) {
                    AppError.Storage.Generic(throwable.message)
                } else {
                    base
                }
            }
        }
    }

    /** Why a book couldn't be imported or opened, where there's more to say than that it couldn't. */
    fun fromBookThrowable(throwable: Throwable): AppError? {
        if (throwable is BookContentException) {
            return when (throwable.reason) {
                BookContentException.Reason.PASSWORD_PROTECTED -> AppError.Content.PasswordProtected
                BookContentException.Reason.TOO_MANY_FILES -> AppError.Content.TooManyFiles
            }
        }
        val message = throwable.message.orEmpty().lowercase()
        return if ("enospc" in message || "no space left" in message) AppError.Storage.DiskFull else null
    }

    fun fromHttpCode(code: Int): AppError {
        return when (code) {
            401, 403 -> AppError.Auth.SessionExpired(code)
            else -> AppError.Network.Server(code)
        }
    }

    fun fromResponse(response: Response<*>): AppError {
        return fromHttpCode(response.code())
    }

    fun fromConnectionError(connectionError: ConnectionError): AppError {
        return when (connectionError) {
            ConnectionError.HostNotFound -> AppError.Network.HostNotFound
            ConnectionError.Unreachable -> AppError.Network.Unreachable
            ConnectionError.Timeout -> AppError.Network.Timeout
            ConnectionError.TlsFailure -> AppError.Network.TlsFailure
            ConnectionError.DowngradeBlocked -> AppError.Network.DowngradeBlocked
            ConnectionError.InsecureHttpNotAcknowledged -> AppError.Network.InsecureHttpBlocked
            ConnectionError.NotStoryteller -> AppError.Network.NotStoryteller
            is ConnectionError.Unhealthy -> AppError.Network.Generic("Server reported status \"${connectionError.status}\"")
            ConnectionError.InvalidCredentials -> AppError.Auth.InvalidCredentials
            ConnectionError.InvalidToken -> AppError.Auth.InvalidToken
            is ConnectionError.Http -> fromHttpCode(connectionError.code)
            is ConnectionError.Network -> AppError.Network.Generic(connectionError.detail)
        }
    }

    fun toConnectionError(appError: AppError): ConnectionError {
        return when (appError) {
            AppError.Network.HostNotFound -> ConnectionError.HostNotFound
            AppError.Network.Unreachable -> ConnectionError.Unreachable
            AppError.Network.Timeout -> ConnectionError.Timeout
            AppError.Network.TlsFailure -> ConnectionError.TlsFailure
            AppError.Network.DowngradeBlocked -> ConnectionError.DowngradeBlocked
            AppError.Network.InsecureHttpBlocked -> ConnectionError.InsecureHttpNotAcknowledged
            AppError.Network.NotStoryteller -> ConnectionError.NotStoryteller
            is AppError.Network.Server -> ConnectionError.Http(appError.code)
            is AppError.Network.Generic -> ConnectionError.Network(appError.detail)
            is AppError.Auth.SessionExpired -> ConnectionError.Http(appError.code)
            AppError.Auth.InvalidCredentials -> ConnectionError.InvalidCredentials
            AppError.Auth.InvalidToken -> ConnectionError.InvalidToken
            AppError.Auth.VaultUnreadable -> ConnectionError.Network("Vault unreadable")
            AppError.Network.Offline -> ConnectionError.Network("Offline")
            is AppError.Storage -> ConnectionError.Network(appError.javaClass.simpleName)
            // Content/playback errors never come from a server connection; generic network fallback.
            is AppError.Content, is AppError.Playback -> ConnectionError.Network(appError.javaClass.simpleName)
        }
    }
}

fun Throwable.toAppError(): AppError = ErrorMapper.fromThrowable(this)
fun Throwable.toStorageAppError(): AppError = ErrorMapper.fromStorageThrowable(this)
fun ConnectionError.toAppError(): AppError = ErrorMapper.fromConnectionError(this)
fun AppError.toConnectionError(): ConnectionError = ErrorMapper.toConnectionError(this)
