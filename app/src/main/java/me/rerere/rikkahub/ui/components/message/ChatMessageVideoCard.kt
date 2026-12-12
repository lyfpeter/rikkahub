package me.rerere.rikkahub.ui.components.message

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Play
import me.rerere.hugeicons.stroke.Video01

/**
 * 视频封面卡片（direct 出站媒体体验修复）：整宽 16:9 封面 + 中央播放按钮。
 *
 * 封面来源（按序降级）：
 * 1. [thumbnailUrl]（上游已生成的封面图，coil 渲染）；
 * 2. [MediaMetadataRetriever] 远程取 ~1s 处码流帧（平台 API，无新增依赖；
 *    IO 线程 + 手动 release——minSdk 26 下它不是 AutoCloseable，`use` 不可用）；
 * 3. 纯色底 + 视频图标（原 Tile 形态的等价占位）。
 *
 * 点击 [onClick] 全屏播放。此前视频部件是 72dp 图标 Tile：用户只见摄像头
 * 图标、不知内容为何，且挤在附件位与正文混排。
 */
@Composable
internal fun ChatMessageVideoCard(
    url: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    thumbnailUrl: String? = null,
    videoIcon: ImageVector = HugeIcons.Video01,
) {
    var thumbnail by remember(url) { mutableStateOf<Bitmap?>(null) }
    var loading by remember(url) { mutableStateOf(true) }

    LaunchedEffect(url, thumbnailUrl) {
        if (thumbnailUrl != null) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        val retriever = MediaMetadataRetriever()
        val bmp: Bitmap? = withContext(Dispatchers.IO) {
            try {
                runCatching {
                    retriever.setDataSource(url, mapOf("User-Agent" to "RikkaHub"))
                    // 1s 处（0s 常是黑场/淡入）；短视频由 retriever 就近回退。
                    // getScaledFrameAtTime 是 API 27+，minSdk 26 上走 frameAtTime 全帧。
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                        retriever.getScaledFrameAtTime(
                            1_000_000L,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            720, 1280,
                        ) ?: retriever.frameAtTime
                    } else {
                        retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }
                }.getOrNull()
            } finally {
                retriever.release()
            }
        }
        thumbnail = bmp
        loading = false
    }

    Surface(
        modifier = modifier
            .fillMaxWidth(0.72f)
            .height(160.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(),
            ) { onClick() },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (thumbnailUrl != null) {
                me.rerere.rikkahub.ui.components.richtext.ZoomableAsyncImage(
                    model = thumbnailUrl,
                    contentDescription = "Video thumbnail",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else if (thumbnail != null) {
                Image(
                    bitmap = thumbnail!!.asImageBitmap(),
                    contentDescription = "Video thumbnail",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center).size(28.dp),
                    strokeWidth = 2.dp,
                )
            } else if (thumbnail == null && thumbnailUrl == null) {
                // 首帧取不到（网络/格式）：图标占位 + 可点
                Box(
                    modifier = Modifier.fillMaxSize()
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = videoIcon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
            // 中央播放按钮（半透明圆底，永远在最上层）
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.Black.copy(alpha = 0.55f),
                modifier = Modifier.align(Alignment.Center).size(48.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = HugeIcons.Play,
                        contentDescription = "Play video",
                        tint = Color.White,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
        }
    }
}
