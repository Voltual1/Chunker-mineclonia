// Copyright (C) 2025 Voltual
// 本程序是自由软件：你可以根据自由软件基金会发布的 GNU 通用公共许可证第3版
// （或任意更新的版本）的条款重新分发和/或修改它。
// 本程序是基于希望它有用而分发的，但没有任何担保；甚至没有适销性或特定用途适用性的隐含担保。
// 有关更多细节，请参阅 GNU 通用公共许可证。
//
// 你应该已经收到了一份 GNU 通用公共许可证的副本
// 如果没有，请查阅 <http://www.gnu.org/licenses/>.
package me.voltual.vb.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.rememberSupportingPaneSceneStrategy
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.DialogSceneStrategy
import androidx.navigation3.ui.NavDisplay
import me.voltual.vb.core.ui.theme.BBQSnackbarHost
import me.voltual.vb.core.ui.theme.BBQTheme

private data class TopLevelDestination(
    val key: AppKey,
    val label: String,
    val icon: ImageVector
)

private val topLevelDestinations = listOf(
    TopLevelDestination(WorkspaceKey, "工作区", Icons.Default.Folder),
    TopLevelDestination(JobsKey, "任务", Icons.Default.PlayArrow),
    TopLevelDestination(ToolsKey, "工具", Icons.Default.Build),
    TopLevelDestination(SettingsKey, "设置", Icons.Default.Settings)
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun AppScaffold() {
    val backStack = rememberNavBackStack(WorkspaceKey)
    val snackbarHostState = remember { SnackbarHostState() }
    val adaptiveInfo = currentWindowAdaptiveInfoV2()
    val navigationSuiteType = NavigationSuiteScaffoldDefaults.navigationSuiteType(adaptiveInfo)

    val currentKey = backStack.lastOrNull()
    val isTopLevel = currentKey in topLevelDestinations.map { it.key }

    val onNavigate: (NavKey) -> Unit = { key ->
        if (key in topLevelDestinations.map { it.key }) {
            // 切换顶级 Tab 时重置栈顶到对应 Tab，保持导航历史简洁
            while (backStack.size > 1) {
                backStack.removeLastOrNull()
            }
            if (backStack.lastOrNull() != key) {
                if (backStack.isNotEmpty()) {
                    backStack[0] = key
                } else {
                    backStack.add(key)
                }
            }
        } else if (backStack.lastOrNull() != key) {
            backStack.add(key)
        }
    }

    val onBack: () -> Unit = {
        if (backStack.size > 1) {
            backStack.removeLastOrNull()
        }
    }

    val entryProvider = remember(snackbarHostState) {
        buildAppEntryProvider(
            onNavigate = onNavigate,
            onBack = onBack,
            snackbarHostState = snackbarHostState
        )
    }

    val dialogSceneStrategy = remember { DialogSceneStrategy<NavKey>() }
    val listDetailSceneStrategy = rememberListDetailSceneStrategy<NavKey>()
    val supportingPaneSceneStrategy = rememberSupportingPaneSceneStrategy<NavKey>()

    BBQTheme {
        NavigationSuiteScaffold(
            navigationSuiteType = navigationSuiteType,
            navigationItems = {
                topLevelDestinations.forEach { dest ->
                    NavigationSuiteItem(
                        selected = currentKey == dest.key,
                        onClick = { onNavigate(dest.key) },
                        icon = { Icon(dest.icon, contentDescription = dest.label) },
                        label = { Text(dest.label) },
                        navigationSuiteType = navigationSuiteType
                    )
                }
            }
        ) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = {
                            Text(
                                text = titleForKey(currentKey),
                                maxLines = 1
                            )
                        },
                        navigationIcon = {
                            if (!isTopLevel && backStack.size > 1) {
                                IconButton(onClick = onBack) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "返回"
                                    )
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            titleContentColor = MaterialTheme.colorScheme.onSurface
                        )
                    )
                },
                snackbarHost = { BBQSnackbarHost(hostState = snackbarHostState) }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    NavDisplay(
                        backStack = backStack,
                        onBack = onBack,
                        entryDecorators = listOf(
                            rememberSaveableStateHolderNavEntryDecorator(),
                            rememberViewModelStoreNavEntryDecorator()
                        ),
                        sceneStrategies = listOf(
                            dialogSceneStrategy,
                            listDetailSceneStrategy,
                            supportingPaneSceneStrategy
                        ),
                        entryProvider = entryProvider
                    )
                }
            }
        }
    }
}

private fun titleForKey(key: NavKey?): String = when (key) {
    WorkspaceKey -> "工作区"
    JobsKey -> "任务中心"
    ToolsKey -> "工具箱"
    SettingsKey -> "设置"
    is ArtifactDetailKey -> "制品详情"
    is MapPreviewKey -> "地图预览"
    is NbtEditorKey -> "NBT 编辑器"
    is JobLogKey -> "终端日志"
    is ChunkerConvertKey -> "Chunker 转换"
    is StitchWorldKey -> "存档缝合"
    is PackConvertKey -> "材质包转换"
    FtpServerKey -> "FTP 服务器"
    ThemeCustomizeKey -> "主题定制"
    UpdateSettingsKey -> "更新设置"
    else -> "Vector-Breakthrough"
}