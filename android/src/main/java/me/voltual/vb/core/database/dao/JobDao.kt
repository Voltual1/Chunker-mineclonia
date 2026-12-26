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
import me.voltual.vb.core.database.entity.JobEntity

@Dao
interface JobDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(job: JobEntity)

    @Update
    suspend fun update(job: JobEntity)

    @Query("SELECT * FROM jobs WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): JobEntity?

    @Query("SELECT * FROM jobs WHERE id = :id LIMIT 1")
    fun observeById(id: String): Flow<JobEntity?>

    @Query("SELECT * FROM jobs ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<JobEntity>>

    @Query("SELECT * FROM jobs WHERE state IN ('QUEUED', 'RUNNING', 'PAUSED_CHECKPOINT') ORDER BY createdAt ASC")
    fun observeActiveJobs(): Flow<List<JobEntity>>

    @Query("UPDATE jobs SET state = :state, progress = :progress, stageLabel = :stageLabel, startedAt = COALESCE(startedAt, :now) WHERE id = :id")
    suspend fun updateProgress(
        id: String,
        state: String,
        progress: Float,
        stageLabel: String,
        now: Long = System.currentTimeMillis()
    )

    @Query("UPDATE jobs SET state = :state, progress = :progress, stageLabel = :stageLabel, errorSummary = :errorSummary, finishedAt = :finishedAt WHERE id = :id")
    suspend fun markFinished(
        id: String,
        state: String,
        progress: Float,
        stageLabel: String,
        errorSummary: String? = null,
        finishedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE jobs SET workRequestId = :workRequestId WHERE id = :id")
    suspend fun updateWorkRequestId(id: String, workRequestId: String)
}