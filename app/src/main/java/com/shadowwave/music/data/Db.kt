package com.shadowwave.music.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

/**
 * Room index for downloads / liked / playlists — the "small DB" pattern:
 * sessions and metadata persist across process death; progress is streamed
 * to the UI as Flows, never polled.
 */

@Entity(tableName = "downloads", primaryKeys = ["contextId", "trackId"])
data class DownloadEntity(
    val contextId: String,
    val trackId: String,
    val state: String, // DownloadState.name
    val progress: Float = 0f,
    val filePath: String? = null,
    val sizeBytes: Long = 0L,
    val downloadedAtMs: Long = 0L,
    val leaseDays: Int = 30,
    val quality: String = "Normal"
)

@Entity(tableName = "liked")
data class LikedEntity(
    @PrimaryKey val trackId: String,
    val likedAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "user_playlists")
data class UserPlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "user_playlist_tracks", primaryKeys = ["playlistId", "trackId"])
data class UserPlaylistTrackEntity(
    val playlistId: Long,
    val trackId: String,
    val position: Int = 0
)

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE contextId = :contextId")
    suspend fun forContext(contextId: String): List<DownloadEntity>

    @Query("SELECT * FROM downloads")
    suspend fun getAll(): List<DownloadEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadEntity)

    @Query(
        "UPDATE downloads SET state = :state, progress = :progress " +
            "WHERE contextId = :contextId AND trackId = :trackId"
    )
    suspend fun updateProgress(contextId: String, trackId: String, state: String, progress: Float)

    @Query(
        "UPDATE downloads SET state = :state, progress = 1.0, filePath = :path, " +
            "sizeBytes = :size, downloadedAtMs = :at " +
            "WHERE contextId = :contextId AND trackId = :trackId"
    )
    suspend fun markDownloaded(
        contextId: String, trackId: String, state: String, path: String, size: Long, at: Long
    )

    @Query("DELETE FROM downloads WHERE contextId = :contextId")
    suspend fun deleteContext(contextId: String)

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM downloads WHERE state = 'DOWNLOADED'")
    fun observeDownloadedBytes(): Flow<Long>
}

@Dao
interface LibraryDao {
    @Query("SELECT trackId FROM liked ORDER BY likedAtMs DESC")
    fun observeLiked(): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun like(entity: LikedEntity)

    @Query("DELETE FROM liked WHERE trackId = :trackId")
    suspend fun unlike(trackId: String)

    @Query("SELECT * FROM user_playlists ORDER BY createdAtMs DESC")
    fun observePlaylists(): Flow<List<UserPlaylistEntity>>

    @Insert
    suspend fun createPlaylist(entity: UserPlaylistEntity): Long

    @Query("SELECT trackId FROM user_playlist_tracks WHERE playlistId = :playlistId ORDER BY position")
    fun observePlaylistTracks(playlistId: Long): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addToPlaylist(entity: UserPlaylistTrackEntity)

    @Query("DELETE FROM user_playlist_tracks WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun removeFromPlaylist(playlistId: Long, trackId: String)
}

@Entity(tableName = "imported_tracks")
data class ImportedTrackEntity(
    @PrimaryKey val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationLabel: String,
    val streamUrl: String,
    val artSeed: Int,
    val artworkUrl: String?,
    val source: String,
    val remoteId: String?,
    val importedAtMs: Long = System.currentTimeMillis()
)

fun ImportedTrackEntity.toTrack(): Track = Track(
    id = id,
    title = title,
    artist = artist,
    album = album,
    durationLabel = durationLabel,
    streamUrl = streamUrl,
    artSeed = artSeed,
    artworkUrl = artworkUrl,
    source = source,
    remoteId = remoteId
)

fun Track.toImportedEntity(): ImportedTrackEntity = ImportedTrackEntity(
    id = id,
    title = title,
    artist = artist,
    album = album,
    durationLabel = durationLabel,
    streamUrl = streamUrl,
    artSeed = artSeed,
    artworkUrl = artworkUrl,
    source = source,
    remoteId = remoteId
)

@Dao
interface ImportedTrackDao {
    @Query("SELECT * FROM imported_tracks ORDER BY importedAtMs DESC")
    fun observeAll(): Flow<List<ImportedTrackEntity>>

    @Query("SELECT * FROM imported_tracks")
    suspend fun getAll(): List<ImportedTrackEntity>

    @Query("SELECT * FROM imported_tracks WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ImportedTrackEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<ImportedTrackEntity>)

    @Query("DELETE FROM imported_tracks WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM imported_tracks WHERE source IN (:sources)")
    suspend fun deleteBySources(sources: List<String>)

    @Query("DELETE FROM imported_tracks")
    suspend fun clearAll()
}

@Database(
    entities = [
        DownloadEntity::class,
        LikedEntity::class,
        UserPlaylistEntity::class,
        UserPlaylistTrackEntity::class,
        ImportedTrackEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class ShadowWaveDb : RoomDatabase() {
    abstract fun downloads(): DownloadDao
    abstract fun library(): LibraryDao
    abstract fun importedTracks(): ImportedTrackDao

    companion object {
        @Volatile private var instance: ShadowWaveDb? = null

        private val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `imported_tracks` (
                        `id` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `artist` TEXT NOT NULL,
                        `album` TEXT NOT NULL,
                        `durationLabel` TEXT NOT NULL,
                        `streamUrl` TEXT NOT NULL,
                        `artSeed` INTEGER NOT NULL,
                        `artworkUrl` TEXT,
                        `source` TEXT NOT NULL,
                        `remoteId` TEXT,
                        `importedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        fun get(context: Context): ShadowWaveDb =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    ShadowWaveDb::class.java,
                    "shadowwave.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { instance = it }
            }
    }
}
