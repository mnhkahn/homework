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
import androidx.annotation.StringRes
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import kotlinx.coroutines.launch

private data class GuidePage(
    @StringRes val titleRes: Int,
    @StringRes val instructionsRes: Int,
    val url: String,
    @StringRes val scanLabelRes: Int,
)

private val parentGuidePages = buildList {
    add(GuidePage(
        R.string.guide_page1_title,
        R.string.guide_page1_instructions,
        "https://chatgpt.com", R.string.guide_page1_scan,
    ))
    add(GuidePage(
        R.string.guide_page2_title,
        R.string.guide_page2_instructions,
        "https://homework.cyeam.com/#cli", R.string.guide_page2_scan,
    ))
    add(GuidePage(
        R.string.guide_page3_title,
        R.string.guide_page3_instructions,
        "https://homework.cyeam.com/parent", R.string.guide_page3_scan,
    ))
    if (!BuildConfig.PLAY_DISTRIBUTION) add(GuidePage(
        R.string.guide_page4_title,
        R.string.guide_page4_instructions,
        "https://homework.cyeam.com/parent#tablet", R.string.guide_page4_scan,
    ))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ParentWelcomeGuide(finishLabel: String, onClose: () -> Unit) {
    val pager = rememberPagerState { parentGuidePages.size }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.guide_dialog_title, pager.currentPage + 1, parentGuidePages.size)) },
        text = {
            HorizontalPager(state = pager, verticalAlignment = Alignment.Top) { index ->
                val page = parentGuidePages[index]
                val scanLabel = stringResource(page.scanLabelRes)
                val qr = remember(page.url) {
                    BarcodeEncoder().encodeBitmap(page.url, BarcodeFormat.QR_CODE, 256, 256).asImageBitmap()
                }
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 350.dp).verticalScroll(rememberScrollState()).padding(end = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(page.titleRes), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(page.instructionsRes))
                    if (index == 0) {
                        TextButton(onClick = {
                            scope.launch { pager.animateScrollToPage(parentGuidePages.lastIndex) }
                        }) {
                            Text(stringResource(if (BuildConfig.PLAY_DISTRIBUTION) R.string.guide_skip_to_progress else R.string.guide_skip_to_pairing))
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Image(qr, scanLabel, Modifier.size(88.dp))
                        Column(Modifier.weight(1f)) {
                            Text(scanLabel)
                            Text(page.url, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onClose) { Text(stringResource(R.string.guide_skip)) }
                if (pager.currentPage > 0) TextButton(onClick = {
                    scope.launch { pager.animateScrollToPage(pager.currentPage - 1) }
                }) { Text(stringResource(R.string.previous_page)) }
            }
        },
        confirmButton = {
            if (pager.currentPage == parentGuidePages.lastIndex) {
                Button(onClick = onClose) { Text(finishLabel) }
            } else Button(onClick = {
                scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
            }) { Text(stringResource(R.string.next_page)) }
        },
    )
}
