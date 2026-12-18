package com.amwolfstein.sistrum.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.logging.SistrumLog
import kotlinx.coroutines.CancellationException

/** The read behind one opening of a context menu: pending, [ids] or [failed]. */
internal class MenuTrackIds(
    val ids: List<String>?,
    val failed: Boolean,
    val retry: () -> Unit,
)

/**
 * The tracks a context menu acts on, read each time it opens. Every opening and
 * retry starts empty, so the menu never acts on an earlier read. Closing the
 * menu cancels a read that is still running.
 */
@Composable
internal fun rememberMenuTrackIds(
    open: Boolean,
    load: suspend () -> List<String>,
): MenuTrackIds {
    var attempt by remember { mutableIntStateOf(0) }
    // Counted per opening, so a closing menu keeps what it shows while it fades out.
    val openings = remember { IntArray(1) }
    val opening = remember(open) { if (open) ++openings[0] else openings[0] }
    val read = remember(opening, attempt) { mutableStateOf<Result<List<String>>?>(null) }
    LaunchedEffect(open, read) {
        if (!open) return@LaunchedEffect
        read.value =
            try {
                Result.success(load())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                SistrumLog.w("LocalLibrary", "Reading menu tracks failed: ${error.javaClass.simpleName}")
                Result.failure(error)
            }
    }
    return MenuTrackIds(read.value?.getOrNull(), read.value?.isFailure == true) { attempt++ }
}

/**
 * What a menu shows instead of its actions while its tracks are being read or
 * after that failed; null once they are there. A tap outside closes it.
 */
@Composable
internal fun menuReadEntries(tracks: MenuTrackIds): List<ContextActionMenuEntry>? =
    when {
        tracks.failed -> {
            listOf(
                ContextActionMenuEntry.Action(stringResource(R.string.library_phase_failed), MaterialSymbols.Info, enabled = false) {},
                ContextActionMenuEntry.Action(stringResource(R.string.storage_retry), MaterialSymbols.Refresh, onClick = tracks.retry),
            )
        }

        tracks.ids == null -> {
            listOf(
                ContextActionMenuEntry.Action(stringResource(R.string.library_menu_loading), MaterialSymbols.Sync, enabled = false) {},
            )
        }

        else -> {
            null
        }
    }
