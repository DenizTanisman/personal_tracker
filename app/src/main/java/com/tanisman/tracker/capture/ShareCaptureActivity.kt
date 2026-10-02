package com.tanisman.tracker.capture

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.core.view.WindowCompat
import com.tanisman.tracker.data.log.Ulid
import com.tanisman.tracker.ui.theme.TrackerTheme
import com.tanisman.tracker.work.WorkScheduler
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * The share target (C1).
 *
 * Runs on a transparent theme so the host app stays visible behind the sheet:
 * capture is an interruption of whatever the user was reading, and covering it
 * makes them lose their place.
 *
 * The whole path — parse, write the event, fsync, finish — has to complete in
 * well under a second and work with the radio off, which is why nothing here
 * touches the network.
 */
@AndroidEntryPoint
class ShareCaptureActivity : ComponentActivity() {

    private val viewModel: CaptureViewModel by viewModels()

    @Inject lateinit var workScheduler: WorkScheduler

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val shared = extractShared(intent)
        try {
            viewModel.start(shared, sharingAppLabel())
        } catch (t: Throwable) {
            // Creating the view model opens the encrypted database. If that is
            // impossible there is nowhere to save to, and a share sheet that
            // vanishes into a crash is worse than one that says so.
            Toast.makeText(this, "Şifreli depolama açılamadı", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        lifecycleScope.launch {
            viewModel.saved.collectLatest { saved ->
                if (saved) {
                    // Enrichment is queued, never awaited: the sheet must
                    // dismiss instantly and the fetch can happen whenever.
                    workScheduler.enqueueEnrichment()
                    Toast.makeText(this@ShareCaptureActivity, "Kaydedildi", Toast.LENGTH_SHORT).show()
                    finish()
                    overridePendingTransition(0, 0)
                }
            }
        }

        // A translucent window is never resized by the IME — Android ignores
        // `adjustResize` for one. So the inset is consumed in Compose instead,
        // and the sheet sits directly above the keyboard rather than being
        // covered by it.
        WindowCompat.setDecorFitsSystemWindows(window, false)

        setContent {
            TrackerTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()
                Box(
                    Modifier
                        .fillMaxSize()
                        .imePadding()
                        .navigationBarsPadding(),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    CaptureSheet(
                        url = state.url,
                        initialWhy = state.prefilledWhy,
                        saving = state.saving,
                        error = state.error,
                        topics = state.topics,
                        subtopicsOf = { state.subtopics[it].orEmpty() },
                        sharedFrom = state.sharedFrom,
                        attachment = state.attachment,
                        alreadySavedWhy = state.alreadySaved?.why,
                        alreadySavedWhen = state.alreadySaved?.createdAt?.take(10),
                        onSave = viewModel::save,
                        onCancel = { finish() },
                    )
                }
            }
        }
    }

    /**
     * The readable name of the app that shared this, e.g. "WhatsApp".
     *
     * `referrer` names the calling package, which the package manager turns
     * into the label the user sees. It is the one piece of context that is free
     * to collect and impossible to reconstruct afterwards — three weeks later
     * nothing on the item says where it arrived from.
     */
    private fun sharingAppLabel(): String? = runCatching {
        val pkg = referrer?.host ?: return@runCatching null
        val pm = packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrNull()

    /**
     * Share sheets deliver wildly different payloads: a bare URL from Chrome, a
     * title plus URL from YouTube, a caption plus URL from Instagram. The
     * parsing lives in [SharedText] so it can be tested against all of them.
     */
    private fun extractShared(intent: Intent?): SharedPayload {
        if (intent == null) return SharedPayload(null, "")
        val text = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            else -> intent.dataString.orEmpty()
        }
        val parsed = SharedText.parse(text, intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty())
        return parsed.copy(attachment = keepSharedImage(intent))
    }

    /**
     * Copy a shared image into the app's own storage, now.
     *
     * The URI in the intent is a grant that lasts as long as this activity
     * does, so there is no later: either the bytes are copied here or the
     * picture is gone. Failure is silent on purpose — a screenshot that could
     * not be copied must not take the note down with it, and the sheet is
     * already open by the time this runs.
     */
    private fun keepSharedImage(intent: Intent): String? {
        if (intent.action != Intent.ACTION_SEND) return null
        @Suppress("DEPRECATION")
        val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            ?: return null
        val mime = intent.type ?: contentResolver.getType(uri)
        if (!SharedImage.isImage(mime)) return null

        return runCatching {
            val dir = File(filesDir, SharedImage.DIR).apply { mkdirs() }
            val name = "${Ulid.generate()}.${SharedImage.extensionFor(mime)}"
            contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "shared image had no stream" }
                FileOutputStream(File(dir, name)).use { output -> input.copyTo(output) }
            }
            "${SharedImage.DIR}/$name"
        }.getOrNull()
    }
}

data class SharedPayload(
    val url: String?,
    val why: String,
    /**
     * Where a shared image was copied to, relative to the files directory.
     * Null when nothing but text arrived, which is the ordinary case.
     */
    val attachment: String? = null,
)
