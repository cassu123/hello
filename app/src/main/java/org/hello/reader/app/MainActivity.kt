package org.hello.reader.app

import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.hello.reader.R
import org.hello.reader.core.engine.audio.VoiceSearchPlayback
import org.hello.reader.core.util.HardwareKeyDispatcher
import org.hello.reader.ui.components.SystemBarIconsHost
import org.hello.reader.ui.theme.HelloTheme

class MainActivity : ComponentActivity() {

    private val mainViewModel: MainViewModel by viewModels { MainViewModel.Factory }
    private val pendingOpenBookId = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as HelloApplication).container
        if (savedInstanceState == null) {
            pendingOpenBookId.value = ExternalBookRequest.sanitize(intent?.getStringExtra(EXTRA_OPEN_BOOK_ID))
            handlePlayFromSearch(intent)
        }

        setContent {
            val settings by container.readerPreferencesRepository.settings.collectAsStateWithLifecycle(initialValue = org.hello.reader.core.model.ReaderSettings())
            val openBookId by pendingOpenBookId.collectAsStateWithLifecycle()
            HelloTheme(readerSettings = settings, useReaderTheme = settings.appUsesReaderTheme) {
                SystemBarIconsHost {
                    Surface(Modifier.fillMaxSize()) {
                        val startState by mainViewModel.startState.collectAsStateWithLifecycle()
                        when (startState) {
                            MainViewModel.StartState.Loading -> Box(Modifier.fillMaxSize()) {
                                CircularProgressIndicator(Modifier.align(Alignment.Center))
                            }
                            MainViewModel.StartState.Ready -> HelloNavHost(
                                vault = container.vault,
                                authExpired = container.authExpired,
                                initialBookId = openBookId,
                                onBookOpened = {
                                    pendingOpenBookId.value = null
                                    intent?.removeExtra(EXTRA_OPEN_BOOK_ID)
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        ExternalBookRequest.sanitize(intent.getStringExtra(EXTRA_OPEN_BOOK_ID))?.let { bookId ->
            pendingOpenBookId.value = bookId
        }
        handlePlayFromSearch(intent)
    }

    /**
     * `MEDIA_PLAY_FROM_SEARCH` ("play <book> on Hello" from Assistant or the launcher). Any app can
     * send it, so the query and extras are cleaned ([VoiceSearchPlayback.queryFrom]), matched only
     * against the active library, and nothing is sent back. The book plays in the background with
     * the mini player; the screen the reader was on doesn't change.
     */
    private fun handlePlayFromSearch(intent: Intent?) {
        if (intent?.action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return
        // Reopening the app from Recents redelivers the old intent: don't play the search again.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val query = VoiceSearchPlayback.queryFrom(
            rawQuery = runCatching { intent.getStringExtra(SearchManager.QUERY) }.getOrNull(),
            extras = runCatching { intent.extras }.getOrNull(),
        )
        // Mark it handled, so the activity being recreated doesn't play it a second time.
        intent.action = Intent.ACTION_MAIN
        val appContext = applicationContext
        val container = (application as HelloApplication).container
        container.applicationScope.launch {
            val played = try {
                VoiceSearchPlayback.playInApp(appContext, container, query)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                org.hello.reader.core.util.AppLog.w(TAG, "Couldn't play from search", e)
                false
            }
            if (!played) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(appContext, R.string.voice_search_no_match, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (HardwareKeyDispatcher.onKeyDown(keyCode)) {
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    companion object {
        const val EXTRA_OPEN_BOOK_ID = "org.hello.reader.extra.OPEN_BOOK_ID"
        private const val TAG = "MainActivity"
    }
}
