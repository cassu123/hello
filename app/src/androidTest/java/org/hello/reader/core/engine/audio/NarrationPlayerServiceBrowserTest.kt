package org.hello.reader.core.engine.audio

import android.content.ComponentName
import android.media.browse.MediaBrowser
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NarrationPlayerServiceBrowserTest {

    @Test(timeout = 30_000)
    fun testRootBrowseReturnsCategoryIds() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val component = ComponentName(context, NarrationPlayerService::class.java)

        val connectedLatch = CountDownLatch(1)
        val childrenLatch = CountDownLatch(1)
        val childrenIds = mutableListOf<String>()
        var connectionFailed = false
        var loadFailed = false

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var mediaBrowser: MediaBrowser? = null

        instrumentation.runOnMainSync {
            val connectionCallback = object : MediaBrowser.ConnectionCallback() {
                override fun onConnected() {
                    connectedLatch.countDown()
                }

                override fun onConnectionFailed() {
                    connectionFailed = true
                    connectedLatch.countDown()
                }
            }

            mediaBrowser = MediaBrowser(context, component, connectionCallback, null)
            mediaBrowser?.connect()
        }

        assertTrue("MediaBrowser should connect within 10s", connectedLatch.await(10, TimeUnit.SECONDS))
        assertTrue("MediaBrowser connection should not fail", !connectionFailed)

        val browser = mediaBrowser!!
        val rootId = browser.root

        instrumentation.runOnMainSync {
            browser.subscribe(rootId, object : MediaBrowser.SubscriptionCallback() {
                override fun onChildrenLoaded(
                    parentId: String,
                    children: MutableList<MediaBrowser.MediaItem>,
                ) {
                    childrenIds.addAll(children.mapNotNull { it.mediaId })
                    childrenLatch.countDown()
                }

                override fun onError(parentId: String) {
                    loadFailed = true
                    childrenLatch.countDown()
                }
            })
        }

        val loaded = childrenLatch.await(10, TimeUnit.SECONDS)

        instrumentation.runOnMainSync {
            try {
                browser.unsubscribe(rootId)
                browser.disconnect()
            } catch (_: Throwable) {
            }
        }

        assertTrue("Children should load within 10s", loaded)
        assertTrue("Children loading should not fail", !loadFailed)
        assertEquals(
            listOf(
                MediaLibraryTreeBuilder.CATEGORY_CONTINUE_LISTENING,
                MediaLibraryTreeBuilder.CATEGORY_DOWNLOADED,
                MediaLibraryTreeBuilder.CATEGORY_RECENT,
            ),
            childrenIds,
        )
    }

    @Test
    fun su6UntrustedCommandsHaveNoLibraryBrowsingButKeepSkip() {
        val untrusted = NarrationPlayerService.buildUntrustedSessionCommands()
        val full = NarrationPlayerService.buildSessionCommands()
        for (code in listOf(
            androidx.media3.session.SessionCommand.COMMAND_CODE_LIBRARY_GET_LIBRARY_ROOT,
            androidx.media3.session.SessionCommand.COMMAND_CODE_LIBRARY_GET_CHILDREN,
            androidx.media3.session.SessionCommand.COMMAND_CODE_LIBRARY_GET_ITEM,
            androidx.media3.session.SessionCommand.COMMAND_CODE_LIBRARY_SEARCH,
            androidx.media3.session.SessionCommand.COMMAND_CODE_LIBRARY_SUBSCRIBE,
        )) {
            org.junit.Assert.assertFalse("untrusted must not have library command $code", untrusted.contains(code))
            assertTrue("trusted keeps library command $code", full.contains(code))
        }
        assertTrue(untrusted.contains(NarrationPlayerService.COMMAND_REWIND_30))
        assertTrue(untrusted.contains(NarrationPlayerService.COMMAND_FORWARD_30))
    }
}
