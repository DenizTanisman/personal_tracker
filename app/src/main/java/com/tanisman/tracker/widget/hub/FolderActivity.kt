package com.tanisman.tracker.widget.hub

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tanisman.tracker.ui.theme.TrackerTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch

/**
 * A folder of apps, drawn over the launcher (contract §6.3).
 *
 * A widget cannot draw a dialog — `RemoteViews` has no popup — so a transparent
 * themed activity stands in. It is `exported="false"` and only ever started
 * from this app's own `PendingIntent`: an exported folder would let any app on
 * the phone ask this one to show an arbitrary list and launch from it.
 *
 * Nine tiles to a page. A tenth app makes a second page rather than a smaller
 * grid, because shrinking the tiles to fit is how a folder becomes unusable one
 * app at a time.
 */
@AndroidEntryPoint
class FolderActivity : androidx.activity.ComponentActivity() {

    @Inject lateinit var layouts: com.tanisman.tracker.data.repo.WidgetLayoutRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val categoryId = intent.getStringExtra(EXTRA_CATEGORY)

        setContent {
            var packages by remember { mutableStateOf<List<Entry>>(emptyList()) }
            var title by remember { mutableStateOf("") }
            val scope = rememberCoroutineScope()

            LaunchedEffect(categoryId) {
                scope.launch {
                    // Read once: the folder is a moment, not a screen that has
                    // to follow edits made while it is open.
                    val all = layouts.categoriesOnce()
                    val match = all.firstOrNull { row -> row.id == categoryId }
                    title = match?.title.orEmpty()
                    packages = match?.packageList.orEmpty().map { name: String ->
                        Entry(
                            packageName = name,
                            label = runCatching {
                                packageManager.getApplicationLabel(
                                    packageManager.getApplicationInfo(name, 0),
                                ).toString()
                            }.getOrDefault(name.substringAfterLast('.')),
                        )
                    }
                }
            }

            TrackerTheme {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.55f))
                        .clickable { finish() },
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.padding(24.dp).fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(20.dp)) {
                            Text(title, style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(12.dp))
                            if (packages.isEmpty()) {
                                Text(
                                    "Bu kategoride uygulama yok.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.heightIn(max = 420.dp),
                            ) {
                                items(packages, key = { it.packageName }) { app ->
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                DeepLinkResolver.launchPackage(
                                                    this@FolderActivity,
                                                    app.packageName,
                                                )
                                                finish()
                                            }
                                            .padding(vertical = 10.dp),
                                    ) {
                                        Text(
                                            app.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            textAlign = TextAlign.Center,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private data class Entry(val packageName: String, val label: String)

    companion object {
        const val EXTRA_CATEGORY = "category"

        fun intentFor(context: android.content.Context, categoryId: String): Intent =
            Intent(context, FolderActivity::class.java)
                .putExtra(EXTRA_CATEGORY, categoryId)
    }
}
