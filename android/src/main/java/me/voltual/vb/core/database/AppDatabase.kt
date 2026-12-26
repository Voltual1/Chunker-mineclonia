// Copyright (C) 2025 Voltual
// 本程序是自由软件：你可以根据自由软件基金会发布的 GNU 通用公共许可证第3版
// （或任意更新的版本）的条款重新分发和/或修改它。
// 本程序是基于希望它有用而分发的，但没有任何担保；甚至没有适销性或特定用途适用性的隐含担保。
// 有关更多细节，请参阅 GNU 通用公共许可证。
//
// 你应该已经收到了一份 GNU 通用公共许可证的副本
// 如果没有，请查阅 <http://www.gnu.org/licenses/>.
package me.voltual.vb.core.database

import android.content.Context
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import me.voltual.vb.core.database.dao.ArtifactDao
import me.voltual.vb.core.database.dao.ArtifactLeaseDao
import me.voltual.vb.core.database.dao.JobDao
import me.voltual.vb.core.database.dao.LogDao
import me.voltual.vb.core.database.entity.ArtifactEntity
import me.voltual.vb.core.database.entity.ArtifactLeaseEntity
import me.voltual.vb.core.database.entity.JobEntity
import me.voltual.vb.core.database.entity.LogEntry

@Database(
    entities = [
        LogEntry::class,
        ArtifactEntity::class,
        JobEntity::class,
        ArtifactLeaseEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun logDao(): LogDao
    abstract fun artifactDao(): ArtifactDao
    abstract fun jobDao(): JobDao
    abstract fun artifactLeaseDao(): ArtifactLeaseDao

    companion object {
        @Volatile private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE
                ?: synchronized(this) {
                    val instance =
                        Room.databaseBuilder<AppDatabase>(
                            context = context.applicationContext,
                            name = "app_database"
                        )
                            .build()
                    INSTANCE = instance
                    instance
                }
        }
    }
}