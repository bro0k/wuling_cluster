package org.wulingcluster.hub.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.wulingcluster.hub.store.StoreInfo
import org.wulingcluster.hub.store.StoreRepository

/** A probe never sends the previous source's identity and never changes the saved URL. */
@Composable
fun StoreSourceSettings(openStore: () -> Unit) {
    val repo = StoreRepository.get(LocalContext.current)
    val saved by repo.source.collectWhileStarted()
    var draft by remember { mutableStateOf(saved) }
    var details by remember { mutableStateOf<StoreInfo?>(null) }
    var error by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var probeJob by remember { mutableStateOf<Job?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val notice = rememberNotice()
    val address = draft.trim()
    val unchanged = saved == address && saved.isNotBlank()

    fun probe(save: Boolean) {
        if (testing) return
        focus.clearFocus()
        val candidate = draft.trim()
        if (candidate.isEmpty()) {
            error = "请填写有效的仪表源地址"
            return
        }
        testing = true
        error = ""
        details = null
        probeJob = scope.launch {
            try {
                val verified = repo.info(candidate)
                if (save) {
                    repo.saveSource(candidate)
                    draft = repo.source.value
                    notice("仪表源已保存")
                }
                details = verified
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message.orEmpty().ifBlank { "连接失败，请检查地址和网络。" } }
            finally { testing = false }
        }
    }
    LaunchedEffect(Unit) { if (saved.isNotEmpty()) probe(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        BizCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Title("仪表源地址")
                Text("填写可信主题仓库的根地址。更换或清除地址不会删除本地主题。", color = BizColors.TextSecondary)
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        draft = it.take(512)
                        error = ""
                        details = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !testing, singleLine = true, isError = error.isNotEmpty(),
                    placeholder = { Text("https://theme.example.com") },
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { probe(false) }),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Action("测试连接", enabled = !testing) { probe(false) }
                    Action("保存设置", primary = true, enabled = !testing) { probe(true) }
                    Action("清除地址", enabled = !testing && (saved.isNotEmpty() || draft.isNotEmpty())) {
                        confirmClear = true
                    }
                    if (testing) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Text("正在验证仪表源…")
                        Action("取消") { probeJob?.cancel() }
                    }
                }
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                if (!unchanged && saved.isNotEmpty()) StoreLine("当前生效  $saved")
            }
        }
        details?.let { info ->
            BizCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        BizPill(if (unchanged) "已连接" else "连接正常 · 尚未保存", BizColors.Accent, BizColors.AccentSoft)
                        Title(info.name, Modifier.weight(1f))
                        if (unchanged) Action("进入仪表商店", primary = true, click = openStore)
                    }
                    if (info.description.isNotBlank()) Text(info.description, color = BizColors.TextSecondary, maxLines = 3)
                    HorizontalDivider(color = BizColors.Border)
                    KeyVal("仓库版本", info.version)
                    KeyVal("在线主题", "${info.themeCount} 款")
                    KeyVal("投稿规则", when {
                        !info.upload -> "暂未开放"
                        info.inviteRequired -> "需要邀请码"
                        else -> "开放投稿"
                    })
                    if (info.upload) {
                        fun reviewPolicy(manual: Boolean) =
                            if (manual) "自动校验后需人工审核" else "自动校验后发布"
                        if (info.reviewRequired == info.updateReviewRequired) {
                            KeyVal("投稿审核", reviewPolicy(info.reviewRequired))
                        } else {
                            KeyVal("新作审核", reviewPolicy(info.reviewRequired))
                            KeyVal("更新审核", reviewPolicy(info.updateReviewRequired))
                        }
                        KeyVal("单包上限", storeBytes(info.maxUploadBytes))
                    }
                    KeyVal("点赞", if (info.like) "已开启" else "已关闭")
                    KeyVal("下载", if (info.download) "已开启" else "已关闭")
                }
            }
        }
    }
    if (confirmClear) Confirm(
        "清除仪表源", "已安装的主题将保留。重新填写有效地址后即可再次浏览仪表商店。",
        { confirmClear = false },
    ) {
        repo.saveSource("")
        draft = ""
        details = null
        error = ""
    }
}
