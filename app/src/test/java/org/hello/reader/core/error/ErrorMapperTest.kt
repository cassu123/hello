package org.hello.reader.core.error

import kotlinx.serialization.SerializationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.hello.reader.core.data.ConnectionError
import org.hello.reader.core.network.DowngradeRedirectException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class ErrorMapperTest {

    @Test
    fun testFromThrowableNetworkExceptions() {
        assertEquals(AppError.Network.HostNotFound, ErrorMapper.fromThrowable(UnknownHostException("no such host")))
        assertEquals(AppError.Network.Unreachable, ErrorMapper.fromThrowable(ConnectException("connection refused")))
        assertEquals(AppError.Network.Timeout, ErrorMapper.fromThrowable(SocketTimeoutException("timed out")))
        assertEquals(AppError.Network.TlsFailure, ErrorMapper.fromThrowable(SSLException("cert untrusted")))
        assertEquals(AppError.Network.DowngradeBlocked, ErrorMapper.fromThrowable(DowngradeRedirectException("downgrade")))
        assertEquals(AppError.Network.NotStoryteller, ErrorMapper.fromThrowable(SerializationException("bad json")))
    }

    @Test
    fun testFromThrowableHttpExceptions() {
        val errorBody = "{}".toResponseBody("application/json".toMediaType())
        val http401 = HttpException(Response.error<String>(401, errorBody))
        val http403 = HttpException(Response.error<String>(403, errorBody))
        val http500 = HttpException(Response.error<String>(500, errorBody))

        val mapped401 = ErrorMapper.fromThrowable(http401)
        assertTrue(mapped401 is AppError.Auth.SessionExpired)
        assertEquals(401, (mapped401 as AppError.Auth.SessionExpired).code)
        assertEquals(ErrorRecovery.SIGN_IN, mapped401.recovery)

        val mapped403 = ErrorMapper.fromThrowable(http403)
        assertTrue(mapped403 is AppError.Auth.SessionExpired)
        assertEquals(403, (mapped403 as AppError.Auth.SessionExpired).code)

        val mapped500 = ErrorMapper.fromThrowable(http500)
        assertTrue(mapped500 is AppError.Network.Server)
        assertEquals(500, (mapped500 as AppError.Network.Server).code)
        assertEquals(ErrorRecovery.RETRY, mapped500.recovery)
    }

    @Test
    fun testFromThrowableHttpMessagePattern() {
        val ex401 = IllegalStateException("Catalog request failed with HTTP 401")
        val mapped401 = ErrorMapper.fromThrowable(ex401)
        assertTrue(mapped401 is AppError.Auth.SessionExpired)
        assertEquals(401, (mapped401 as AppError.Auth.SessionExpired).code)

        val ex502 = IOException("Server returned HTTP 502 Bad Gateway")
        val mapped502 = ErrorMapper.fromThrowable(ex502)
        assertTrue(mapped502 is AppError.Network.Server)
        assertEquals(502, (mapped502 as AppError.Network.Server).code)
    }

    @Test
    fun testUnwrapsAppErrorException() {
        val original = AppError.Network.Offline
        val wrapper = AppErrorException(original, IOException("wrapped"))
        assertEquals(original, ErrorMapper.fromThrowable(wrapper))
    }

    @Test
    fun testFromConnectionErrorMapping() {
        assertEquals(AppError.Network.HostNotFound, ConnectionError.HostNotFound.toAppError())
        assertEquals(AppError.Network.Unreachable, ConnectionError.Unreachable.toAppError())
        assertEquals(AppError.Network.Timeout, ConnectionError.Timeout.toAppError())
        assertEquals(AppError.Network.TlsFailure, ConnectionError.TlsFailure.toAppError())
        assertEquals(AppError.Network.DowngradeBlocked, ConnectionError.DowngradeBlocked.toAppError())
        assertEquals(AppError.Network.NotStoryteller, ConnectionError.NotStoryteller.toAppError())
        assertEquals(AppError.Auth.InvalidCredentials, ConnectionError.InvalidCredentials.toAppError())
        assertEquals(AppError.Auth.InvalidToken, ConnectionError.InvalidToken.toAppError())

        val http401 = ConnectionError.Http(401).toAppError()
        assertTrue(http401 is AppError.Auth.SessionExpired)

        val http500 = ConnectionError.Http(500).toAppError()
        assertTrue(http500 is AppError.Network.Server)
        assertEquals(500, (http500 as AppError.Network.Server).code)

        val netErr = ConnectionError.Network("custom error").toAppError()
        assertTrue(netErr is AppError.Network.Generic)
        assertEquals("custom error", (netErr as AppError.Network.Generic).detail)
        assertEquals(org.hello.reader.R.string.error_network, netErr.messageRes)
        assertTrue(netErr.formatArgs.isEmpty())
    }

    @Test
    fun testToConnectionErrorRoundTrip() {
        assertEquals(ConnectionError.HostNotFound, AppError.Network.HostNotFound.toConnectionError())
        assertEquals(ConnectionError.Unreachable, AppError.Network.Unreachable.toConnectionError())
        assertEquals(ConnectionError.Timeout, AppError.Network.Timeout.toConnectionError())
        assertEquals(ConnectionError.TlsFailure, AppError.Network.TlsFailure.toConnectionError())
        assertEquals(ConnectionError.DowngradeBlocked, AppError.Network.DowngradeBlocked.toConnectionError())
        assertEquals(ConnectionError.NotStoryteller, AppError.Network.NotStoryteller.toConnectionError())
        assertEquals(ConnectionError.InvalidCredentials, AppError.Auth.InvalidCredentials.toConnectionError())
        assertEquals(ConnectionError.InvalidToken, AppError.Auth.InvalidToken.toConnectionError())
        assertEquals(ConnectionError.Http(500), AppError.Network.Server(500).toConnectionError())
        assertEquals(ConnectionError.Http(401), AppError.Auth.SessionExpired(401).toConnectionError())
    }

    @Test
    fun testErrorCategoryAndSeverityValues() {
        assertEquals(1, ErrorCategory.NETWORK.code)
        assertEquals(2, ErrorCategory.AUTH.code)
        assertEquals(3, ErrorCategory.DOWNLOAD_STORAGE.code)
        assertEquals(ErrorCategory.NETWORK, AppError.Network.Offline.category)
        assertEquals(ErrorCategory.AUTH, AppError.Auth.VaultUnreadable.category)
        assertEquals(ErrorCategory.DOWNLOAD_STORAGE, AppError.Storage.DiskFull.category)

        assertEquals(ErrorSeverity.BLOCKING, AppError.Network.DowngradeBlocked.severity)
        assertEquals(ErrorSeverity.BLOCKING, AppError.Auth.VaultUnreadable.severity)
        assertEquals(ErrorSeverity.BLOCKING, AppError.Storage.UnsafeIdentifier.severity)
        assertEquals(ErrorSeverity.SNACKBAR, AppError.Network.Timeout.severity)
        assertEquals(ErrorSeverity.SNACKBAR, AppError.Storage.DiskFull.severity)
        assertEquals(ErrorSeverity.INLINE, AppError.Auth.InvalidCredentials.severity)

        assertEquals(ErrorRecovery.FREE_SPACE, AppError.Storage.DiskFull.recovery)
        assertEquals(ErrorRecovery.RETRY, AppError.Storage.CorruptFile.recovery)
        assertEquals(ErrorRecovery.RETRY, AppError.Storage.Interrupted.recovery)
        assertEquals(ErrorRecovery.NONE, AppError.Storage.UnsafeIdentifier.recovery)
    }

    @Test
    fun testFromStorageThrowable() {
        val diskFull = IOException("write failed: ENOSPC (No space left on device)")
        assertEquals(AppError.Storage.DiskFull, diskFull.toStorageAppError())

        val corruptZip = IOException("Downloaded EPUB payload is not a valid ZIP container: EOF")
        assertEquals(AppError.Storage.CorruptFile, corruptZip.toStorageAppError())

        val shaMismatch = IOException("SHA-256 mismatch: expected abc, got def")
        assertEquals(AppError.Storage.CorruptFile, shaMismatch.toStorageAppError())

        val interrupted = IOException("Connection reset by peer")
        assertEquals(AppError.Storage.Interrupted, interrupted.toStorageAppError())

        val unsafe = SecurityException("unsafe identifier detected")
        assertEquals(AppError.Storage.UnsafeIdentifier, unsafe.toStorageAppError())

        val timeout = SocketTimeoutException("Read timed out")
        assertEquals(AppError.Network.Timeout, timeout.toStorageAppError())
    }
}
