// Copyright (C) 2025 Voltual
// 本程序是自由软件：你可以根据自由软件基金会发布的 GNU 通用公共许可证第3版
// （或任意更新的版本）的条款重新分发和/或修改它。
// 本程序是基于希望它有用而分发的，但没有任何担保；甚至没有适销性或特定用途适用性的隐含担保。
// 有关更多细节，请参阅 GNU 通用公共许可证。
//
// 你应该已经收到了一份 GNU 通用公共许可证的副本
// 如果没有，请查阅 <http://www.gnu.org/licenses/>.
package me.voltual.vb.ui.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.SupportingPaneSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import me.voltual.vb.core.ui.theme.ThemeCustomizeScreen
import me.voltual.vb.ui.settings.update.UpdateSettingsScreen
import me.voltual.vb.ui.settings.update.UpdateSettingsViewModel
import org.koin.compose.viewmodel.koinViewModel

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
fun buildAppEntryProvider(
    onNavigate: (NavKey) -> Unit,
    onBack: () -> Unit,
    snackbarHostState: SnackbarHostState
): (NavKey) -> NavEntry<NavKey> = entryProvider(
    fallback = { key ->
        NavEntry(key) {
            PlaceholderScreen(
                title = "未知路由",
                subtitle = key.toString()
            )
        }
    }
) {
    // --- 顶级 Tab 1：工作区（支持大屏 List-Detail 分栏）---
    entry<WorkspaceKey>(
        metadata = ListDetailSceneStrategy.listPane(
            detailPlaceholder = {
                PlaceholderScreen(
                    title = "制品工作区",
                    subtitle = "请在左侧选择一个存档或资源包以查看详情与操作"
                )
            }
        )
    ) {
        PlaceholderScreen(
            title = "工作区 (Workspace)",
            subtitle = "Artifact 列表与导入入口将在下一步接入"
        )
    }

    entry<ArtifactDetailKey>(
        metadata = ListDetailSceneStrategy.detailPane()
    ) { key ->
        PlaceholderScreen(
            title = "制品详情",
            subtitle = "artifactId = ${key.artifactId}"
        )
    }

    entry<MapPreviewKey>(
        metadata = ListDetailSceneStrategy.extraPane()
    ) { key ->
        PlaceholderScreen(
            title = "地图预览",
            subtitle = "artifactId = ${key.artifactId}"
        )
    }

    entry<NbtEditorKey>(
        metadata = ListDetailSceneStrategy.extraPane()
    ) { key ->
        PlaceholderScreen(
            title = "NBT 编辑器",
            subtitle = "artifactId = ${key.artifactId}"
        )
    }

    // --- 顶级 Tab 2：任务中心（支持大屏 Main-Supporting 分栏）---
    entry<JobsKey>(
        metadata = SupportingPaneSceneStrategy.mainPane()
    ) {
        PlaceholderScreen(
            title = "任务中心 (Jobs)",
            subtitle = "跨进程遥测与队列控制将在下一步接入"
        )
    }

    entry<JobLogKey>(
        metadata = SupportingPaneSceneStrategy.supportingPane()
    ) { key ->
        PlaceholderScreen(
            title = "终端日志",
            subtitle = "jobId = ${key.jobId}"
        )
    }

    // --- 顶级 Tab 3：工具箱 ---
    entry<ToolsKey> {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "工具箱",
                style = MaterialTheme.typography.headlineSmall
            )
            ToolEntryCard("Chunker 世界转换", "Java / Bedrock / Mineclonia 互转") {
                onNavigate(ChunkerConvertKey())
            }
            ToolEntryCard("存档缝合 (Stitch)", "将源存档指定区域合并到目标底图") {
                onNavigate(StitchWorldKey())
            }
            ToolEntryCard("材质包转换", "Geyser Java -> Bedrock 材质包转换") {
                onNavigate(PackConvertKey())
            }
            ToolEntryCard("FTP 服务器", "局域网快速导入与导出存档") {
                onNavigate(FtpServerKey)
            }
        }
    }

    entry<ChunkerConvertKey> { key ->
        PlaceholderScreen(
            title = "Chunker 转换",
            subtitle = "sourceArtifactId = ${key.sourceArtifactId ?: "未选择"}"
        )
    }

    entry<StitchWorldKey> { key ->
        PlaceholderScreen(
            title = "存档缝合 (Stitch)",
            subtitle = "sourceArtifactId = ${key.sourceArtifactId ?: "未选择"}"
        )
    }

    entry<PackConvertKey> { key ->
        PlaceholderScreen(
            title = "材质包转换",
            subtitle = "sourceArtifactId = ${key.sourceArtifactId ?: "未选择"}"
        )
    }

    entry<FtpServerKey> {
        PlaceholderScreen(
            title = "FTP 服务器",
            subtitle = "局域网文件接收服务"
        )
    }

    // --- 顶级 Tab 4：设置 ---
    entry<SettingsKey> {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "设置",
                style = MaterialTheme.typography.headlineSmall
            )
            Spacer(modifier = Modifier.height(4.dp))
            Card(onClick = { onNavigate(ThemeCustomizeKey) }) {
                ListItem(
                    headlineContent = { Text("主题定制") },
                    supportingContent = { Text("自定义色彩与安全边距") },
                    leadingContent = { Icon(Icons.Default.Palette, contentDescription = null) }
                )
            }
            Card(onClick = { onNavigate(UpdateSettingsKey) }) {
                ListItem(
                    headlineContent = { Text("更新设置") },
                    supportingContent = { Text("自动检查与手动检查新版本") },
                    leadingContent = { Icon(Icons.Default.SystemUpdate, contentDescription = null) }
                )
            }
        }
    }

    entry<ThemeCustomizeKey> {
        ThemeCustomizeScreen(modifier = Modifier.fillMaxSize())
    }

    entry<UpdateSettingsKey> {
        val viewModel: UpdateSettingsViewModel = koinViewModel()
        UpdateSettingsScreen(
            viewModel = viewModel,
            snackbarHostState = snackbarHostState
        )
    }
}

@Composable
private fun ToolEntryCard(
    title: String,
    description: String,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PlaceholderScreen(
    title: String,
    subtitle: String
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(text = title, style = MaterialTheme.typography.headlineSmall)
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}