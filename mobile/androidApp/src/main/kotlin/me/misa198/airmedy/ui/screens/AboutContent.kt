package me.misa198.airmedy.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.misa198.airmedy.BuildConfig
import me.misa198.airmedy.R
import me.misa198.airmedy.settings.AppDataUsage
import me.misa198.airmedy.settings.LicenseAssets
import me.misa198.airmedy.settings.LicenseDocument
import me.misa198.airmedy.ui.components.ActionList
import me.misa198.airmedy.ui.components.ActionListContainerStyle
import me.misa198.airmedy.ui.components.ActionListDividerStyle
import me.misa198.airmedy.ui.components.ActionListItem
import me.misa198.airmedy.ui.components.AirmedyDialog
import me.misa198.airmedy.ui.components.HeroCard
import me.misa198.airmedy.ui.components.IconTile
import me.misa198.airmedy.ui.theme.LocalAirmedyColors

private const val AirmedyGithubUrl = "https://github.com/misa198/airmedy"
private const val AirmedySponsorUrl = "https://airmedy.pages.dev/sponsor"

@Composable
internal fun AboutContent(
    onOpenExternalUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalAirmedyColors.current
    val context = LocalContext.current
    var viewedLicense by remember { mutableStateOf<LicenseDocument?>(null) }
    var licenseText by remember { mutableStateOf<String?>(null) }
    var licenseFailed by remember { mutableStateOf(false) }
    val dataSize by produceState<String?>(initialValue = null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                AppDataUsage.format(context, AppDataUsage.compute(context.applicationContext.dataDir))
            }.getOrNull()
        }
    }
    LaunchedEffect(viewedLicense) {
        val document = viewedLicense ?: return@LaunchedEffect
        licenseText = null
        licenseFailed = false
        licenseText = try {
            LicenseAssets.read(context, document)
        } catch (_: Exception) {
            licenseFailed = true
            null
        }
    }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsSectionSpacing),
    ) {
        HeroCard(
            title = stringResource(R.string.app_name),
            description = stringResource(R.string.about_description),
        ) {
            IconTile(tint = colors.primary, size = 64.dp) {
                Image(
                    painter = painterResource(R.drawable.airmedy_about_app_icon),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        ActionList(
            items = listOf(
                ActionListItem(
                    labelRes = R.string.about_version,
                    trailingContent = {
                        Text(
                            text = BuildConfig.VERSION_NAME,
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.textMuted,
                        )
                    },
                ),
                ActionListItem(
                    labelRes = R.string.about_github,
                    onClick = { onOpenExternalUrl(AirmedyGithubUrl) },
                ),
                ActionListItem(
                    labelRes = R.string.about_sponsor,
                    onClick = { onOpenExternalUrl(AirmedySponsorUrl) },
                ),
                ActionListItem(
                    labelRes = R.string.about_data_usage,
                    trailingContent = {
                        Text(
                            text = dataSize ?: "…",
                            modifier = Modifier
                                .testTag("about.dataSize")
                                .semantics { contentDescription = "about.dataSize" },
                            color = colors.textMuted,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    },
                ),
                ActionListItem(
                    labelRes = R.string.about_storage_settings,
                    onClick = {
                        runCatching {
                            context.startActivity(AppDataUsage.storageSettingsIntent(context))
                        }
                    },
                ),
            ),
            containerStyle = ActionListContainerStyle.Card,
            dividerStyle = ActionListDividerStyle.FullWidth,
        )
        ActionList(
            items = LicenseDocument.entries.map { document ->
                ActionListItem(
                    labelRes = document.labelRes,
                    onClick = { viewedLicense = document },
                )
            },
            containerStyle = ActionListContainerStyle.Card,
            dividerStyle = ActionListDividerStyle.FullWidth,
        )
    }
    viewedLicense?.let { document ->
        AirmedyDialog(
            title = stringResource(document.labelRes),
            description = "",
            dismissLabel = stringResource(R.string.close),
            onDismiss = { viewedLicense = null },
            content = {
                when {
                    licenseFailed -> Text(
                        text = stringResource(R.string.about_license_load_failed),
                        color = colors.textMuted,
                    )
                    licenseText == null -> Text("\u2026", color = colors.textMuted)
                    else -> Text(
                        text = licenseText.orEmpty(),
                        modifier = Modifier
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState())
                            .testTag("about.licenseText"),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMain,
                    )
                }
            },
        )
    }
}
