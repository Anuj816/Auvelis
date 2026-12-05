package com.anuj.obsidian.data.local

import androidx.room.*
import com.anuj.obsidian.data.model.ExtensionItem
import kotlinx.coroutines.flow.Flow

@Dao
interface ExtensionDao {
    @Query("SELECT * FROM extensions ORDER BY isOfficial DESC, name ASC")
    fun getAllExtensions(): Flow<List<ExtensionItem>>

    @Query("SELECT * FROM extensions ORDER BY isOfficial DESC, name ASC")
    suspend fun getAllExtensionsDirect(): List<ExtensionItem>

    @Query("SELECT * FROM extensions WHERE isEnabled = 1 AND isInstalled = 1")
    fun getEnabledExtensions(): Flow<List<ExtensionItem>>

    @Query("SELECT * FROM extensions WHERE isEnabled = 1 AND isInstalled = 1")
    suspend fun getEnabledExtensionsDirect(): List<ExtensionItem>

    @Query("SELECT * FROM extensions WHERE id = :id LIMIT 1")
    suspend fun getExtensionById(id: String): ExtensionItem?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExtension(extension: ExtensionItem)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(extensions: List<ExtensionItem>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExtensions(extensions: List<ExtensionItem>)

    @Update
    suspend fun updateExtension(extension: ExtensionItem)

    @Update
    suspend fun updateExtensions(extensions: List<ExtensionItem>)

    @Delete
    suspend fun deleteExtension(extension: ExtensionItem)

    @Query("UPDATE extensions SET isEnabled = :enabled WHERE id = :id")
    suspend fun setExtensionEnabled(id: String, enabled: Boolean)

    @Query("DELETE FROM extensions WHERE id NOT IN (:allowedIds) AND isOfficial = 1")
    suspend fun pruneExtensions(allowedIds: List<String>)
}
