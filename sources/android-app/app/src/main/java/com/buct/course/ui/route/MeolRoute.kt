package com.buct.course.ui.route

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.buct.course.meol.MeolClient
import com.buct.course.meol.MeolCourse
import com.buct.course.meol.MeolHomework
import com.buct.course.portal.PortalSessionBootstrap
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemCard
import com.buct.course.ui.system.SystemEmptyState
import com.buct.course.ui.system.SystemIconButton
import com.buct.course.ui.system.SystemLoadingState
import com.buct.course.ui.system.SystemSectionHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MeolRoute(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var homeworks by remember { mutableStateOf<List<MeolHomework>>(emptyList()) }
    var courses by remember { mutableStateOf<List<MeolCourse>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        loading = true
        error = null
        val result = withContext(Dispatchers.IO) {
            runCatching {
                PortalSessionBootstrap.ensureMeol().getOrThrow()
                MeolClient.fetchHomeworks() to MeolClient.fetchCourses()
            }
        }
        result.onSuccess {
            homeworks = it.first
            courses = it.second
        }.onFailure {
            error = it.message ?: "北化在线加载失败"
        }
        loading = false
    }

    // 本学期在修课程：以本地保存的“当前学期课表”为准，而不是内存里的分享缓存。
    // 分享缓存冷启动时为空，会静默退化成“北化在线全部课程”，把老师没结课的旧课也带进来。
    val jwNames = remember(reload) {
        runCatching {
            val um = com.buct.course.manager.UserManager.getInstance().apply { init(context) }
            val school = um.currentSchool ?: return@runCatching emptyList<String>()
            val account = um.currentAccountStorageKey
            val store = com.buct.course.schedule.ScheduleCacheStore(
                context,
                context.getSharedPreferences("schedule_cache", android.content.Context.MODE_PRIVATE)
            )
            val term = store.currentTerm(account, school.id)
            val raw = store.read(account, school.id, term) ?: return@runCatching emptyList<String>()
            com.buct.course.schedule.ScheduleJson.parse(raw)
                ?.map { it.course.name }
                ?.filter { it.isNotBlank() }
                ?.distinct()
                .orEmpty()
        }.getOrDefault(emptyList())
    }
    val match = remember(courses, jwNames) {
        com.buct.course.meol.MeolCourseMatcher.match(jwNames, courses)
    }
    val activeCourses = if (jwNames.isEmpty()) courses else match.matched.mapNotNull { it.meolCourse }

    GlassPageScaffold(
        title = "北化在线",
        subtitle = "作业 · 在线测试 · 课程资料",
        onBack = onBack,
        actions = {
            SystemIconButton(
                icon = Icons.Default.Refresh,
                contentDescription = "刷新",
                onClick = { scope.launch { reload++ } }
            )
        }
    ) { padding ->
        when {
            loading && homeworks.isEmpty() && courses.isEmpty() -> SystemLoadingState(
                text = "正在读取北化在线",
                modifier = Modifier.fillMaxSize().padding(padding)
            )
            error != null && homeworks.isEmpty() && courses.isEmpty() -> SystemEmptyState(
                title = "北化在线暂不可用",
                message = error.orEmpty(),
                modifier = Modifier.fillMaxSize().padding(padding)
            )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(start = PagePadding, end = PagePadding, top = 8.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    SystemCard {
                        Text(
                            "待交作业 ${homeworks.size} · 在修课程 ${activeCourses.size}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            if (jwNames.isEmpty()) {
                                "未读到本学期课表，暂按北化在线全部课程展示；回到课表页同步一次后即可自动过滤。"
                            } else {
                                "已按本学期教务课表（${jwNames.size} 门）过滤；点课程看资料，点作业去网页提交。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (error != null) {
                    item { Text(error.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
                item { SystemSectionHeader("待交作业") }
                if (homeworks.isEmpty()) {
                    item { Text("暂无待交作业", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                } else {
                    items(homeworks) { hw ->
                        SystemCard(onClick = {
                            com.buct.course.MeolWebActivity.launch(
                                context,
                                MeolClient.homeworkWebUrl(),
                                MeolClient.cookieHeader()
                            )
                        }) {
                            Text(hw.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            val meta = listOf(hw.courseName, hw.deadline, hw.status)
                                .filter { it.isNotBlank() }.joinToString(" · ")
                            Text(
                                if (meta.isBlank()) "点此打开北化在线提交作业" else meta,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                item { SystemSectionHeader("本学期在修课程") }
                if (activeCourses.isEmpty()) {
                    item { Text("暂无课程", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                } else {
                    items(activeCourses) { c ->
                        SystemCard(onClick = {
                            com.buct.course.MeolWebActivity.launch(
                                context,
                                MeolClient.courseWebUrl(c.lid),
                                MeolClient.cookieHeader()
                            )
                        }) {
                            Row(Modifier.fillMaxWidth()) {
                                Text(c.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                Text("资料/作业", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}