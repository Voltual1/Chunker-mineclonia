// Copyright (C) 2025 Voltual
// 本程序是自由软件：你可以根据自由软件基金会发布的 GNU 通用公共许可证第3版
// （或任意更新的版本）的条款重新分发和/或修改它。
// 本程序是基于希望它有用而分发的，但没有任何担保；甚至没有适销性或特定用途适用性的隐含担保。
// 有关更多细节，请参阅 GNU 通用公共许可证。
//
// 你应该已经收到了一份 GNU 通用公共许可证的副本
// 如果没有，请查阅 <http://www.gnu.org/licenses/>.
package me.voltual.vb.core.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Update
import kotlinx.coroutines.flow.Flow
import me.voltual.vb.core.database.entity.ArtifactEntity

@Dao
interface ArtifactDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(artifact: ArtifactEntity)

    @Update
    suspend fun update(artifact: ArtifactEntity)

    @Query("SELECT * FROM artifacts WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ArtifactEntity?

    @Query("SELECT * FROM artifacts WHERE id = :id LIMIT 1")
    fun observeById(id: String): Flow<ArtifactEntity?>

    @Query("SELECT * FROM artifacts ORDER BY isPinned DESC, updatedAt DESC")
    fun observeAll(): Flow<List<ArtifactEntity>>

    @Query("SELECT * FROM artifacts WHERE status = :status ORDER BY isPinned DESC, updatedAt DESC")
    fun observeByStatus(status: String): Flow<List<ArtifactEntity>>

    @Query("UPDATE artifacts SET status = :status, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateStatus(id: String, status: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE artifacts SET revision = revision + 1, byteSize = :byteSize, status = :status, updatedAt = :updatedAt WHERE id = :id")
    suspend fun bumpRevision(id: String, byteSize: Long, status: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE artifacts SET status = :newStatus, updatedAt = :updatedAt WHERE status = :oldStatus")
    suspend fun replaceStatus(oldStatus: String, newStatus: String, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM artifacts WHERE id = :id")
    suspend fun deleteById(id: String)
}