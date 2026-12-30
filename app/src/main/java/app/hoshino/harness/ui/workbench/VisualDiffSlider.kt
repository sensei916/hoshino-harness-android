package app.hoshino.harness.ui.workbench

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Slider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HIcons

@Composable
internal fun VisualDiffSlider(before: Bitmap, after: Bitmap,
    leftLabel: String="之前", rightLabel: String="之后", title: String="画面对比") {
    var ratio by remember(before,after) { mutableFloatStateOf(.52f) }
    M4Heading(title, HIcons.Image, "${(ratio*100).toInt()}%")
    Box(Modifier.fillMaxWidth().heightIn(max = 420.dp)
        .aspectRatio((before.width.toFloat()/before.height).coerceIn(.74f,1.8f)).clip(ModuleShape)
        .background(Color(0xFF0A1120)).testTag("craft-divider").pointerInput(before,after) {
            detectHorizontalDragGestures { change,_ -> ratio=(change.position.x/size.width).coerceIn(0f,1f);change.consume() }
        }) {
        Image(after.asImageBitmap(),rightLabel+"画面",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
        Image(before.asImageBitmap(),leftLabel+"画面",Modifier.fillMaxSize()
            .drawWithContent { clipRect(right=size.width*ratio) { this@drawWithContent.drawContent() } },contentScale=ContentScale.Fit)
        Box(Modifier.fillMaxWidth(ratio).fillMaxHeight()) {
            Box(Modifier.align(Alignment.CenterEnd).width(2.dp).fillMaxHeight().background(Color.White))
            Box(Modifier.align(Alignment.CenterEnd).offset(x=5.dp).width(12.dp).height(32.dp)
                .background(Color.White, RoundedCornerShape(6.dp)))
        }
        Row(Modifier.fillMaxWidth().padding(10.dp),horizontalArrangement=Arrangement.SpaceBetween) {
            for (label in listOf(leftLabel,rightLabel))
                Box(Modifier.background(Color(0xDA081527),RoundedCornerShape(9.dp))) { M4Label(label, Color.White) }
        }
    }
    Slider(value=ratio,onValueChange={ratio=it},modifier=Modifier.fillMaxWidth().testTag("visual-compare"))
    if (before.width!=after.width || before.height!=after.height)
        M4Note("两张图的尺寸不同，已分别按原比例居中。")
}
