package com.buct.course.ui.screen

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.buct.course.manager.CredentialStore
import com.buct.course.manager.UserManager
import com.buct.course.toolbox.campusnet.CampusSelfService
import com.buct.course.ui.system.SystemDialog
import com.buct.course.ui.system.SystemPrimaryButton
import com.buct.course.ui.system.SystemSecondaryButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 校园网自服务原生登录：账号 + 统一身份认证密码 + 验证码，不打开学校网页。 */
@Composable
internal fun CampusSelfServiceLoginDialog(
    onDismiss: () -> Unit,
    onLoggedIn: () -> Unit
) {
    val context = LocalContext.current
    val user = remember { UserManager.getInstance().apply { init(context) } }
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf<CampusSelfService.LoginPage?>(null) }
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var loading by remember { mutableStateOf(true) }
    var submitting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var username by rememberSaveable { mutableStateOf(user.studentId.ifBlank { user.username }) }
    var password by remember {
        mutableStateOf(
            runCatching {
                CredentialStore.load(context, user.currentAccountKey.ifBlank { user.currentAccountStorageKey })
            }.getOrNull().orEmpty()
        )
    }
    var code by remember { mutableStateOf("") }

    LaunchedEffect(revision) {
        loading = true
        error = null
        val result = withContext(Dispatchers.IO) { runCatching { CampusSelfService.beginLogin() } }
        if (result.exceptionOrNull() is CampusSelfService.AlreadyLoggedIn) {
            loading = false
            onLoggedIn()
            return@LaunchedEffect
        }
        result.onSuccess { loaded ->
            val decoded = BitmapFactory.decodeByteArray(loaded.captcha, 0, loaded.captcha.size)?.asImageBitmap()
            if (decoded == null) {
                page = null
                bitmap = null
                error = "验证码图片无法识别，请点验证码刷新重试"
            } else {
                page = loaded
                bitmap = decoded
            }
        }.onFailure {
            page = null
            bitmap = null
            error = it.message ?: "自服务登录页加载失败"
        }
        loading = false
    }

    fun submit() {
        val current = page ?: return
        when {
            username.isBlank() -> { error = "请输入学号"; return }
            password.isBlank() -> { error = "请输入密码"; return }
            code.isBlank() -> { error = "请输入验证码"; return }
        }
        submitting = true
        error = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    CampusSelfService.submitLogin(current, username.trim(), password, code.trim())
                }
            }
            submitting = false
            result.onSuccess {
                onLoggedIn()
            }.onFailure { failure ->
                error = failure.message ?: "登录失败，请重试"
                code = ""
                revision += 1
            }
        }
    }

    SystemDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = {
            Text(
                "登录校园网自服务",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        confirmButton = {
            SystemPrimaryButton(
                text = if (submitting) "正在登录…" else "登录",
                onClick = { submit() },
                enabled = !submitting && !loading && page != null,
                modifier = Modifier.fillMaxWidth()
            )
        },
        dismissButton = {
            SystemSecondaryButton(
                text = "关闭",
                onClick = onDismiss,
                enabled = !submitting,
                modifier = Modifier.fillMaxWidth()
            )
        }
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "使用学号和统一身份认证密码登录。校外会通过学校 WebVPN 查询本人用量。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                label = { Text("学号") },
                singleLine = true,
                enabled = !submitting,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("统一身份认证密码") },
                singleLine = true,
                enabled = !submitting,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = code,
                    onValueChange = { value -> code = value.filter { it.isLetterOrDigit() }.take(8) },
                    label = { Text("验证码") },
                    singleLine = true,
                    enabled = !submitting,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(10.dp))
                bitmap?.let { image ->
                    Image(
                        bitmap = image,
                        contentDescription = "验证码，点击刷新",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .size(width = 108.dp, height = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = !loading && !submitting) { revision += 1 }
                    )
                } ?: run {
                    if (loading) Text(
                        "验证码加载中…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            error?.let { message ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f)
                    )
                    if (page == null && !loading) {
                        Text(
                            text = "重试",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable(enabled = !submitting) { revision += 1 }
                        )
                    }
                }
            }
        }
    }
}
