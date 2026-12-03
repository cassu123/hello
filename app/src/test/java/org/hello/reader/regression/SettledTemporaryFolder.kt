package org.hello.reader.regression

import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.hello.reader.core.util.ReaderCacheUtils
import org.junit.rules.TemporaryFolder

/**
 * A [TemporaryFolder] for tests that cache books. The cache is written in the background, and a
 * write landing during cleanup leaves the whole folder, big books included, behind in /tmp.
 */
class SettledTemporaryFolder : TemporaryFolder() {

    override fun after() {
        try {
            runBlocking {
                withTimeout(30_000) { ReaderCacheUtils.writeScope.coroutineContext.job.children.toList().joinAll() }
            }
        } finally {
            super.after()
        }
    }
}
