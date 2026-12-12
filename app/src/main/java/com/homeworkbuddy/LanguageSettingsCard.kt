package com.homeworkbuddy

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LanguageSettingsCard(activity: Activity, onBeforeRecreate: () -> Unit = {}) {
    var selected by remember { mutableStateOf(AppLocaleManager.getLanguage(activity)) }
    Card(shape = RoundedCornerShape(20.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.settings_language_title),
                fontSize = 21.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                stringResource(R.string.settings_language_desc),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppLanguage.entries.forEach { language ->
                    val label = if (language == AppLanguage.SYSTEM) {
                        stringResource(R.string.settings_language_system)
                    } else {
                        language.nativeLabel
                    }
                    FilterChip(
                        selected = selected == language,
                        onClick = {
                            if (selected != language) {
                                selected = language
                                AppLocaleManager.setLanguage(activity, language)
                                onBeforeRecreate()
                                activity.recreate()
                            }
                        },
                        label = { Text(label) },
                    )
                }
            }
        }
    }
}
