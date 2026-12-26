package com.buct.course.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buct.course.manager.ScheduleSettingsManager
import com.buct.course.manager.UserManager
import com.buct.course.network.EmptyClassroom
import com.buct.course.network.EmptyClassroomApi
import com.buct.course.network.EmptyClassroomLocal
import com.buct.course.network.LocalEmptyClassroomStatus
import com.buct.course.network.LocalEmptyClassroom
import com.buct.course.network.LocalEmptyClassroomBuilding
import com.buct.course.network.LocalEmptyClassroomData
import com.buct.course.network.LocalRoomState
import com.buct.course.network.SessionExpiredException
import com.buct.course.schedule.ScheduleDates
import com.buct.course.ui.system.GlassSemesterToggle
import com.buct.course.ui.system.SessionExpiredHint
import com.buct.course.ui.system.SystemDialog
import com.buct.course.ui.system.glassBorderColor
import com.buct.course.ui.system.glassSurfaceColor
import com.buct.course.utils.SessionRepair
import kotlinx.coroutines.CancellationException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

private enum class EmptyClassroomView { LIST, GRID }

private data class GridCell(val roomName: String, val period: Int)

private val GridClassColor = Color(0xFFF24B38)
private val GridConflictColor = Color(0xFF2F86E8)
private val GridTemporaryColor = Color(0xFF19C96B)
private val GridFreeBorder = Color(0xFFD8DCE2)

private const val GridPeriodCount = 12
private val GridRoomLabelWidth = 96.dp
private val GridCellWidth = 21.dp
private val GridCellSize = 20.dp

