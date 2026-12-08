package com.buct.course.ui.system

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Shared page shell for forms, history and standalone browser activities. */
@Composable
fun GlassPageScaffold(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit
) {
    val page: @Composable () -> Unit = {
            Scaffold(
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom),
                bottomBar = bottomBar,
                topBar = {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    0f to glassSurfaceColor().copy(alpha = 1f),
                                    0.86f to glassSurfaceColor().copy(alpha = 0.98f),
                                    1f to Color.Transparent
                                )
                            )
                    ) {
                        SystemTopBar(
                            title = title,
                            subtitle = subtitle,
                            navigationIcon = {
                                if (onBack != null) SystemIconButton(Icons.AutoMirrored.Filled.ArrowBack, "返回", onBack)
                            },
                            actions = actions
                        )
                    }
                }
            ) { padding ->
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(top = padding.calculateTopPadding())
                ) {
                    content(PaddingValues(
                        top = 0.dp,
                        bottom = maxOf(padding.calculateBottomPadding(), LocalAppOverlayBottomInset.current)
                    ))
                }
            }
    }
    if (LocalDialogHost.current == null) {
        GlassWindowHost(modifier) { page() }
    } else {
        Box(modifier.fillMaxSize()) { page() }
    }
}
