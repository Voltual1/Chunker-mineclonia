// Copyright (C) 2025 Voltual
// 本程序是自由软件：你可以根据自由软件基金会发布的 GNU 通用公共许可证第3版
// （或任意更新的版本）的条款重新分发和/或修改它。
// 本程序是基于希望它有用而分发的，但没有任何担保；甚至没有适销性或特定用途适用性的隐含担保。
// 有关更多细节，请参阅 GNU 通用公共许可证。
//
// 你应该已经收到了一份 GNU 通用公共许可证的副本
// 如果没有，请查阅 <http://www.gnu.org/licenses/>.
package me.voltual.vb.core.workspace

import kotlinx.serialization.Serializable

enum class ArtifactKind {
    WORLD_JAVA,
    WORLD_BEDROCK,
    WORLD_MINECLONIA,
    PACK_JAVA,
    PACK_BEDROCK
}

enum class ArtifactStatus {
    IMPORTING,
    READY,
    EDITING,
    CORRUPTED,
    DELETING
}

enum class JobType {
    IMPORT_WORLD,
    IMPORT_PACK,
    CONVERT_WORLD,
    STITCH_WORLD,
    DECODE_MINECLONIA,
    CONVERT_PACK,
    DELETE_CHUNKS,
    EXPORT_ARTIFACT,
    BUILD_PREVIEW
}

enum class QueueTier {
    HEAVY_SERIAL,
    LIGHT_CONCURRENT
}

enum class JobState {
    QUEUED,
    RUNNING,
    PAUSED_CHECKPOINT,
    SUCCEEDED,
    FAILED,
    CANCELLED
}

enum class LeaseMode {
    READ,
    WRITE
}

@Serializable
data class ArtifactManifest(
    val id: String,
    val name: String,
    val kind: String,
    val detectedVersion: String? = null,
    val revision: Int = 1,
    val parentIds: List<String> = emptyList(),
    val sourceJobId: String? = null,
    val createdAt: Long
)