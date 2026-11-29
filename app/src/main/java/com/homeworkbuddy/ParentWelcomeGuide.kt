package com.homeworkbuddy

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import kotlinx.coroutines.launch

private data class GuidePage(val title: String, val instructions: String, val url: String, val scanLabel: String)

private val parentGuidePages = buildList {
    add(GuidePage(
        "用 ChatGPT 账号登录 Codex",
        "想让 AI 帮忙布置作业？请家长在自己的电脑打开 Codex，用 ChatGPT 账号登录。第一次使用可以先创建账号。",
        "https://chatgpt.com", "扫码登录或创建 ChatGPT 账号",
    ))
    add(GuidePage(
        "让 Codex 安装作业工具",
        "在家长电脑的 Codex 对话里说：「请按 github.com/mnhkahn/cyeam-cli 的说明安装 cyeam-cli，以及 homework 和 trello 技能。」安装后，按下一页连接作业看板。",
        "https://homework.cyeam.com/#cli", "扫码查看 CLI 安装说明",
    ))
    add(GuidePage(
        "登录家长空间",
        "用微软账号登录家长网页，首次使用可以创建微软账号。在「作业」里关联与平板相同的 Trello 私有看板，就能看到作业进度和批改记录。使用 CLI 的家长，再在电脑运行 cyeam login 登录同一微软账号。",
        "https://homework.cyeam.com/parent", "用家长手机扫码进入家长空间",
    ))
    if (!BuildConfig.PLAY_DISTRIBUTION) add(GuidePage(
        "远程查看学习状态",
        "在家长网页的「学习平板」点「开始配对」。完成平板首次设置后，在首页长按「今天的作业」，进入「家长设置」→「设备网关连接」，粘贴配对信息并点「保存并连接」。平板上线后，回到网页点「查看设备状态」看学习模式和剩余电量，也可以给孩子留言。",
        "https://homework.cyeam.com/parent#tablet", "扫码打开「学习平板」",
    ))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ParentWelcomeGuide(finishLabel: String, onClose: () -> Unit) {
    val pager = rememberPagerState { parentGuidePages.size }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("家长使用指南　${pager.currentPage + 1}/${parentGuidePages.size}") },
        text = {
            HorizontalPager(state = pager, verticalAlignment = Alignment.Top) { index ->
                val page = parentGuidePages[index]
                val qr = remember(page.url) {
                    BarcodeEncoder().encodeBitmap(page.url, BarcodeFormat.QR_CODE, 256, 256).asImageBitmap()
                }
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 350.dp).verticalScroll(rememberScrollState()).padding(end = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(page.title, style = MaterialTheme.typography.titleLarge)
                    Text(page.instructions)
                    if (index == 0) {
                        TextButton(onClick = {
                            scope.launch { pager.animateScrollToPage(parentGuidePages.lastIndex) }
                        }) {
                            Text(if (BuildConfig.PLAY_DISTRIBUTION) "直接查看作业进度指南" else "直接查看远程配对指南")
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Image(qr, page.scanLabel, Modifier.size(88.dp))
                        Column(Modifier.weight(1f)) {
                            Text(page.scanLabel)
                            Text(page.url, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onClose) { Text("跳过指南") }
                if (pager.currentPage > 0) TextButton(onClick = {
                    scope.launch { pager.animateScrollToPage(pager.currentPage - 1) }
                }) { Text("上一页") }
            }
        },
        confirmButton = {
            if (pager.currentPage == parentGuidePages.lastIndex) {
                Button(onClick = onClose) { Text(finishLabel) }
            } else Button(onClick = {
                scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
            }) { Text("下一页") }
        },
    )
}
