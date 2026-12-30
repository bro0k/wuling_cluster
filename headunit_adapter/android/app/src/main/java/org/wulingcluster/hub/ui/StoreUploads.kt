package org.wulingcluster.hub.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.wulingcluster.hub.ClusterHubRuntime as Hub
import org.wulingcluster.hub.store.*

private const val UPLOAD_PAGE_SIZE = 20

@Composable
internal fun StoreUploads(
    repo: StoreRepository,
    info: StoreInfo,
    refresh: Int,
    local: () -> Unit,
    publish: (String) -> Unit,
    show: (StoreTheme) -> Unit,
) {
    val themes by Hub.themes.collectWhileStarted()
    val notice = rememberNotice()
    val scope = rememberCoroutineScope()
    var page by remember { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf("") }
    var list by remember { mutableStateOf<List<StoreUpload>?>(null) }
    var confirming by remember { mutableStateOf<StoreUpload?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(page, refresh, retry) {
        list = null
        error = ""
        try {
            val response = repo.uploads(page, UPLOAD_PAGE_SIZE)
            if (response.isEmpty() && page > 1) page-- else list = response.distinctBy { it.id }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message.orEmpty().ifBlank { "请稍后重试" } }
    }
    fun action(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice(e.message ?: "操作失败") }
            finally { busy = false }
        }
    }
    val entries = list
    when {
        error.isNotEmpty() -> StorePlaceholder("投稿列表加载失败", error) {
            Action("重试", primary = true) { retry++ }
        }
        entries == null -> StoreLoading("正在加载投稿记录")
        entries.isEmpty() -> StorePlaceholder(
            "暂无投稿",
            if (info.upload) "从「我的主题」打开作品的「预览与管理」，选择「上传云端」。"
            else "仪表源暂未开放投稿。",
        ) { Action("我的主题", click = local) }
        else -> {
            val bindings = remember(themes, entries) {
                themes.mapNotNull {
                    repo.origin(it.manifest.id)?.takeIf { record ->
                        record.uploaded && record.source == repo.source.value && record.repositoryId == info.repositoryId
                    }
                }.associateBy { it.themeId }
            }
            key(page) {
                LazyColumn(
                    Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(entries, key = { it.id }) { upload ->
                        val published = upload.status == "published"
                        val pending = upload.status == "pending"
                        val mapping = bindings[upload.themeId]
                        val state = when (upload.status) {
                            "published" -> "已发布"
                            "pending" -> "待审核"
                            "offline" -> "已下架"
                            "withdrawn" -> "已撤回"
                            "rejected" -> "审核拒绝"
                            else -> "处理中"
                        }
                        BizCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Title(upload.name, Modifier.weight(1f))
                                    StoreLine("v${upload.version}")
                                    BizPill(state, if (published) BizColors.Accent else BizColors.TextPrimary)
                                }
                                if (upload.reason.isNotBlank()) Text(upload.reason, color = BizColors.Warn)
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    StoreLine(
                                        "${storeDate(upload.createdAt)}    ·    ${upload.likes} 次点赞    ·    ${upload.downloads} 次下载",
                                        Modifier.weight(1f),
                                    )
                                    if (published) Action("查看详情", enabled = !busy) {
                                        action { show(repo.theme(upload.themeId)) }
                                    }
                                    if (pending) Action("撤回投稿", enabled = !busy) { confirming = upload }
                                    else if (info.upload && mapping != null) {
                                        Action(if (published) "发布新版本" else "重新投稿", selected = true) { publish(mapping.localId) }
                                    }
                                }
                            }
                        }
                    }
                    item {
                        StorePager(page, entries.size >= UPLOAD_PAGE_SIZE, "第 $page 页") { page = it }
                    }
                }
            }
        }
    }
    confirming?.let { upload ->
        Confirm("撤回投稿", "撤回「${upload.name}」v${upload.version} 的审核申请？已上架版本不受影响。", { confirming = null }) {
            action {
                repo.withdraw(upload.id)
                notice("已撤回投稿")
                retry++
            }
        }
    }
}
