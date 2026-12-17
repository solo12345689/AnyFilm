package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MusicDao {
    // Playlists
    @Query("SELECT * FROM music_playlists ORDER BY createdAt DESC")
    fun getAllPlaylists(): Flow<List<MusicPlaylistEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylist(playlist: MusicPlaylistEntity): Long

    @Query("UPDATE music_playlists SET name = :name WHERE id = :playlistId")
    suspend fun renamePlaylist(playlistId: Long, name: String)

    @Query("DELETE FROM music_playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: Long)

    @Query("DELETE FROM music_playlist_tracks WHERE playlistId = :playlistId")
    suspend fun deleteAllTracksFromPlaylist(playlistId: Long)

    // Playlist Tracks
    @Query("SELECT * FROM music_playlist_tracks WHERE playlistId = :playlistId ORDER BY addedAt ASC")
    fun getPlaylistTracks(playlistId: Long): Flow<List<MusicPlaylistTrackEntity>>

    @Query("SELECT * FROM music_playlist_tracks ORDER BY addedAt ASC")
    fun getAllPlaylistTracks(): Flow<List<MusicPlaylistTrackEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrackIntoPlaylist(track: MusicPlaylistTrackEntity)

    @Query("DELETE FROM music_playlist_tracks WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: String)

    @Query("SELECT playlistId FROM music_playlist_tracks WHERE trackId = :trackId")
    fun getPlaylistIdsForTrack(trackId: String): Flow<List<Long>>

    // Liked Tracks
    @Query("SELECT * FROM music_liked_tracks ORDER BY likedAt DESC")
    fun getAllLikedTracks(): Flow<List<MusicLikedTrackEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM music_liked_tracks WHERE trackId = :trackId LIMIT 1)")
    fun isTrackLiked(trackId: String): Flow<Boolean>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun likeTrack(track: MusicLikedTrackEntity)

    @Query("DELETE FROM music_liked_tracks WHERE trackId = :trackId")
    suspend fun unlikeTrack(trackId: String)

    // Listening History
    @Query("SELECT * FROM music_history ORDER BY playedAt DESC LIMIT 50")
    fun getRecentHistory(): Flow<List<MusicHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun recordHistory(entry: MusicHistoryEntity)

    @Query("DELETE FROM music_history WHERE trackId = :trackId")
    suspend fun removeFromHistory(trackId: String)

    @Query("DELETE FROM music_history")
    suspend fun clearHistory()
}