@Composable
fun EmptyClassroomDialog(
    semester: String,
    week: Int,
    day: Int,
    period: Int,
    onDismiss: () -> Unit,
    allowTimeSwitch: Boolean = false,
    initialCampusId: Int = 2,
    asPage: Boolean = false
) {
    val school = remember { UserManager.getInstance().currentSchool }
    val context = LocalContext.current
    var viewMode by remember { mutableStateOf(EmptyClassroomView.LIST) }
    val sessions = UserManager.getInstance().sessionState
    val session by sessions.state.collectAsState()
    val online = com.buct.course.manager.SyncSettings.enabled(context)
    var campusId by remember { mutableIntStateOf(initialCampusId) }
    var selectedBuilding by remember { mutableStateOf("全部") }
    var selectedFloor by remember { mutableStateOf("全部") }
    var classrooms by remember { mutableStateOf<List<EmptyClassroom>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var expiredCode by remember { mutableStateOf(0) }
    var repairing by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var localFallback by remember {
        mutableStateOf(!online || school == null || school.id == "buct_yjs")
    }
    var fallbackReason by remember { mutableStateOf("") }
    var localData by remember { mutableStateOf<LocalEmptyClassroomData?>(null) }
    var localError by remember { mutableStateOf("") }
    var refreshing by remember { mutableStateOf(false) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    var autoRefreshDone by remember { mutableStateOf(false) }
    var refreshError by remember { mutableStateOf("") }
    var gridBuilding by remember { mutableStateOf("") }
    var displayDay by remember { mutableIntStateOf(day) }
    var selectedCell by remember { mutableStateOf<GridCell?>(null) }

    val dayText = dayLabel(day)
    val gridDayText = dayLabel(displayDay)

    LaunchedEffect(context, semester, school) {
        try {
            localData = EmptyClassroomLocal.load(
                context = context,
                semester = semester,
                allowCache = school != null && school.id != "buct_yjs"
            )
        } catch (e: Exception) {
            localError = e.message ?: "本地课表读取失败"
        }
    }

    LaunchedEffect(refreshNonce, session.token) {
        if (!online || refreshNonce == 0) return@LaunchedEffect
        val currentSchool = school ?: return@LaunchedEffect
        if (currentSchool.id == "buct_yjs") return@LaunchedEffect
        refreshing = true
        refreshError = ""
        try {
            val fresh = EmptyClassroomLocal.refreshFromSchool(context, currentSchool, semester)
            localData = fresh
        } catch (e: CancellationException) {
            throw e
        } catch (e: SessionExpiredException) {
            refreshError = "登录已失效（${e.statusCode}），本地快照未更新"
        } catch (e: Exception) {
            refreshError = friendlyRefreshError(e.message ?: "全校课表更新失败")
        } finally {
            refreshing = false
        }
    }

    LaunchedEffect(viewMode, school, localData) {
        if (viewMode == EmptyClassroomView.GRID &&
            !autoRefreshDone &&
            !localFallback &&
            school != null &&
            school.id != "buct_yjs" &&
            localData != null
        ) {
            autoRefreshDone = true
            refreshNonce++
        }
    }

    LaunchedEffect(day) {
        displayDay = day
        selectedCell = null
    }

    LaunchedEffect(school, semester, week, day, period, campusId, reload, localFallback, session.token) {
        if (localFallback) {
            loading = false
            return@LaunchedEffect
        }
        if (school == null) {
            localFallback = true
            fallbackReason = "未登录教务系统，已切换本地全校课表"
            return@LaunchedEffect
        }
        loading = true
        error = ""
        expiredCode = 0
        try {
            val expected = session.token
            SessionRepair.onPageEntry(context, expected)
            if (!sessions.isCurrent(expected)) return@LaunchedEffect
            classrooms = EmptyClassroomApi.load(school, semester, week, day, period, campusId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SessionExpiredException) {
            classrooms = emptyList()
            expiredCode = e.statusCode
        } catch (e: Exception) {
            classrooms = emptyList()
            localFallback = true
            fallbackReason = "在线查询失败，已切换本地全校课表"
        } finally {
            loading = false
        }
    }

    val allLabel = "全部"
    val buildings = remember(classrooms, localFallback, localData, campusId) {
        if (localFallback) {
            localData?.buildings?.map { it.name }.orEmpty()
        } else {
            // 筛选项不随空闲数量消失。仅用于筛选，绝不拿快照补充实时空位。
            val known = if (campusId == 2 || campusId == 0) {
                localData?.buildings.orEmpty().map { it.name }.filter { it.startsWith("二教") || it.startsWith("一教") }
            } else emptyList()
            (classrooms.map { it.building.trim() } + known).filter { it.isNotBlank() }.distinct()
                .sortedWith(compareBy<String> { buildingFilterRank(it) }.thenBy { it })
        }
    }
    val floors = remember(classrooms, selectedBuilding, localFallback, localData) {
        if (localFallback) {
            localData?.buildings.orEmpty()
                .filter { selectedBuilding == allLabel || it.name == selectedBuilding }
                .flatMap { it.rooms }
                .map { it.floor.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .sortedWith(compareBy<String> { it.toIntOrNull() ?: Int.MAX_VALUE }.thenBy { it })
        } else {
            classrooms.filter { selectedBuilding == allLabel || it.building.trim() == selectedBuilding }
                .map { it.floor.trim() }.filter { it.isNotBlank() }.distinct()
                .sortedWith(compareBy<String> { it.toIntOrNull() ?: Int.MAX_VALUE }.thenBy { it })
        }
    }
    val filteredClassrooms = remember(classrooms, selectedBuilding, selectedFloor) {
        classrooms.filter {
            (selectedBuilding == allLabel || it.building.trim() == selectedBuilding) &&
                (selectedFloor == allLabel || it.floor.trim() == selectedFloor)
        }
    }
    val localFreeRooms = remember(localData, week, day, period, selectedBuilding, selectedFloor) {
        localData?.buildings.orEmpty().flatMap { building ->
            building.rooms.map { room -> building.name to room }
        }.filter { (buildingName, room) ->
            (selectedBuilding == allLabel || buildingName == selectedBuilding) &&
                (selectedFloor == allLabel || room.floor.trim() == selectedFloor) &&
                room.statusAt(week, day, period).state == LocalRoomState.FREE
        }.map { it.second }
    }
    LaunchedEffect(buildings) {
        if (selectedBuilding != allLabel && selectedBuilding !in buildings) selectedBuilding = allLabel
    }
    LaunchedEffect(floors) {
        if (selectedFloor != allLabel && selectedFloor !in floors) selectedFloor = allLabel
    }
    LaunchedEffect(localData) {
        val names = localData?.buildings?.map { it.name }.orEmpty()
        if (names.isNotEmpty() && gridBuilding !in names) {
            gridBuilding = names.firstOrNull { it == "一教A" } ?: names.first()
        }
    }

    Box {
        SystemDialog(
            onDismissRequest = onDismiss,
            presentation = if (asPage) com.buct.course.ui.system.DialogPresentation.Page
                else com.buct.course.ui.system.DialogPresentation.Center,
            title = {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("空闲教室", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            if (viewMode == EmptyClassroomView.GRID) {
                                "第 $week 周 · 星期$gridDayText · 全校课表快照"
                            } else {
                                "第 $week 周 · 星期$dayText · 第 $period 节"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "关闭")
                    }
                }
            }
        ) {
            ViewModeSwitch(
                selected = viewMode,
                onSelect = {
                    viewMode = it
                    selectedCell = null
                }
            )
            Spacer(Modifier.height(10.dp))

                    if (viewMode == EmptyClassroomView.GRID) {
                        SourceBanner(
                            text = buildString {
                                append("本地课表网格 · ")
                                append(localSourceLabel(localData, school?.id == "buct_yjs"))
                                localData?.updatedAt?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
                                if (!localFallback) append(" · 不含临时预约")
                            },
                            detail = refreshError.ifBlank {
                                if (school?.id == "buct_yjs") "研究生默认使用内置 Excel 全校课表" else ""
                            },
                            refreshing = refreshing,
                            onRefresh = if (online && school != null && school.id != "buct_yjs") {
                                { refreshNonce++ }
                            } else null
                        )
                        Spacer(Modifier.height(8.dp))
                    } else if (localFallback) {
                        SourceBanner(
                            text = when {
                                school?.id == "buct_yjs" -> "研究生本地版 · 无需登录本科生教务"
                                fallbackReason.isNotBlank() -> fallbackReason
                                else -> "本地版 · 无需登录本科生教务"
                            },
                            detail = refreshError.ifBlank {
                                if (school?.id == "buct_yjs") {
                                    "研究生默认使用内置 Excel 全校课表"
                                } else {
                                    localData?.updatedAt?.takeIf { it.isNotBlank() }?.let { "本地快照 $it" }.orEmpty()
                                }
                            },
                            refreshing = refreshing,
                            onRefresh = if (online && school != null && school.id != "buct_yjs") {
                                { refreshNonce++ }
                            } else null
                        )
                        Spacer(Modifier.height(8.dp))
                    }

                    if (viewMode == EmptyClassroomView.LIST) {
                        if (!localFallback) {
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                EmptyClassroomApi.campuses.forEach { option ->
                                    GlassChoiceChip(
                                        text = option.label,
                                        selected = campusId == option.id,
                                        onClick = {
                                            if (campusId != option.id) {
                                                campusId = option.id
                                                selectedBuilding = allLabel
                                                selectedFloor = allLabel
                                            }
                                        }
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        FilterSection(
                            label = "教学楼",
                            options = buildings,
                            selected = selectedBuilding,
                            onSelect = { selectedBuilding = it; selectedFloor = allLabel }
                        )
                        Spacer(Modifier.height(6.dp))
                        FilterSection(
                            label = "楼层",
                            options = floors,
                            selected = selectedFloor,
                            onSelect = { selectedFloor = it },
                            format = { floor -> if (floor.endsWith("层")) floor else "${floor}层" }
                        )
                        Spacer(Modifier.height(12.dp))
                        ListContent(
                            localFallback = localFallback,
                            localData = localData,
                            localError = localError,
                            localFreeRooms = localFreeRooms,
                            loading = loading,
                            expiredCode = expiredCode,
                            error = error,
                            repairing = repairing,
                            onRepair = {
                                repairing = true
                                error = ""
                                SessionRepair.repair(context) { outcome ->
                                    repairing = false
                                    if (outcome.ok) {
                                        reload++
                                    } else {
                                        error = outcome.message ?: "更新失败，请稍后重试"
                                    }
                                }
                            },
                            onReload = { reload++ },
                            onClearFilters = {
                                selectedBuilding = allLabel
                                selectedFloor = allLabel
                            },
                            filteredClassrooms = filteredClassrooms,
                            classrooms = classrooms
                        )
                    } else {
                        GridContent(
                            data = localData,
                            localError = localError,
                            building = gridBuilding,
                            onBuildingChange = { gridBuilding = it; selectedCell = null },
                            week = week,
                            day = displayDay,
                            onDayChange = {
                                displayDay = it
                                selectedCell = null
                            },
                            selectedCell = selectedCell,
                            onCellClick = { selectedCell = it }
                        )
                    }
            }
            val verification by com.buct.course.utils.SessionRenewer.verification.collectAsState()
            com.buct.course.ui.system.SecondaryVerificationOverlay(
                state = verification,
                onRememberChange = { com.buct.course.utils.SessionRenewer.setRememberDevice(it) },
                onSendCode = { captcha -> com.buct.course.utils.SessionRenewer.sendSecondarySms(captcha) },
                onSubmit = { code -> com.buct.course.utils.SessionRenewer.submitSecondarySms(code) },
                onDismiss = { com.buct.course.utils.SessionRenewer.cancelVerification() }
            )
        }
    }

@Composable
private fun ViewModeSwitch(
    selected: EmptyClassroomView,
    onSelect: (EmptyClassroomView) -> Unit
) {
    GlassSemesterToggle(
        options = listOf("列表", "课表"),
        selectedIndex = if (selected == EmptyClassroomView.LIST) 0 else 1,
        onSelect = { index ->
            onSelect(if (index == 0) EmptyClassroomView.LIST else EmptyClassroomView.GRID)
        },
        modifier = Modifier.fillMaxWidth().height(38.dp)
    )
}

@Composable
private fun GlassPanel(
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(20.dp),
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(glassSurfaceColor())
            .border(0.5.dp, glassBorderColor(), shape),
        content = content
    )
}

@Composable
private fun GlassChoiceChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                else glassSurfaceColor()
            )
            .border(
                width = 0.5.dp,
                color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.48f)
                else glassBorderColor(),
                shape = shape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@Composable
private fun SourceBanner(
    text: String,
    detail: String = "",
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null
) {
    GlassPanel(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (detail.isNotBlank()) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                    )
                }
            }
            if (refreshing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(17.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else if (onRefresh != null) {
                TextButton(onClick = onRefresh, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) {
                    Text("更新", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun ListContent(
    localFallback: Boolean,
    localData: LocalEmptyClassroomData?,
    localError: String,
    localFreeRooms: List<LocalEmptyClassroom>,
    loading: Boolean,
    expiredCode: Int,
    error: String,
    repairing: Boolean,
    onRepair: () -> Unit,
    onReload: () -> Unit,
    onClearFilters: () -> Unit,
    filteredClassrooms: List<EmptyClassroom>,
    classrooms: List<EmptyClassroom>
) {
    when {
        localFallback && localData == null && localError.isBlank() -> Box(
            Modifier.fillMaxWidth().height(190.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Spacer(Modifier.height(12.dp))
                Text("正在读取本地全校课表…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        localFallback && localError.isNotBlank() -> Box(
            Modifier.fillMaxWidth().height(190.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("本地课表读取失败：$localError", color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onReload) { Text("重试") }
            }
        }
        localFallback -> when {
            localFreeRooms.isEmpty() -> Box(
                Modifier.fillMaxWidth().height(190.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("这个时间没有查到空闲教室", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> {
                Text(
                    "共 ${localFreeRooms.size} 间空闲教室 · 本地快照",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(localFreeRooms, key = { it.name }) { room -> LocalEmptyClassroomRow(room) }
                }
            }
        }
        loading -> Box(Modifier.fillMaxWidth().height(190.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Spacer(Modifier.height(12.dp))
                Text("正在查询空闲教室…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        expiredCode != 0 -> Box(Modifier.fillMaxWidth().height(190.dp), contentAlignment = Alignment.Center) {
            SessionExpiredHint(
                title = "登录状态已失效（$expiredCode）",
                subtitle = error.ifBlank { "教务登录过期了，更新一下就能继续查" },
                repairing = repairing,
                onRepair = onRepair
            )
        }
        error.isNotBlank() -> Box(Modifier.fillMaxWidth().height(190.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(error, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onReload) { Text("重试") }
            }
        }
        classrooms.isEmpty() -> Box(Modifier.fillMaxWidth().height(190.dp), contentAlignment = Alignment.Center) {
            Text("这个时间没有查到空闲教室", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        filteredClassrooms.isEmpty() -> Box(Modifier.fillMaxWidth().height(190.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("教务未返回符合条件的空教室，可切换课表查看占用情况", color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = onClearFilters) { Text("清除筛选") }
            }
        }
        else -> {
            Text(
                "共 ${filteredClassrooms.size} 间空闲教室",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredClassrooms, key = { it.id }) { room -> EmptyClassroomRow(room) }
            }
        }
    }
}

@Composable
private fun GridContent(
    data: LocalEmptyClassroomData?,
    localError: String,
    building: String,
    onBuildingChange: (String) -> Unit,
    week: Int,
    day: Int,
    onDayChange: (Int) -> Unit,
    selectedCell: GridCell?,
    onCellClick: (GridCell) -> Unit
) {
    when {
        data == null && localError.isBlank() -> Box(
            Modifier.fillMaxWidth().height(260.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Spacer(Modifier.height(12.dp))
                Text("正在读取本地全校课表…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        data == null -> Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
            Text("本地课表读取失败：$localError", color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        }
        data.buildings.isEmpty() -> Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
            Text("本地课表没有可用教室", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        else -> GridBody(
            data = data,
            building = building,
            onBuildingChange = onBuildingChange,
            week = week,
            day = day,
            onDayChange = onDayChange,
            selectedCell = selectedCell,
            onCellClick = onCellClick
        )
    }
}

@Composable
private fun GridBody(
    data: LocalEmptyClassroomData,
    building: String,
    onBuildingChange: (String) -> Unit,
    week: Int,
    day: Int,
    onDayChange: (Int) -> Unit,
    selectedCell: GridCell?,
    onCellClick: (GridCell) -> Unit
) {
    val buildingData: LocalEmptyClassroomBuilding? = data.buildings.firstOrNull { it.name == building }
        ?: data.buildings.firstOrNull()
    if (buildingData == null) return

    val semesterStart = remember { ScheduleSettingsManager.getInstance().semesterStartDate }
    val dateText = remember(week, day, semesterStart) {
        gridDateLabel(week, day, semesterStart)
    }
    val horizontalScroll = rememberScrollState()

    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        data.buildings.forEach { item ->
            GlassChoiceChip(
                text = item.name,
                selected = item.name == buildingData.name,
                onClick = { onBuildingChange(item.name) }
            )
        }
    }
    Spacer(Modifier.height(8.dp))

    GlassPanel(Modifier.fillMaxWidth(), RoundedCornerShape(16.dp)) {
        DayNavigator(
            day = day,
            week = week,
            dateText = dateText,
            onPrevious = { onDayChange(day - 1) },
            onNext = { onDayChange(day + 1) }
        )
    }
    Spacer(Modifier.height(8.dp))

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "教室",
                modifier = Modifier.width(GridRoomLabelWidth),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(Modifier.horizontalScroll(horizontalScroll), horizontalArrangement = Arrangement.Start) {
                repeat(GridPeriodCount) { index ->
                    Box(Modifier.width(GridCellWidth), contentAlignment = Alignment.Center) {
                        Text(
                            "%02d".format(index + 1),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        GlassPanel(
            Modifier.fillMaxWidth(),
            RoundedCornerShape(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GridLegendItem(GridClassColor, "有课")
                GridLegendItem(GridConflictColor, "冲突")
                GridLegendItem(GridTemporaryColor, "临时活动")
                GridLegendItem(Color.Transparent, "空闲", bordered = true)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            buildingData.name,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(6.dp))

        val statusMap = remember(buildingData.rooms, week, day) {
            buildingData.rooms.associate { room ->
                room.name to (1..GridPeriodCount).associateWith { period ->
                    room.statusAt(week, day, period)
                }
            }
        }

        selectedCell?.let { cell ->
            val room = buildingData.rooms.firstOrNull { it.name == cell.roomName }
            val status = room?.statusAt(week, day, cell.period)
            if (status != null) {
                GridSelectionDetail(roomName = cell.roomName, period = cell.period, status = status)
                Spacer(Modifier.height(6.dp))
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 390.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            items(buildingData.rooms, key = { it.name }) { room ->
                GridRoomRow(
                    room = room,
                    statuses = statusMap[room.name].orEmpty(),
                    selectedCell = selectedCell,
                    horizontalScroll = horizontalScroll,
                    onCellClick = onCellClick
                )
            }
        }
    }
}

@Composable
private fun DayNavigator(
    day: Int,
    week: Int,
    dateText: String,
    onPrevious: () -> Unit,
    onNext: () -> Unit
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onPrevious, enabled = day > 1) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("前一天", style = MaterialTheme.typography.labelMedium)
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = buildString {
                    append("周${dayLabel(day)}")
                    if (dateText.isNotBlank()) append("\n").append(dateText)
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                lineHeight = 20.sp
            )
            Text(
                "第 $week 周",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        TextButton(onClick = onNext, enabled = day < 7) {
            Text("后一天", style = MaterialTheme.typography.labelMedium)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun GridLegendItem(color: Color, label: String, bordered: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        val shape = RoundedCornerShape(2.dp)
        val base = Modifier.size(13.dp).clip(shape).background(color)
        Box(if (bordered) base.border(1.dp, GridFreeBorder, shape) else base)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun GridRoomRow(
    room: LocalEmptyClassroom,
    statuses: Map<Int, LocalEmptyClassroomStatus>,
    selectedCell: GridCell?,
    horizontalScroll: androidx.compose.foundation.ScrollState,
    onCellClick: (GridCell) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.width(GridRoomLabelWidth).padding(end = 6.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                room.name,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (room.floor.isNotBlank()) {
                Text(
                    "${room.floor}层",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Row(Modifier.horizontalScroll(horizontalScroll)) {
            repeat(GridPeriodCount) { index ->
                val period = index + 1
                val status = statuses[period]
                val state = status?.state ?: LocalRoomState.FREE
                val isSelected = selectedCell?.roomName == room.name && selectedCell.period == period
                val shape = RoundedCornerShape(3.dp)
                var cellModifier = Modifier.width(GridCellWidth).height(32.dp)
                    .padding(horizontal = 1.dp, vertical = 3.dp)
                    .clip(shape)
                    .background(gridStateColor(state))
                cellModifier = if (isSelected) {
                    cellModifier.border(2.dp, MaterialTheme.colorScheme.primary, shape)
                } else {
                    cellModifier.border(1.dp, GridFreeBorder, shape)
                }
                Box(
                    modifier = cellModifier.clickable { onCellClick(GridCell(room.name, period)) }
                )
            }
        }
    }
}

@Composable
private fun GridSelectionDetail(
    roomName: String,
    period: Int,
    status: LocalEmptyClassroomStatus
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            Text(
                "$roomName · 第 $period 节 · ${stateLabel(status.state)}",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold
            )
            val detail = when (status.state) {
                LocalRoomState.FREE -> "这一节没有课"
                else -> status.entries.joinToString("；") { entry ->
                    listOfNotNull(
                        entry.course.ifBlank { "未命名课程" },
                        entry.teacher.ifBlank { null },
                        entry.className.ifBlank { null }
                    ).joinToString(" · ")
                }
            }
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun gridStateColor(state: LocalRoomState): Color = when (state) {
    LocalRoomState.CLASS -> GridClassColor
    LocalRoomState.CONFLICT -> GridConflictColor
    LocalRoomState.FREE -> Color.White
}

private fun stateLabel(state: LocalRoomState): String = when (state) {
    LocalRoomState.CLASS -> "有课"
    LocalRoomState.CONFLICT -> "冲突"
    LocalRoomState.FREE -> "空闲"
}

private fun dayLabel(day: Int): String =
    listOf("一", "二", "三", "四", "五", "六", "日").getOrElse(day - 1) { day.toString() }

private fun gridDateLabel(week: Int, day: Int, semesterStartMillis: Long): String {
    if (semesterStartMillis <= 0L || week <= 0) return ""
    return runCatching {
        val monday = ScheduleDates.mondayOfWeek(semesterStartMillis)
        monday.add(Calendar.DAY_OF_YEAR, (week - 1) * 7 + day - 1)
        SimpleDateFormat("M月d日", Locale.CHINA).format(monday.time)
    }.getOrDefault("")
}

private fun friendlyRefreshError(message: String): String =
    message.replace("N219933", "本科生教务")
        .replace(Regex("https?://\\S+"), "教务系统")

private fun localSourceLabel(data: LocalEmptyClassroomData?, isGraduate: Boolean): String {
    if (isGraduate) return "内置全校课表（Excel）"
    val source = data?.source.orEmpty().trim()
    return when {
        source.contains("N219933", ignoreCase = true) -> "本科生教务全校课表"
        source.contains("全校课表查询", ignoreCase = true) -> "本科生教务全校课表"
        source.isBlank() -> "内置全校课表（Excel）"
        else -> source
    }
}

private fun buildingFilterRank(name: String): Int {
    val value = name.trim()
    return when {
        value == "教学楼" -> 0
        value == "实验楼" -> 1
        value == "体育馆" -> 2
        value.contains("第一教学楼") -> 3
        value.contains("第二教学楼") -> 4
        else -> 5
    }
}

@Composable
private fun EmptyClassroomRow(room: EmptyClassroom) {
    val location = listOf(room.building, room.campus, room.floor.takeIf { it.isNotBlank() }?.let { "${it}层" } ?: "")
        .filter { it.isNotBlank() }
        .joinToString(" · ")
    GlassPanel(
        Modifier.fillMaxWidth(),
        RoundedCornerShape(18.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(room.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                if (location.isNotBlank()) {
                    Text(location, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (room.code.isNotBlank() && room.code != room.name) {
                    Text("编号 ${room.code}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${room.seats} 座", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                Text(room.type.ifBlank { "教室" }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun LocalEmptyClassroomRow(room: LocalEmptyClassroom) {
    val location = listOf(room.building, room.floor.takeIf { it.isNotBlank() }?.let { "${it}层" } ?: "")
        .filter { it.isNotBlank() }
        .joinToString(" · ")
    GlassPanel(
        Modifier.fillMaxWidth(),
        RoundedCornerShape(18.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(room.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                if (location.isNotBlank()) {
                    Text(location, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("本地课表快照", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("空闲", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = GridTemporaryColor)
        }
    }
}

@Composable
private fun FilterSection(
    label: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    format: (String) -> String = { it }
) {
    if (options.isEmpty()) return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            modifier = Modifier.width(56.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GlassChoiceChip(
                text = "全部",
                selected = selected == "全部",
                onClick = { onSelect("全部") }
            )
            options.forEach { option ->
                GlassChoiceChip(
                    text = format(option),
                    selected = selected == option,
                    onClick = { onSelect(option) }
                )
            }
        }
    }
}


