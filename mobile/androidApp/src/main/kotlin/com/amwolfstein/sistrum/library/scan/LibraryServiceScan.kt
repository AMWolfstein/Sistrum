package com.amwolfstein.sistrum.library.scan
import com.amwolfstein.sistrum.domain.ArtworkCache
import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.metadata.MetadataExtractor
import com.amwolfstein.sistrum.library.metadata.MetadataImporter
import com.amwolfstein.sistrum.library.metadata.ScanFile
import com.amwolfstein.sistrum.library.scan.LibraryService.Companion.MetadataVersion
import com.amwolfstein.sistrum.library.scan.LibraryService.Parsed
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.LocalLibraryState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration.Companion.seconds

internal suspend fun LibraryService.run(
    folders: List<AccessibleFolder>,
    fullSync: Boolean,
) {
    val settings = _snapshot.value.settings
    val priorCount = _snapshot.value.count
    val force = (state?.metadataVersion ?: 0) < MetadataVersion
    try {
        for (original in folders) {
            currentCoroutineContext().ensureActive()
            try {
                var folder = original
                files.refreshedBookmark(folder)?.let { bookmark ->
                    repository.updateBookmark(folder.id, bookmark)
                    folder = folder.copy(bookmark = bookmark)
                }
                val selected = folder
                files.withAccess(selected) {
                    scanFolder(selected, settings, force)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                report(error, original.path)
            }
        }
        currentCoroutineContext().ensureActive()
        if (fullSync && state?.appliedSignature != settings.signature()) {
            setPhase(LibraryPhase.Splitting)
            val tracks = repository.tracks(root = null)
            _snapshot.update {
                it.copy(total = tracks.size, current = 0, revision = it.revision + 1)
            }
            for (metadata in tracks) {
                currentCoroutineContext().ensureActive()
                repository.persist(LibraryPolicy.build(metadata, settings, identity))
                _snapshot.update { snapshot ->
                    val current = snapshot.current + 1
                    snapshot.copy(
                        current = current,
                        path = metadata.track.path,
                        revision = if (current % 32 == 0) snapshot.revision + 1 else snapshot.revision,
                    )
                }
            }
            repository.applySyncState(signature = settings.signature(), metadataVersion = null)
        }
        if (_snapshot.value.failed == 0) {
            repository.applySyncState(
                signature = if (priorCount == 0) settings.signature() else null,
                metadataVersion = if (fullSync) MetadataVersion else null,
            )
        }
        currentCoroutineContext().ensureActive()
        artwork.cleanup { repository.artworkKeys() }
        onChanged()
        refresh()
        setPhase(LibraryPhase.Complete)
    } catch (cancelled: CancellationException) {
        setPhase(LibraryPhase.Cancelled)
        withContext(NonCancellable) { runCatching { refresh() } }
    } catch (error: Throwable) {
        report(error, _snapshot.value.path)
        setPhase(LibraryPhase.Failed)
    } finally {
        finishBusy()
    }
}

internal suspend fun LibraryService.notifyTracksDeleted(ids: Set<String>) {
    if (ids.isEmpty()) return
    // The deletion is already committed, even if the scan was just cancelled.
    withContext(NonCancellable) { onTracksDeleted(ids) }
}
