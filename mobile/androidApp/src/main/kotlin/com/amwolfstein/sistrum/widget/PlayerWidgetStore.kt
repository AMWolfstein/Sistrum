package com.amwolfstein.sistrum.widget

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.amwolfstein.sistrum.player.RepeatMode
import com.amwolfstein.sistrum.settings.emptyOnReadFailure
import com.amwolfstein.sistrum.settings.savePreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.WeakHashMap

private val widgetDataStores = WeakHashMap<Context, DataStore<Preferences>>()

/**
 * One widget store per application instance. Production has a single
 * Application; tests create a new one per test, so stored preferences and
 * writers from an earlier test cannot leak into the next test.
 */
internal val Context.playerWidgetDataStore: DataStore<Preferences>
    get() {
        val application = applicationContext
        return synchronized(widgetDataStores) {
            widgetDataStores.getOrPut(application) {
                val file = application.preferencesDataStoreFile("player_widget")
                PreferenceDataStoreFactory.create(
                    scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
                    produceFile = { file },
                )
            }
        }
    }

private val EnabledKey = booleanPreferencesKey("enabled")
private val ThemeKey = stringPreferencesKey("theme")
private val TrackIdKey = stringPreferencesKey("track_id")
private val TitleKey = stringPreferencesKey("title")
private val ArtistKey = stringPreferencesKey("artist")
private val ArtworkKey = stringPreferencesKey("artwork_path")
private val FavoriteKey = booleanPreferencesKey("favorite")
private val PlayingKey = booleanPreferencesKey("playing")
private val PositionKey = longPreferencesKey("position_ms")
private val DurationKey = longPreferencesKey("duration_ms")
private val ShuffleKey = booleanPreferencesKey("shuffle")
private val RepeatKey = stringPreferencesKey("repeat")

internal data class PlayerWidgetSettings(
    val enabled: Boolean = true,
    val theme: PlayerWidgetTheme = PlayerWidgetTheme.System,
)

internal class PlayerWidgetStore(
    context: Context,
    private val store: DataStore<Preferences> = context.applicationContext.playerWidgetDataStore,
) {
    private val data = store.data.emptyOnReadFailure()

    val settings: Flow<PlayerWidgetSettings> =
        data
            .map {
                PlayerWidgetSettings(it[EnabledKey] ?: true, PlayerWidgetTheme.fromStorage(it[ThemeKey]))
            }.distinctUntilChanged()

    val snapshot: Flow<PlayerWidgetSnapshot> =
        data.map {
            PlayerWidgetSnapshot(
                trackId = it[TrackIdKey],
                title = it[TitleKey].orEmpty(),
                artist = it[ArtistKey].orEmpty(),
                artworkPath = it[ArtworkKey],
                favorite = it[FavoriteKey] ?: false,
                playing = it[PlayingKey] ?: false,
                positionMs = it[PositionKey] ?: 0L,
                durationMs = it[DurationKey] ?: 0L,
                shuffle = it[ShuffleKey] ?: false,
                repeat = RepeatMode.entries.firstOrNull { mode -> mode.name == it[RepeatKey] } ?: RepeatMode.Off,
            )
        }

    suspend fun setEnabled(enabled: Boolean): Boolean = savePreference { store.edit { it[EnabledKey] = enabled } }

    suspend fun setTheme(theme: PlayerWidgetTheme): Boolean = savePreference { store.edit { it[ThemeKey] = theme.storageValue } }

    suspend fun save(snapshot: PlayerWidgetSnapshot): Boolean =
        savePreference {
            store.edit {
                val trackId = snapshot.trackId
                if (trackId == null) it.remove(TrackIdKey) else it[TrackIdKey] = trackId
                val artwork = snapshot.artworkPath
                if (artwork == null) it.remove(ArtworkKey) else it[ArtworkKey] = artwork
                it[TitleKey] = snapshot.title
                it[ArtistKey] = snapshot.artist
                it[FavoriteKey] = snapshot.favorite
                it[PlayingKey] = snapshot.playing
                it[PositionKey] = snapshot.positionMs
                it[DurationKey] = snapshot.durationMs
                it[ShuffleKey] = snapshot.shuffle
                it[RepeatKey] = snapshot.repeat.name
            }
        }
}
