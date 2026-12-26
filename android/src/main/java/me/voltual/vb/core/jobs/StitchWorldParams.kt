// Copyright (C) 2025 Voltual
// 本程序是自由软件：你可以根据自由软件基金会发布的 GNU 通用公共许可证第3版
// （或任意更新的版本）的条款重新分发和/或修改它。
// 本程序是基于希望它有用而分发的，但没有任何担保；甚至没有适销性或特定用途适用性的隐含担保。
// 有关更多细节，请参阅 GNU 通用公共许可证。
//
// 你应该已经收到了一份 GNU 通用公共许可证的副本
// 如果没有，请查阅 <http://www.gnu.org/licenses/>.
package me.voltual.vb.core.jobs

import kotlinx.serialization.Serializable

@Serializable
data class StitchWorldParams(
    val sourceArtifactId: String,
    val destArtifactId: String,
    val dimension: String = "minecraft:overworld",
    val minX: Int = 0,
    val minZ: Int = 0,
    val maxX: Int = 0,
    val maxZ: Int = 0,
    val offsetX: Int = 0,
    val offsetZ: Int = 0
)