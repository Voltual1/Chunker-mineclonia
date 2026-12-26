// Copyright (C) 2025 Voltual
// 本程序是自由软件：你可以根据自由软件基金会发布的 GNU 通用公共许可证第3版
// （或任意更新的版本）的条款重新分发和/或修改它。
// 本程序是基于希望它有用而分发的，但没有任何担保；甚至没有适销性或特定用途适用性的隐含担保。
// 有关更多细节，请参阅 GNU 通用公共许可证。
//
// 你应该已经收到了一份 GNU 通用公共许可证的副本
// 如果没有，请查阅 <http://www.gnu.org/licenses/>.
package me.voltual.vb.ui.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/**
 * Vector-Breakthrough Navigation 3 (1.2.2) 强类型路由契约。
 */
sealed interface AppKey : NavKey

// --- 4 个顶级 Tab ---
@Serializable data object WorkspaceKey : AppKey
@Serializable data object JobsKey : AppKey
@Serializable data object ToolsKey : AppKey
@Serializable data object SettingsKey : AppKey

// --- 制品与详情 ---
@Serializable data class ArtifactDetailKey(val artifactId: String) : AppKey
@Serializable data class MapPreviewKey(val artifactId: String) : AppKey
@Serializable data class NbtEditorKey(val artifactId: String) : AppKey

// --- 任务日志 ---
@Serializable data class JobLogKey(val jobId: String) : AppKey

// --- 工具页 ---
@Serializable data class ChunkerConvertKey(val sourceArtifactId: String? = null) : AppKey
@Serializable data class StitchWorldKey(val sourceArtifactId: String? = null) : AppKey
@Serializable data class PackConvertKey(val sourceArtifactId: String? = null) : AppKey
@Serializable data object FtpServerKey : AppKey

// --- 设置子页 ---
@Serializable data object ThemeCustomizeKey : AppKey
@Serializable data object UpdateSettingsKey : AppKey