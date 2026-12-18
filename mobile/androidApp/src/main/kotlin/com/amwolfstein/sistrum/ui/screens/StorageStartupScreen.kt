package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.storage.BootstrapStatus

/**
 * Blocking startup surface: the main UI is never composed until storage is
 * ready, and a failure keeps the previous database untouched with a retry.
 */
@Composable
internal fun StorageStartupScreen(
    status: BootstrapStatus,
    onRetry: () -> Unit,
) {
    val failed = status as? BootstrapStatus.Failed
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(32.dp)
                .testTag(if (failed == null) "storage.loading" else "storage.failed"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        if (failed == null) {
            CircularProgressIndicator()
            Text(
                text = stringResource(R.string.storage_loading),
                style = MaterialTheme.typography.bodyLarge,
            )
        } else {
            Text(
                text = stringResource(R.string.storage_failed_title),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.storage_recovery),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
            Text(
                text = failed.message,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
            )
            Button(
                onClick = onRetry,
                modifier = Modifier.testTag("storage.retry"),
            ) {
                Text(stringResource(R.string.storage_retry))
            }
        }
    }
}
