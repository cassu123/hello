package org.hello.reader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExternalBookRequestTest {
    @Test
    fun `well-formed ids pass and malformed ones are dropped`() {
        assertEquals("b1234567-89ab", ExternalBookRequest.sanitize("b1234567-89ab"))
        assertEquals("local_0123456789ab", ExternalBookRequest.sanitize("local_0123456789ab"))
        for (bad in listOf(null, "", "../../etc", "a/b", "x".repeat(500), "id with space", "<script>")) {
            assertNull("expected null for '$bad'", ExternalBookRequest.sanitize(bad))
        }
    }
}
