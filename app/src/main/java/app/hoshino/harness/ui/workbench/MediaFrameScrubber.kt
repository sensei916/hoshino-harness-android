package app.hoshino.harness.ui.workbench

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HIcons
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

internal data class MovieFrames(val frames: List<Bitmap>, val durationMs: Long, val positions: List<Long>)
internal suspend fun extractMovie(file: File): MovieFrames {
    val retriever=MediaMetadataRetriever()
    try {
        retriever.setDataSource(file.absolutePath)
        val ms=checkNotNull(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull())
        require(ms in 1..86_400_000L)
        val times=(0..8).map { (ms*(it+.5)/9).toLong() }
        val frames=times.map { t ->
            currentCoroutineContext().ensureActive()
            checkNotNull(retriever.getScaledFrameAtTime(t*1000,MediaMetadataRetriever.OPTION_CLOSEST,720,720))
        }
        return MovieFrames(frames,ms,times)
    } finally { retriever.release() }
}

@Composable
internal fun MediaFrameScrubber(movie: MovieFrames) {
    var focus by remember(movie) { mutableIntStateOf(0) }
    M4Heading("九宫格审片",HIcons.Play,String.format(Locale.ROOT,"%.1f / %.1f s",movie.positions[focus]/1e3,movie.durationMs/1e3))
    Image(movie.frames[focus].asImageBitmap(),"第 ${focus+1} 个采样画面",
        Modifier.fillMaxWidth().height(235.dp).clip(ModuleShape).background(Color(0xFF0B1220)),contentScale=ContentScale.Fit)
    Column(verticalArrangement=Arrangement.spacedBy(5.dp)) {
        for (row in 0..2) Row(horizontalArrangement=Arrangement.spacedBy(5.dp)) {
            for (col in 0..2) {
                val i=row*3+col
                val shape=RoundedCornerShape(9.dp)
                Image(movie.frames[i].asImageBitmap(),"采样帧 ${i+1}",modifier=Modifier.weight(1f).height(72.dp)
                    .clip(shape).background(Color(0xFF0B1220)).border(2.dp,if (focus==i) M4Mint else Color.Transparent,shape)
                    .clickable { focus=i },contentScale=ContentScale.Fit)
            }
        }
    }
    Slider(focus.toFloat(),{focus=it.roundToInt().coerceIn(0,8)},valueRange=0f..8f,steps=7)
}
