package com.buct.course.ui.screen

import com.buct.course.ui.theme.ModuleMotion

import androidx.compose.foundation.interaction.MutableInteractionSource
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.buct.course.ui.system.GlassCircleButton
import com.buct.course.ui.system.LocalAppBackdrop
import com.buct.course.ui.system.isBackdropSupported
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.buct.course.manager.TrackedCourse
import com.buct.course.manager.isFullClass
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.buct.course.model.Course
import com.buct.course.network.viewOnlyReason
import com.buct.course.academic.catalogGroupKey
import com.buct.course.academic.catalogSelectionKey
import com.buct.course.utils.CourseParser
import com.buct.course.ui.system.GlassPullRefreshBox
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemCard
import com.buct.course.ui.system.SystemCompactSegmentedControl
import com.buct.course.ui.system.SystemEmptyState
import com.buct.course.ui.system.SystemLoadingState
import com.buct.course.ui.system.SystemStatusBadge
import com.buct.course.ui.system.SystemTone
import com.buct.course.ui.theme.NeuPrimary
import com.buct.course.ui.theme.MotionEasing
import com.buct.course.ui.theme.MotionSpecs
import com.buct.course.ui.theme.MotionSpring
import com.buct.course.ui.theme.SemanticDanger
import com.buct.course.ui.theme.SemanticSuccess
import com.buct.course.ui.theme.SemanticWarning

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
@Suppress("UNUSED_PARAMETER")
fun CourseListScreen(
    courses: List<Course>,
    isLoading: Boolean,
    onRefresh: () -> Unit,
    onSearch: (String) -> Unit,
    onCourseSelect: (Course) -> Unit,
    onAutoGrab: (Course) -> Unit,
    onBatchSelect: (List<Course>) -> Unit = {},
    isBatchSelecting: Boolean = false,
    onFetchDetails: (List<Course>, (Boolean) -> Unit) -> Unit = { _, callback -> callback(true) },
    detailsGeneration: Int? = null,
    isDetailsReady: Boolean = false,
    onAddToQueue: (Course) -> Unit = {},
    onSetTargetCourse: (Course) -> Unit = {},
    onSetFuzzyMatchTarget: ((String, String, String?, String?) -> Unit)? = null,
    isMultiSelectMode: Boolean = false,
    selectedClassIds: Set<String> = emptySet(),
    onToggleSelection: (String, Boolean) -> Unit = { _, _ -> },
    onEnterMultiSelect: (String) -> Unit = {},
    // 筛选相关
    showFilterPanel: Boolean = false,
    filterAnchor: Offset? = null,
    onToggleFilterPanel: () -> Unit = {},
    activeFilter: com.buct.course.model.CourseFilter? = null,
    draftFilter: com.buct.course.model.CourseFilter = com.buct.course.model.CourseFilter(),
    onDraftFilterChange: (com.buct.course.model.CourseFilter) -> Unit = {},
    onFilterApply: () -> Unit = {},
    onFilterClear: () -> Unit = {},
    isFilterLoading: Boolean = false,
    isFilterOptionsLoading: Boolean = false,
    filterOptionsMessage: String = "筛选条件加载失败，请下拉刷新重试",
    filterCategories: List<CourseParser.FilterCategory> = emptyList(),
    showTargetAction: Boolean = true,
    categoryNames: List<String> = emptyList(),
    selectedCategory: String? = null,
    onCategorySelected: (String) -> Unit = {},
    hasSearchQuery: Boolean = false,
    catalogMessage: String? = null,
    detailErrors: Map<String, String> = emptyMap(),
    trackedCourse: TrackedCourse? = null,
    onOpenWorkbench: (() -> Unit)? = null
) {
    val reduceMotion = com.buct.course.ui.system.rememberGlassAccessibilityMode().reduceMotion
    val listState = key(selectedCategory) { rememberLazyListState() }
    var filterContainerBounds by remember { mutableStateOf(Rect.Zero) }
    // 本科详情必须从当前轮次加载，不能在进程重建后仅恢复展开标记。
    val expandedGroups = if (detailsGeneration != null) {
        remember(detailsGeneration) { mutableStateMapOf<String, Boolean>() }
    } else rememberSaveable(saver = mapSaver(
        save = { it.toMap() },
        restore = { saved -> mutableStateMapOf<String, Boolean>().apply {
            saved.forEach { (key, value) -> put(key, value as Boolean) }
        } }
    )) { mutableStateMapOf<String, Boolean>() }
    val loadingGroups = remember(detailsGeneration) { mutableStateMapOf<String, Boolean>() }
    val loadedGroups = remember(detailsGeneration) { mutableStateMapOf<String, Boolean>() }

    val groupedCourses = courses.groupBy { it.catalogGroupKey() to it.name.orEmpty() }.toList()

    // 课程列表的捕获层。筛选面板是列表的【兄弟】节点、不在这一层内，
    // 所以采样「壁纸 + 这一层」不构成自采样，面板边缘能真实折射课程卡片。
    // 注意不能取 LocalModalBackdrop：那一层的捕获范围包含整个页面内容（面板也在里面），
    // 取它等于自采样 -> RenderThread 死循环 -> native SIGSEGV。
    val wallpaperBackdrop = LocalAppBackdrop.current
    val listBackdrop = if (wallpaperBackdrop != null && isBackdropSupported()) {
        rememberLayerBackdrop()
    } else {
        null
    }
    val panelBackdrop = if (wallpaperBackdrop != null && listBackdrop != null) {
        rememberCombinedBackdrop(wallpaperBackdrop, listBackdrop)
    } else {
        null
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
    ) {
        if (categoryNames.isNotEmpty()) {
            CourseCategoryTabs(categoryNames, selectedCategory, onCategorySelected)
        }
        if (trackedCourse != null && onOpenWorkbench != null) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClick = onOpenWorkbench)
                    .testTag("course-tracking-summary")
                    .padding(horizontal = PagePadding + 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.MyLocation, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(17.dp))
                Text("已跟踪 · ${trackedCourse.name}", Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                Text("去工作台 ›", style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            }
        }
        if (catalogMessage != null && courses.isNotEmpty()) {
            Text(
                catalogMessage,
                Modifier.padding(horizontal = PagePadding, vertical = 6.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
        }
        if (isBatchSelecting) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp),
                color = NeuPrimary,
                trackColor = MaterialTheme.colorScheme.secondaryContainer
            )
        }

        // 筛选入口在顶栏（CourseListRoute 的芯片组），这里不再有那条居中把手带。
        // 已激活筛选标签栏
        if (activeFilter != null && !activeFilter.isEmpty()) {
            ActiveFilterBar(
                filter = activeFilter,
                filterCategories = filterCategories,
                onClear = onFilterClear,
                isLoading = isFilterLoading
            )
        }

        // 列表与筛选浮层同属一个 Box：面板浮在列表之上，不占布局高度，
        // 于是展开筛选不再把列表整体顶下去、列表滚动位置也不会被打断。
        Box(modifier = Modifier.fillMaxSize().onGloballyPositioned { filterContainerBounds = it.boundsInWindow() }) {
            GlassPullRefreshBox(
                isRefreshing = isLoading,
                onRefresh = onRefresh,
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (listBackdrop != null) Modifier.layerBackdrop(listBackdrop) else Modifier
                    )
            ) {
                when {
                    isLoading && courses.isEmpty() -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            SystemLoadingState(text = "正在加载${selectedCategory ?: "课程列表"}…")
                        }
                    }

                    courses.isEmpty() -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            val filtered = hasSearchQuery || activeFilter?.isEmpty() == false
                            SystemEmptyState(
                                title = when {
                                    catalogMessage != null -> "课程暂未加载完成"
                                    filtered -> "没有匹配的课程"
                                    selectedCategory != null -> "本分类暂无课程"
                                    else -> "暂无可选课程"
                                },
                                message = catalogMessage ?: when {
                                    filtered && categoryNames.size > 1 -> "试试切换分类或调整查询条件"
                                    filtered -> "试试调整查询条件"
                                    else -> "下拉刷新获取最新数据"
                                }
                            )
                        }
                    }

                    else -> {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = PagePadding,
                                end = PagePadding,
                                top = PagePadding,
                                bottom = com.buct.course.ui.system.LocalAppOverlayBottomInset.current + 24.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(
                                groupedCourses,
                                key = { (group, _) -> group.first.length.toString() + ":" + group.first + group.second },
                                contentType = { "course-group" }
                            ) { (key, classes) ->
                                val courseId = classes.firstOrNull()?.courseId.orEmpty()
                                val groupId = key.first
                                val courseName = key.second
                                val isExpanded = expandedGroups[groupId] == true

                                CourseGroupItem(
                                    modifier = if (reduceMotion) Modifier else Modifier.animateItem(
                                        fadeInSpec = null,
                                        placementSpec = MotionSpring.snappy(),
                                        fadeOutSpec = tween(ModuleMotion.ExitMillis)
                                    ),
                                    courseId = courseId,
                                    courseName = courseName,
                                    classes = classes,
                                    isExpanded = isExpanded,
                                    isTracked = trackedCourse?.matches(classes.first()) == true,
                                    isLoading = loadingGroups[groupId] == true,
                                    isDetailsReady = isDetailsReady,
                                    detailError = detailErrors[groupId],
                                    onExpandClick = {
                                        if (loadingGroups[groupId] == true) return@CourseGroupItem
                                        if (!isExpanded && loadedGroups[groupId] != true) {
                                            loadingGroups[groupId] = true
                                            onFetchDetails(classes) { success ->
                                                loadingGroups[groupId] = false
                                                if (success) {
                                                    loadedGroups[groupId] = true
                                                    expandedGroups[groupId] = true
                                                }
                                            }
                                        } else {
                                            expandedGroups[groupId] = !isExpanded
                                        }
                                    },
                                    isMultiSelectMode = isMultiSelectMode,
                                    selectedClassIds = selectedClassIds,
                                    onToggleSelection = onToggleSelection,
                                    onEnterMultiSelect = onEnterMultiSelect,
                                    onCourseSelect = onCourseSelect,
                                    onAutoGrab = onAutoGrab,
                                    onAddToQueue = onAddToQueue,
                                    onSetTargetCourse = onSetTargetCourse,
                                    showTargetAction = showTargetAction,
                                    onSetFuzzyMatchTarget = onSetFuzzyMatchTarget.takeIf { isDetailsReady }
                                )
                            }
                        }
                    }
                }
            }

            // 点面板外关闭 + 筛选浮层。抽成 BoxScope 扩展是有原因的：
            // ColumnScope 与 BoxScope 都带 @LayoutScopeMarker，在 Column 里再嵌 Box 时
            // AnimatedVisibility 会解析到 ColumnScope 那个重载、而该 receiver 已被
            // DslMarker 屏蔽，直接编译不过。函数里只有 BoxScope，解析到顶层重载。
            FilterPanelOverlay(
                visible = showFilterPanel,
                draftFilter = draftFilter,
                onDraftFilterChange = onDraftFilterChange,
                onFilterApply = onFilterApply,
                onFilterClear = onFilterClear,
                filterCategories = filterCategories,
                isFilterOptionsLoading = isFilterOptionsLoading,
                filterOptionsMessage = filterOptionsMessage,
                panelBackdrop = panelBackdrop,
                anchor = filterAnchor,
                containerBounds = filterContainerBounds,
                onDismiss = onToggleFilterPanel
            )
        }
    }
}

