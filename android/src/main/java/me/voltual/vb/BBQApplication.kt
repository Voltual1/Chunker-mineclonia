// Copyright (C) 2025 Voltual
// 本程序是自由软件：你可以根据自由软件基金会发布的 GNU 通用公共许可证第3版
// （或任意更新的版本）的条款重新分发和/或修改它。
// 本程序是基于希望它有用而分发的，但没有任何担保；甚至没有适销性或特定用途适用性的隐含担保。
// 有关更多细节，请参阅 GNU 通用公共许可证。
// 你应该已经收到了一份 GNU 通用公共许可证的副本
// 如果没有，请查阅 <http://www.gnu.org/licenses/>.
@file:OptIn(org.koin.core.annotation.KoinExperimentalAPI::class)

package me.voltual.vb

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.work.Configuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.voltual.vb.core.database.AppDatabase
import me.voltual.vb.core.ui.theme.ThemeColorDataStore
import me.voltual.vb.core.ui.theme.ThemeManager
import me.voltual.vb.core.workspace.WorkspaceManager
import org.koin.android.ext.android.inject
import org.koin.android.ext.koin.androidContext
import org.koin.androix.startup.KoinStartup
import org.koin.dsl.koinConfiguration

class BBQApplication : Application(), KoinStartup, Configuration.Provider {
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val themeStore: ThemeColorDataStore by inject()
    val workspaceManager: WorkspaceManager by inject()

    lateinit var database: AppDatabase
        private set

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMinimumLoggingLevel(Log.INFO)
            .setDefaultProcessName(packageName)
            .build()

    override fun onCreate() {
        super.onCreate()
        instance = this
        database = AppDatabase.getDatabase(this)

        if (isMainProcess()) {
            applicationScope.launch(Dispatchers.IO) {
                workspaceManager.reconcileOnStartup()
            }
            runBlocking {
                ThemeManager.updateCustomColors(themeStore.colorsFlow.first())
            }
        }
    }

    override fun onKoinStartup() = koinConfiguration {
        androidContext(this@BBQApplication)
        if (isMainProcess()) {
            modules(commonDataModule, mainUiModule)
        } else {
            // :conversion 等子进程仅加载核心数据与引擎模块，避免重复初始化 UI/网络组件
            modules(commonDataModule)
        }
    }

    private fun isMainProcess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getProcessName() == packageName
        } else {
            true
        }
    }

    companion object {
        lateinit var instance: BBQApplication
            private set

        val context: Context
            get() = instance
    }
}