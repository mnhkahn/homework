package com.homeworkbuddy

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun localizedGradeLabel(grade: HomeworkGrade): String = when (grade) {
    HomeworkGrade.PERFECT -> grade.label
    HomeworkGrade.EXCELLENT -> stringResource(R.string.grade_excellent)
    HomeworkGrade.GOOD -> stringResource(R.string.grade_good)
    HomeworkGrade.FAIR -> stringResource(R.string.grade_fair)
    HomeworkGrade.NEEDS_PRACTICE -> stringResource(R.string.grade_needs_practice)
}

@Composable
internal fun localizedGradeResultText(result: HomeworkGradeResult): String {
    val gradeText = localizedGradeLabel(result.grade)
    return if (result.provisional) stringResource(R.string.grade_provisional_format, gradeText) else gradeText
}

@Composable
internal fun HomeworkGradeBadge(result: HomeworkGradeResult, label: String = stringResource(R.string.grade_recent_label), compact: Boolean = false) {
    if (result.grade == HomeworkGrade.PERFECT) {
        val shape = RoundedCornerShape(if (compact) 10.dp else 16.dp)
        val frame = if (compact) Modifier else Modifier.widthIn(min = 194.dp).shadow(5.dp, shape)
        Row(
            modifier = frame
                .background(Brush.horizontalGradient(listOf(Color(0xFFFFF7DB), Color(0xFFFFE28A), Color(0xFFFFCD52))), shape)
                .border(1.dp, Color(0xFFCA9223), shape)
                .padding(horizontal = if (compact) 6.dp else 12.dp, vertical = if (compact) 4.dp else 8.dp),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(if (compact) 18.dp else 38.dp).background(Color(0xFF9B610A), CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.EmojiEvents, contentDescription = stringResource(R.string.grade_perfect_trophy), tint = Color.White, modifier = Modifier.size(if (compact) 12.dp else 25.dp))
            }
            if (compact) {
                Text(result.grade.label, color = Color(0xFF503000), fontSize = 14.sp, fontWeight = FontWeight.Black, lineHeight = 18.sp)
            } else {
                Column {
                    Text(stringResource(R.string.grade_label_perfect, label), color = Color(0xFF6C4300), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.grade_100_points), color = Color(0xFF503000), fontSize = 25.sp, fontWeight = FontWeight.Black, lineHeight = 28.sp)
                }
            }
        }
        return
    }
    val (background, foreground) = when (result.grade) {
        HomeworkGrade.PERFECT -> Color(0xFFFFD54F) to Color(0xFF533600)
        HomeworkGrade.EXCELLENT -> Color(0xFFFFE9A6) to Color(0xFF704600)
        HomeworkGrade.GOOD -> Color(0xFFD9EFDE) to Color(0xFF205A32)
        HomeworkGrade.FAIR -> Color(0xFFFFE1BC) to Color(0xFF7C4200)
        HomeworkGrade.NEEDS_PRACTICE -> Color(0xFFFFDAD6) to Color(0xFF8C2824)
    }
    val valueText = localizedGradeResultText(result)
    Surface(color = background, contentColor = foreground, shape = RoundedCornerShape(if (result.grade == HomeworkGrade.EXCELLENT) 8.dp else 18.dp)) {
        Text(
            text = if (compact) "${result.grade.symbol} $valueText" else "${result.grade.symbol} $label · $valueText",
            modifier = Modifier.padding(horizontal = if (compact) 7.dp else 12.dp, vertical = if (compact) 4.dp else 6.dp),
            fontSize = if (compact) 12.sp else TextUnit.Unspecified,
            lineHeight = if (compact) 16.sp else TextUnit.Unspecified,
            fontWeight = FontWeight.Bold,
        )
    }
}