/** 沿用财务页的玻璃分段栏。大字或额外分类放不下时，使用筛选面板的玻璃标签。 */
@Composable
internal fun CourseCategoryTabs(names: List<String>, selected: String?, onSelect: (String) -> Unit) {
    if (names.size < 2) return
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.ExtraBold)
    val needed = remember(names, measurer, style, density) {
        val widest = names.maxOf { measurer.measure(it, style, maxLines = 1).size.width }
        with(density) { 6.dp + (widest.toDp() + 14.dp) * names.size }
    }
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(horizontal = PagePadding).padding(top = 8.dp)
            .testTag("course-categories")
    ) {
        if (maxWidth >= needed) {
            SystemCompactSegmentedControl(
                options = names,
                selectedIndex = names.indexOf(selected).coerceAtLeast(0),
                onSelect = { onSelect(names[it]) },
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            // 续期、返回可选页或系统字号变化时，让恢复的分类也出现在可见区域。
            val selectedTab = remember { BringIntoViewRequester() }
            LaunchedEffect(names, selected, maxWidth, density) {
                // BoxWithConstraints 在测量时才创建子项，等布局完成后再取选中标签的位置。
                androidx.compose.runtime.withFrameNanos { }
                selectedTab.bringIntoView()
            }
            Row(
                modifier = Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                names.forEach { name ->
                    val active = selected == name
                    Box(
                        Modifier.heightIn(min = 44.dp)
                            .then(if (active) Modifier.bringIntoViewRequester(selectedTab) else Modifier)
                            .selectable(active, role = Role.Tab, onClick = { onSelect(name) }),
                        contentAlignment = Alignment.Center
                    ) {
                        GlassFilterChip(name, active)
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxScope.FilterPanelOverlay(
    visible: Boolean,
    draftFilter: com.buct.course.model.CourseFilter,
    onDraftFilterChange: (com.buct.course.model.CourseFilter) -> Unit,
    onFilterApply: () -> Unit,
    onFilterClear: () -> Unit,
    filterCategories: List<CourseParser.FilterCategory>,
    isFilterOptionsLoading: Boolean,
    filterOptionsMessage: String,
    panelBackdrop: com.kyant.backdrop.Backdrop?,
    anchor: Offset?,
    containerBounds: Rect,
    onDismiss: () -> Unit
) {
    val reduced = com.buct.course.ui.system.rememberGlassAccessibilityMode().reduceMotion
    val padding = with(LocalDensity.current) { PagePadding.toPx() }
    val anchorX = anchor?.let { ((it.x - containerBounds.left - padding) / (containerBounds.width - 2 * padding).coerceAtLeast(1f)).coerceIn(0f, 1f) } ?: 1f
    val origin = TransformOrigin(anchorX, 0f)
    // 极轻压暗让列表读起来被推远——不做重压暗：把手和顶部区域在这个 Box 之外，
    // 盖不到，深压暗会在分界处露出一条硬边。
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(180)),
        exit = fadeOut(animationSpec = tween(140))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.10f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
        )
    }

    // The untransformed list bounds and measured trigger center define the reveal anchor.
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(Alignment.TopCenter),
        enter = fadeIn(animationSpec = tween(if (reduced) 0 else com.buct.course.ui.theme.MotionProfile.IconMillis)) +
            scaleIn(
                initialScale = if (reduced) 1f else 0.96f,
                transformOrigin = origin,
                animationSpec = com.buct.course.ui.theme.MotionProfile.hierarchySpring()
            ),
        exit = fadeOut(animationSpec = tween(120, easing = MotionEasing.Accelerate)) +
            scaleOut(
                targetScale = if (reduced) 1f else 0.97f,
                transformOrigin = origin,
                animationSpec = tween(160, easing = MotionEasing.Accelerate)
            )
    ) {
        CourseFilterPanel(
            filter = draftFilter,
            onFilterChange = onDraftFilterChange,
            onApply = onFilterApply,
            onClear = onFilterClear,
            filterCategories = filterCategories,
            isLoading = isFilterOptionsLoading,
            emptyMessage = filterOptionsMessage,
            sampleBackdrop = panelBackdrop,
            onDismiss = onDismiss,
            modifier = Modifier.padding(horizontal = PagePadding, vertical = 4.dp)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CourseGroupItem(
    courseId: String,
    courseName: String,
    classes: List<Course>,
    isExpanded: Boolean,
    isTracked: Boolean = false,
    isLoading: Boolean = false,
    isDetailsReady: Boolean = false,
    detailError: String? = null,
    onExpandClick: () -> Unit,
    isMultiSelectMode: Boolean,
    selectedClassIds: Set<String>,
    onToggleSelection: (String, Boolean) -> Unit,
    onEnterMultiSelect: (String) -> Unit,
    onCourseSelect: (Course) -> Unit,
    onAutoGrab: (Course) -> Unit,
    onAddToQueue: (Course) -> Unit = {},
    onSetTargetCourse: (Course) -> Unit = {},
    onSetFuzzyMatchTarget: ((String, String, String?, String?) -> Unit)? = null,
    showTargetAction: Boolean = true,
    modifier: Modifier = Modifier
) {
    val firstCourse = classes.firstOrNull()
    val reduced = com.buct.course.ui.system.rememberGlassAccessibilityMode().reduceMotion
    val credits = firstCourse?.credit ?: "0.0"
    val hasSelected = classes.any { it.isSelected }
    val hasUnknownCapacity = classes.any { it.completeParams["academic_capacity_known"] == "false" || it.completeParams["academic_selected_known"] == "false" }
    val hasAvailableSeat = classes.any { !it.isSelected && it.completeParams["academic_capacity_known"] != "false" &&
        it.completeParams["academic_selected_known"] != "false" && (it.capacity <= 0 || it.selected < it.capacity) }
    val cardBorderColor by animateColorAsState(
        targetValue = when {
            isTracked -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
            hasSelected -> SemanticSuccess.copy(alpha = 0.35f)
            hasAvailableSeat -> NeuPrimary.copy(alpha = 0.25f)
            else -> MaterialTheme.colorScheme.outlineVariant
        },
        animationSpec = MotionSpecs.standard(),
        label = "courseGroupBorder"
    )
    SystemCard(
        modifier = modifier.fillMaxWidth(),
        backgroundColor = MaterialTheme.colorScheme.surface,
        borderColor = cardBorderColor,
        contentPadding = PaddingValues(0.dp)
    ) {
        Column {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = isDetailsReady && !isLoading, onClick = onExpandClick)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = courseName,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (hasSelected || !hasAvailableSeat) {
                                SystemStatusBadge(
                                    text = when { hasSelected -> "已选"; hasUnknownCapacity -> "名额未公布"; else -> "已满" },
                                    tone = when { hasSelected -> SystemTone.Success; hasUnknownCapacity -> SystemTone.Neutral; else -> SystemTone.Warning }
                                )
                            }
                            Text(
                                text = "$credits 学分 · ${classes.size} 个教学班",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (detailError != null && !isExpanded && !isLoading) {
                                Text(
                                    text = detailError,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (onSetFuzzyMatchTarget != null && !hasSelected) {
                            TextButton(
                                onClick = {
                                    val scopeId = firstCourse?.completeParams?.get("academic_scope_id") ?: firstCourse?._xkkz_id
                                    onSetFuzzyMatchTarget(courseId, courseName, scopeId, firstCourse?.kklxdm)
                                },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("track-course-$courseId")
                                    .semantics { contentDescription = if (isTracked) "已跟踪，查看工作台" else "设为监控目标" },
                                contentPadding = PaddingValues(horizontal = 6.dp)
                            ) {
                                Text(if (isTracked) "已跟踪" else "跟踪", maxLines = 1,
                                    fontWeight = if (isTracked) FontWeight.Bold else FontWeight.Medium)
                            }
                        }

                        IconButton(onClick = onExpandClick, enabled = isDetailsReady && !isLoading) {
                            com.buct.course.ui.system.AnimatedLineIcon(
                                com.buct.course.ui.system.AnimatedIconSpec.Expand, Modifier.size(20.dp),
                                state = when {
                                    isLoading -> com.buct.course.ui.system.IconVisualState.Running
                                    isExpanded -> com.buct.course.ui.system.IconVisualState.Expanded
                                    else -> com.buct.course.ui.system.IconVisualState.Idle
                                },
                                description = if (isLoading) "加载教学班" else if (isExpanded) "收起教学班" else "展开教学班",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = isExpanded,
                enter = if (reduced) androidx.compose.animation.EnterTransition.None else expandVertically(
                    expandFrom = Alignment.Top,
                    animationSpec = spring(
                        dampingRatio = 0.86f,
                        stiffness = 420f,
                        visibilityThreshold = IntSize.VisibilityThreshold
                    )
                ) + fadeIn(animationSpec = tween(170)) + scaleIn(
                    initialScale = 0.97f,
                    transformOrigin = TransformOrigin(0.5f, 0f),
                    animationSpec = MotionSpring.liquidSettle()
                ),
                exit = ModuleMotion.collapse(reduced)
            ) {
                Column(
                    modifier = Modifier.padding(bottom = 4.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    classes.forEachIndexed { index, course ->
                        TeachingClassRow(
                            course = course,
                            isMultiSelectMode = isMultiSelectMode,
                            isChecked = course.catalogSelectionKey() in selectedClassIds,
                            onToggleSelection = { onToggleSelection(course.catalogSelectionKey(), it) },
                            onLongClick = { onEnterMultiSelect(course.catalogSelectionKey()) },
                            onClick = { onCourseSelect(course) },
                            onAutoGrab = { onAutoGrab(course) },
                            onAddToQueue = { onAddToQueue(course) },
                            onSetTargetCourse = { onSetTargetCourse(course) },
                            showTargetAction = showTargetAction
                        )
                        if (index < classes.size - 1) {
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun TeachingClassRow(
    course: Course,
    isMultiSelectMode: Boolean,
    isChecked: Boolean,
    onToggleSelection: (Boolean) -> Unit,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
    onAutoGrab: () -> Unit,
    onAddToQueue: () -> Unit = {},
    onSetTargetCourse: () -> Unit = {},
    showTargetAction: Boolean = true
) {
    val viewOnly = course.viewOnlyReason() != null
    val teacher = course.teacher.ifBlank { "未提供教师" }
    val displayName = course.jxbmc.ifBlank { teacher }
    val capacityColor = when {
        course.completeParams["academic_capacity_known"] == "false" || course.completeParams["academic_selected_known"] == "false" -> MaterialTheme.colorScheme.onSurfaceVariant
        course.capacity > 0 && course.selected >= course.capacity -> SemanticDanger
        course.capacity > 0 && course.selected.toFloat() / course.capacity >= 0.85f -> SemanticWarning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val highlight by animateColorAsState(
        targetValue = when {
            course.isSelected -> SemanticSuccess.copy(alpha = 0.08f)
            isChecked -> NeuPrimary.copy(alpha = 0.10f)
            else -> Color.Transparent
        },
        label = "teachingClassSelection"
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(highlight)
            .combinedClickable(
                onClick = {
                    if (isMultiSelectMode) {
                        if (!course.isSelected && !viewOnly) onToggleSelection(isChecked)
                    } else onClick()
                },
                onLongClick = {
                    if (!isMultiSelectMode && !course.isSelected && !viewOnly) onLongClick()
                }
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (isMultiSelectMode) Checkbox(
                checked = isChecked,
                onCheckedChange = { onToggleSelection(isChecked) },
                enabled = !course.isSelected && !viewOnly,
                colors = CheckboxDefaults.colors(checkedColor = NeuPrimary)
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (displayName != teacher) CourseDetailLine(Icons.Default.Person, teacher)
                if (!viewOnly && !course.isSelected && course.isFullClass()) {
                    SystemStatusBadge("已满", SystemTone.Warning)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(Icons.Default.Group, contentDescription = null, modifier = Modifier.size(14.dp), tint = capacityColor)
                    Text(
                        (if (course.completeParams["academic_selected_known"] == "false") "--" else course.selected.toString()) + " / " +
                            (if (course.completeParams["academic_capacity_known"] == "true" || course.capacity > 0) course.capacity.toString() else "--"),
                        style = MaterialTheme.typography.labelMedium,
                        color = capacityColor
                    )
                }
            }
            if (course.isSelected) {
                SystemStatusBadge("已选", SystemTone.Success)
            } else if (viewOnly) {
                SystemStatusBadge(if (course.isFullClass()) "已满" else "禁选", SystemTone.Neutral)
            } else if (!isMultiSelectMode) {
                if (showTargetAction) com.buct.course.ui.system.SystemIconButton(
                    onClick = onSetTargetCourse,
                    icon = Icons.Default.Flag,
                    contentDescription = "设为目标课程"
                )
                com.buct.course.ui.system.SystemIconButton(
                    onClick = onAddToQueue,
                    icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                    contentDescription = "加入抢课队列",
                    tint = NeuPrimary
                )
            }
        }
        CourseDetailLine(Icons.Default.Schedule, course.time.ifBlank { "时间未安排" })
        if (course.location.isNotBlank()) CourseDetailLine(Icons.Default.Place, course.location)
    }
}
@Composable
private fun CourseDetailLine(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String
) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ActiveFilterBar(
    filter: com.buct.course.model.CourseFilter,
    filterCategories: List<CourseParser.FilterCategory>,
    onClear: () -> Unit,
    isLoading: Boolean
) {
    val tags = remember(filter, filterCategories) { filter.toDynamicDisplayTags(filterCategories) }
    // 原先是一条 surfaceVariant×0.5 的实心横条，在玻璃页面里是一块死区。
    // 标签自己就是玻璃芯片，横条不需要底。
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = PagePadding, end = PagePadding - 6.dp, top = 2.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 2.dp,
                color = NeuPrimary
            )
            Spacer(modifier = Modifier.width(8.dp))
        }
        Row(
            modifier = Modifier.weight(1f).then(Modifier.testTag("active-filter-summary")).horizontalScroll(androidx.compose.foundation.rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            tags.forEach { tag ->
                // 与面板里的筛选芯片同一枚组件，只是更小且不可点
                GlassFilterChip(label = tag, selected = true, compact = true)
            }
        }
        Spacer(modifier = Modifier.width(6.dp))
        GlassCircleButton(
            onClick = onClear,
            icon = Icons.Default.Close,
            contentDescription = "清除筛选",
            size = 28.dp,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * 把筛选条件翻成人读的标签。
 *
 * internal 而不是 private：顶栏那枚筛选钮的角标数量也读它（`CourseListRoute`），
 * 两处必须是同一个来源，否则角标和标签栏会各说一套。
 */
internal fun com.buct.course.model.CourseFilter.toDynamicDisplayTags(
    filterCategories: List<CourseParser.FilterCategory>
): List<String> {
    val labelByParamAndKey = filterCategories.associate { category ->
        category.paramName to category.options.associate { option -> option.key to option.label }
    }

    fun MutableList<String>.appendLabels(paramName: String, values: List<String>?) {
        val labels = labelByParamAndKey[paramName].orEmpty()
        values.orEmpty()
            .filter { it.isNotBlank() }
            .forEach { key -> add(labels[key] ?: key) }
    }

    return buildList {
        appendLabels("kkbm_id_list", kkbmIdList)
        appendLabels("njdm_id_list", njdmIdList)
        appendLabels("jg_id_list", jgIdList)
        appendLabels("zyh_id_list", zyhIdList)
        appendLabels("kclb_id_list", kclbIdList)
        appendLabels("kcxzdm_list", kcxzdmList)
        appendLabels("kcgs_list", kcgsList)
        appendLabels("jxms_list", jxmsList)
        appendLabels("sksj_list", sksjList)
        appendLabels("skjc_list", skjcList)
        appendLabels("cxbj_list", cxbjList)
        appendLabels("yl_list", ylList)
        appendLabels("jxbmc_list", jxbmcList)
        if (!searchInput.isNullOrBlank()) add("\"$searchInput\"")
    }
}
