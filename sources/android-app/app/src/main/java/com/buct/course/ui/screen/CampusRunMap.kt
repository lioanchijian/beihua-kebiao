package com.buct.course.ui.screen

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.amap.api.maps2d.AMap
import com.amap.api.maps2d.CameraUpdateFactory
import com.amap.api.maps2d.MapView
import com.amap.api.maps2d.model.BitmapDescriptorFactory
import com.amap.api.maps2d.model.LatLng
import com.amap.api.maps2d.model.LatLngBounds
import com.amap.api.maps2d.model.MarkerOptions
import com.amap.api.maps2d.model.PolylineOptions
import com.buct.course.toolbox.run.CampusRunPoint

private const val MAP_PRIVACY_PREFS = "campus_run_map_privacy"
private const val MAP_PRIVACY_AGREED = "amap_privacy_agreed"
private val CampusCenter = LatLng(40.253854, 116.149712)

/**
 * 校园跑地图卡片。底图使用高德 2D 地图 SDK；首次使用前由用户确认高德隐私政策。
 * 这里不使用 WebView，也不依赖任何 H5 页面。
 *
 * 选型说明：3D 矢量图更清晰，但 9.8.2 的 TextureMapView 在 vivo/Android 16 上
 * 退出跑步调用 nativeDestroy 会触发 libAMapSDK_MAP 的 SIGABRT；2D 包仅约 0.6MB，
 * 通过 300dp 高度和 17 级缩放补足校园细节，因此保留 2D 作为体积/稳定性折中。
 */
@Composable
fun CampusRunMapCard(
    points: List<CampusRunPoint>,
    modifier: Modifier = Modifier,
    height: Dp = 300.dp,
    title: String = "校园地图",
    onExpand: (() -> Unit)? = null
) {
    ToolboxCard(modifier = modifier) {
        val context = LocalContext.current
        val prefs = remember {
            context.getSharedPreferences(MAP_PRIVACY_PREFS, Context.MODE_PRIVATE)
        }
        var agreed by remember { mutableStateOf(prefs.getBoolean(MAP_PRIVACY_AGREED, false)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    if (points.isEmpty()) "北京化工大学昌平校区" else "高德地图",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (onExpand != null && agreed) {
                TextButton(onClick = onExpand) { Text("全屏") }
            }
        }
        if (agreed) {
            CampusRunMap(
                points = points,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(height)
                    .clip(RoundedCornerShape(18.dp))
            )
        } else {
            MapConsentPlaceholder(
                height = height,
                onAgree = {
                    prefs.edit().putBoolean(MAP_PRIVACY_AGREED, true).apply()
                    agreed = true
                }
            )
        }
    }
}

@Composable
private fun MapConsentPlaceholder(height: Dp, onAgree: () -> Unit) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f))
            .padding(horizontal = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            Icons.Outlined.Map,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary
        )
        Text(
            "地图由高德地图提供",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            "使用前需同意高德隐私政策，地图 SDK 才会初始化。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Button(onClick = onAgree) {
            Text("同意并加载地图")
        }
        TextButton(
            onClick = {
                runCatching {
                    context.startActivity(
                        Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("https://lbs.amap.com/pages/privacy/")
                        )
                    )
                }
            }
        ) {
            Text("查看高德隐私政策", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun CampusRunMap(
    points: List<CampusRunPoint>,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var mapView by remember { mutableStateOf<MapView?>(null) }
    var centeredOnRoute by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView?.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView?.onDestroy()
            mapView = null
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            MapView(ctx).apply {
                onCreate(Bundle())
                isNestedScrollingEnabled = true
                setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN ->
                            view.parent?.requestDisallowInterceptTouchEvent(true)
                        android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                    false
                }
                map.apply {
                    mapType = AMap.MAP_TYPE_NORMAL
                    uiSettings.apply {
                        isZoomControlsEnabled = false
                        isZoomGesturesEnabled = true
                        isScrollGesturesEnabled = true
                        isCompassEnabled = false
                        isScaleControlsEnabled = false
                        isMyLocationButtonEnabled = false
                    }
                    moveCamera(CameraUpdateFactory.newLatLngZoom(CampusCenter, 17f))
                }
                mapView = this
                onResume()
            }
        },
        update = { view ->
            val amap = view.map
            renderRoute(amap, points)
            if (!centeredOnRoute && points.any { it.isCountable }) {
                val route = points.filter { it.isCountable }.map { LatLng(it.latGcj, it.lngGcj) }
                moveToRoute(amap, route)
                centeredOnRoute = true
            }
        }
    )
}

private fun renderRoute(map: AMap, points: List<CampusRunPoint>) {
    map.clear()
    val route = points
        .filter { it.isCountable && it.latGcj != 0.0 && it.lngGcj != 0.0 }
        .map { LatLng(it.latGcj, it.lngGcj) }
    if (route.isEmpty()) {
        map.addMarker(
            MarkerOptions()
                .position(CampusCenter)
                .title("北京化工大学昌平校区")
        )
        return
    }

    if (route.size >= 2) {
        map.addPolyline(
            PolylineOptions()
                .addAll(route)
                .width(14f)
                .color(0xFFFF6B35.toInt())
        )
    }
    map.addMarker(
        MarkerOptions()
            .position(route.first())
            .title("起点")
            .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_GREEN))
    )
    map.addMarker(
        MarkerOptions()
            .position(route.last())
            .title("当前位置")
            .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED))
    )
}

private fun moveToRoute(map: AMap, route: List<LatLng>) {
    if (route.isEmpty()) return
    if (route.size == 1) {
        map.moveCamera(CameraUpdateFactory.newLatLngZoom(route.first(), 18f))
        return
    }
    val builder = LatLngBounds.Builder()
    route.forEach { builder.include(it) }
    map.moveCamera(CameraUpdateFactory.newLatLngBounds(builder.build(), 80))
}

/**
 * 跑步中的全屏地图：地图铺满整屏，里程/配速/用时/速度/刷脸作为顶部悬浮卡。
 * 这样地图手势不再和页面的上下滚动抢事件。
 */
@Composable
fun CampusRunFullScreenMap(
    points: List<CampusRunPoint>,
    distanceText: String,
    paceText: String,
    durationText: String,
    speedText: String,
    faceCount: Int,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            CampusRunMap(points = points, modifier = Modifier.fillMaxSize())
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .fillMaxWidth()
                    .background(
                        MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                        RoundedCornerShape(22.dp)
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("实时轨迹", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "$distanceText km · 配速 $paceText",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Outlined.Close, contentDescription = "退出全屏")
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    FullScreenMetric("用时", durationText)
                    FullScreenMetric("速度", speedText)
                    FullScreenMetric("刷脸", "$faceCount 次")
                }
            }
            Text(
                "上下左右拖动地图查看轨迹；退出全屏后页面可继续上下滑。",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.86f),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 18.dp)
            )
        }
    }
}

@Composable
private fun FullScreenMetric(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}
