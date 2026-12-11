package app.hoshino.harness.ui.chat

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import app.hoshino.harness.core.AppMedia
import app.hoshino.harness.core.AttachmentKind
import app.hoshino.harness.core.DOCUMENT_REFERENCE_LIMIT
import app.hoshino.harness.core.LocalDocumentRefs
import app.hoshino.harness.core.toChatAttachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun attachmentPicker(vm:ChatViewModel):(AttachmentKind)->Unit {
    val context = LocalContext.current.applicationContext
    val media = remember(context) { AppMedia(context) }
    val documents = remember(context) { LocalDocumentRefs(context) }
    val scope = rememberCoroutineScope()
    var camera by remember { mutableStateOf<java.io.File?>(null) }

    // Photos and camera are an explicit request to supply a visual input; keep that media path.
    fun receiveVisual(uri: Uri, kind: AttachmentKind) {
        scope.launch {
            try { vm.attach(media.import(uri,kind).attachment) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { vm.toast("图片没能添加，请重新选择") }
        }
    }
    // ACTION_OPEN_DOCUMENT grants persistable read access. Picking a document never reads
    // its content, makes an extra byte-for-byte copy, or imposes a single-file size limit.
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            var unavailable = 0
            val candidates = uris.distinct()
            for (uri in candidates.take(DOCUMENT_REFERENCE_LIMIT)) {
                try { vm.attach(documents.pick(uri).toChatAttachment()) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { unavailable++ }
            }
            if (unavailable > 0)
                vm.toast("有 $unavailable 个原文件未取得长期读取权限，请在系统文件选择器里重新选取")
            else if (candidates.size > DOCUMENT_REFERENCE_LIMIT)
                vm.toast("一次最多引用 $DOCUMENT_REFERENCE_LIMIT 个文件，单个文件不限制大小")
        }
    }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(9)) { uris ->
        uris.forEach { receiveVisual(it,AttachmentKind.Image) }
    }
    val take = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) camera?.let { receiveVisual(media.uri(it),AttachmentKind.Camera) }
    }
    return { kind ->
        if ((kind==AttachmentKind.Image || kind==AttachmentKind.Camera) && vm.modelInfo(vm.composer.value.model)?.vision!=true)
            vm.toast("当前模型未开启视觉，请在模型设置开启")
        else when (kind) {
            AttachmentKind.File -> file.launch(arrayOf("*/*"))
            AttachmentKind.Image -> photo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            AttachmentKind.Camera -> { val target = media.cameraFile(); camera = target; take.launch(media.uri(target)) }
            AttachmentKind.WorkspaceFile -> vm.toast("输入 @ 搜索工作区文件")
        }
    }
}
