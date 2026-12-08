package com.buct.course.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buct.course.network.LocalEmptyClassroom
import com.buct.course.network.LocalEmptyClassroomData
import com.buct.course.network.LocalRoomState
import com.buct.course.ui.system.glassBorderColor
import com.buct.course.ui.system.glassSurfaceColor

private val dayLabels = listOf("一", "二", "三", "四", "五", "六", "日")

/**
 * 单间教室的一周课表。数据来自随包的全校课表快照：
 * 空格=空闲，主题色=有课，红色=不同老师同时占用。
 */
@Composable
fun ClassroomTimetableBody(
    data: LocalEmptyClassroomData,
    week: Int,
    onWeekChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val buildings = remember(data) { data.buildings.filter { it.rooms.isNotEmpty() } }
    var buildingName by rememberSaveable(data.semester) {
        mutableStateOf(buildings.firstOrNull()?.name.orEmpty())
    }
    val building = buildings.firstOrNull { it.name == buildingName } ?: buildings.firstOrNull()
    val rooms = building?.rooms.orEmpty()
    var roomName by rememberSaveable(data.semester, buildingName) {
        mutableStateOf(rooms.firstOrNull()?.name.orEmpty())
    }
    val room = rooms.firstOrNull { it.name == roomName } ?: rooms.firstOrNull()

    Column(modifier = modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (building == null || room == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "本地全校课表还没有教室数据，先到课表页同步一次。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            return@Column
        }

        // 楼宇
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            buildings.forEach { b ->
                Pill(
                    text = b.name,
                    selected = b.name == building.name,
                    onClick = { buildingName = b.name }
                )
            }
        }

        // 教室
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            rooms.forEach { r ->
                Pill(
                    text = r.name,
                    selected = r.name == room.name,
                    onClick = { roomName = r.name }
                )
            }
        }

        // 周次
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "${room.name} · 第 $week 周",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface
            )
            WeekStep(enabled = week > 1, left = true) { onWeekChange(week - 1) }
            WeekStep(enabled = week < 20, left = false) { onWeekChange(week + 1) }
        }

        // 表头
        Row(Modifier.fillMaxWidth()) {
            Box(Modifier.width(30.dp))
            dayLabels.forEach { d ->
                Text(
                    "周$d",
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            items((1..12).toList()) { period ->
                Row(
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        period.toString().padStart(2, '0'),
                        modifier = Modifier.width(30.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    (1..7).forEach { day ->
                        val status = room.statusAt(week, day, period)
                        val shape = RoundedCornerShape(7.dp)
                        val background = when (status.state) {
                            LocalRoomState.FREE -> glassSurfaceColor()
                            LocalRoomState.CLASS -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                            LocalRoomState.CONFLICT -> Color(0xFFFF453A).copy(alpha = 0.16f)
                        }
                        val textColor = when (status.state) {
                            LocalRoomState.FREE -> MaterialTheme.colorScheme.onSurfaceVariant
                            LocalRoomState.CLASS -> MaterialTheme.colorScheme.primary
                            LocalRoomState.CONFLICT -> Color(0xFFFF453A)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .padding(horizontal = 1.5.dp)
                                .clip(shape)
                                .background(background)
                                .border(0.5.dp, glassBorderColor(), shape)
                                .padding(2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (status.state != LocalRoomState.FREE) {
                                Text(
                                    text = status.entries.firstOrNull()?.course.orEmpty(),
                                    fontSize = 8.sp,
                                    lineHeight = 9.sp,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                    color = textColor
                                )
                            }
                        }
                    }
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LegendDot(glassSurfaceColor(), "空闲")
                    LegendDot(MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), "有课")
                    LegendDot(Color(0xFFFF453A).copy(alpha = 0.5f), "冲突")
                }
            }
        }
    }
}

@Composable
private fun Pill(text: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.primary else glassSurfaceColor())
            .border(0.5.dp, if (selected) MaterialTheme.colorScheme.primary else glassBorderColor(), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp)
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            ),
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun WeekStep(enabled: Boolean, left: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(glassSurfaceColor())
            .border(0.5.dp, glassBorderColor(), RoundedCornerShape(50))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp)
    ) {
        Icon(
            if (left) Icons.Filled.KeyboardArrowLeft else Icons.Filled.KeyboardArrowRight,
            contentDescription = if (left) "上一周" else "下一周",
            tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(18.dp).height(18.dp)
        )
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            Modifier
                .width(9.dp)
                .height(9.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(color)
                .border(0.5.dp, glassBorderColor(), RoundedCornerShape(2.dp))
        )
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
