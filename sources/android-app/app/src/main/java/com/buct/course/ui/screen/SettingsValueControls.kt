package com.buct.course.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.buct.course.ui.system.GlassTextField
import com.buct.course.ui.system.LiquidButton
import com.buct.course.ui.system.LiquidButtonStyle
import com.buct.course.ui.system.LiquidSlider

/** 只处理输入和手势，各设置自行决定何时预览、保存或刷新小组件。 */
@Composable
internal fun SettingsValueRow(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    draft: String,
    unit: String,
    onSlide: (Float) -> Unit,
    onFinish: () -> Unit,
    onInput: (String) -> Unit,
    sliderModifier: Modifier = Modifier
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val primary = MaterialTheme.colorScheme.primary
        LiquidSlider(
            value = { value },
            onValueChange = onSlide,
            onValueChangeFinished = onFinish,
            valueRange = range,
            trackBrush = remember(primary) { Brush.horizontalGradient(listOf(primary.copy(alpha = 0.24f), primary)) },
            modifier = sliderModifier.weight(1f)
        )
        Spacer(Modifier.width(10.dp))
        // 留足三位数字与内边距。拖动字号时保持输入框和滑轨宽度稳定。
        GlassTextField(
            value = draft,
            onValueChange = { onInput(it.filter(Char::isDigit).take(3)) },
            modifier = Modifier.width(84.dp),
            placeholder = if (unit == "%") "100" else "84",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            minHeight = 44.dp
        )
        Spacer(Modifier.width(3.dp))
        Text(unit, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 按真实字宽分行，避免大字号下截掉百分号或把最后一个档位挤到单独一行。 */
@Composable
internal fun SettingsPresets(labels: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit) {
    if (labels.isEmpty()) return
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
    val minWidth = remember(labels, density, measurer, style) {
        val widest = labels.maxOf { measurer.measure(it, style, maxLines = 1).size.width }
        with(density) { (widest.toDp() + 8.dp).coerceAtLeast(40.dp) }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 6.dp
        val capacity = ((maxWidth + gap) / (minWidth + gap)).toInt().coerceAtLeast(1)
        val rows = (labels.size + capacity - 1) / capacity
        val columns = (labels.size + rows - 1) / rows
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            labels.indices.chunked(columns).forEach { indices ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    indices.forEach { index ->
                        val active = index == selectedIndex
                        LiquidButton(
                            modifier = Modifier.weight(1f).semantics { selected = active },
                            onClick = { onSelect(index) },
                            style = if (active) LiquidButtonStyle.Tinted else LiquidButtonStyle.Surface,
                            contentColor = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            minHeight = 40.dp,
                            horizontalPadding = 2.dp
                        ) {
                            Text(
                                labels[index],
                                modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Center,
                                style = style,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}
