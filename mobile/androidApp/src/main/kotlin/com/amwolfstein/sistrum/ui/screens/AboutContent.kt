package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.BuildConfig
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.settings.AppDataUsage
import com.amwolfstein.sistrum.settings.LicenseAssets
import com.amwolfstein.sistrum.settings.LicenseDocument
import com.amwolfstein.sistrum.ui.components.ActionList
import com.amwolfstein.sistrum.ui.components.ActionListContainerStyle
import com.amwolfstein.sistrum.ui.components.ActionListDividerStyle
import com.amwolfstein.sistrum.ui.components.ActionListItem
import com.amwolfstein.sistrum.ui.components.SistrumDialog
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors
import com.amwolfstein.sistrum.ui.theme.LocalSistrumDarkTheme

private const val SistrumGithubUrl = "https://github.com/AMWolfstein/Sistrum"

@Composable
internal fun AboutContent(
    onOpenExternalUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSistrumColors.current
    val isDarkTheme = LocalSistrumDarkTheme.current
    val logoRes =
        if (isDarkTheme) {
            R.drawable.sistrum_about_banner_dark
        } else {
            R.drawable.sistrum_about_banner_light
        }
    val context = LocalContext.current
    var viewedLicense by remember { mutableStateOf<LicenseDocument?>(null) }
    var licenseText by remember { mutableStateOf<String?>(null) }
    var licenseFailed by remember { mutableStateOf(false) }
    val dataSize by produceState<String?>(initialValue = null) {
        value =
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    AppDataUsage.format(context, AppDataUsage.compute(context.applicationContext.dataDir))
                }.getOrNull()
            }
    }
    LaunchedEffect(viewedLicense) {
        val document = viewedLicense ?: return@LaunchedEffect
        licenseText = null
        licenseFailed = false
        licenseText =
            try {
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
        Column {
            Image(
                painter = painterResource(logoRes),
                contentDescription = stringResource(R.string.app_name),
                contentScale = ContentScale.Fit,
                modifier =
                    Modifier
                        .widthIn(max = 420.dp)
                        .fillMaxWidth()
                        .aspectRatio(1912f / 544f)
                        .testTag(if (isDarkTheme) "about.logo.dark" else "about.logo.light"),
            )
            Text(
                text = stringResource(R.string.about_description),
                modifier = Modifier.padding(top = 16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textMuted,
            )
        }
        ActionList(
            items =
                listOf(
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
                        onClick = { onOpenExternalUrl(SistrumGithubUrl) },
                    ),
                    ActionListItem(
                        labelRes = R.string.about_data_usage,
                        trailingContent = {
                            Text(
                                text = dataSize ?: "…",
                                modifier =
                                    Modifier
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
            items =
                LicenseDocument.entries.map { document ->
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
        SistrumDialog(
            title = stringResource(document.labelRes),
            description = "",
            dismissLabel = stringResource(R.string.close),
            onDismiss = { viewedLicense = null },
            content = {
                when {
                    licenseFailed -> {
                        Text(
                            text = stringResource(R.string.about_license_load_failed),
                            color = colors.textMuted,
                        )
                    }

                    licenseText == null -> {
                        Text("\u2026", color = colors.textMuted)
                    }

                    else -> {
                        Text(
                            text = licenseText.orEmpty(),
                            modifier =
                                Modifier
                                    .heightIn(max = 420.dp)
                                    .verticalScroll(rememberScrollState())
                                    .testTag("about.licenseText"),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMain,
                        )
                    }
                }
            },
        )
    }
}
