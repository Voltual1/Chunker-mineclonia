// Copyright (C) 2025 Voltual
// 本程序是自由软件：你可以根据自由软件基金会发布的 GNU 通用公共许可证第3版
// （或任意更新的版本）的条款重新分发和/或修改它。
// 本程序是基于希望它有用而分发的，但没有任何担保；甚至没有适销性或特定用途适用性的隐含担保。
// 有关更多细节，请参阅 GNU 通用公共许可证。
//
// 你应该已经收到了一份 GNU 通用公共许可证的副本
// 如果没有，请查阅 <http://www.gnu.org/licenses/>.
package me.voltual.vb

import me.voltual.vb.core.database.AppDatabase
import me.voltual.vb.core.database.repository.LogRepository
import me.voltual.vb.core.jobs.JobOrchestrator
import me.voltual.vb.core.jobs.JobTelemetryDataStore
import me.voltual.vb.core.ui.theme.ThemeColorDataStore
import me.voltual.vb.core.workspace.ArtifactGateway
import me.voltual.vb.core.workspace.WorkspaceManager
import me.voltual.vb.data.DrawerMenuDataStore
import me.voltual.vb.data.UpdateSettingsDataStore
import me.voltual.vb.data.UserAgreementDataStore
import me.voltual.vb.ui.settings.update.UpdateSettingsViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.named
import org.koin.dsl.module

val USER_AGREEMENT_STORE_QUALIFIER = named("user_agreement_store")
val UPDATE_SETTINGS_STORE_QUALIFIER = named("update_settings_store")
val DRAWER_MENU_STORE_QUALIFIER = named("drawer_menu_store")
val THEME_SETTINGS_STORE_QUALIFIER = named("theme_settings_store")

val commonDataModule = module {
    single { BBQApplication.instance.database }
    single { get<AppDatabase>().logDao() }
    single { get<AppDatabase>().artifactDao() }
    single { get<AppDatabase>().jobDao() }
    single { get<AppDatabase>().artifactLeaseDao() }

    single { LogRepository(get()) }
    single { WorkspaceManager(androidContext(), get(), get()) }
    single { JobTelemetryDataStore(androidContext()) }
    single { JobOrchestrator(androidContext(), get(), get(), get()) }
    single { ArtifactGateway(get(), get()) }
}

val mainUiModule = module {
    viewModel { UpdateSettingsViewModel(get()) }

    single { UserAgreementDataStore(get(USER_AGREEMENT_STORE_QUALIFIER)) }
    single { UpdateSettingsDataStore(get(UPDATE_SETTINGS_STORE_QUALIFIER)) }
    single { ThemeColorDataStore(get(THEME_SETTINGS_STORE_QUALIFIER)) }
    single { DrawerMenuDataStore(get(DRAWER_MENU_STORE_QUALIFIER)) }
}

val appModule = module {
    includes(commonDataModule, mainUiModule)
}