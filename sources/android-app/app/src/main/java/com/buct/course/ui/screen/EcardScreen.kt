package com.buct.course.ui.screen

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buct.course.data.account.AccountScope
import com.buct.course.login.SidSessionVault
import com.buct.course.manager.UserManager
import com.buct.course.toolbox.ToolboxModules
import com.buct.course.toolbox.ToolboxPreviewStore
import com.buct.course.toolbox.ecard.EcardAccount
import com.buct.course.toolbox.ecard.EcardAuthException
import com.buct.course.toolbox.ecard.EcardClient
import com.buct.course.toolbox.ecard.EcardSessionExpiredException
import com.buct.course.toolbox.ecard.EcardStore
import com.buct.course.toolbox.ecard.EcardTransaction
import com.buct.course.toolbox.jwnotice.JwNoticeClient
import com.buct.course.toolbox.toolboxMoney
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemIconButton
import com.buct.course.ui.system.glassBorderColor
import com.buct.course.ui.system.glassSurfaceColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 校园卡原生页。
 *
 * - 查询走 ecard.buct.edu.cn；校外直连失败时由 BuctWebVpn 自动换票走 w.buct.edu.cn；
 * - 只读：余额、卡状态、近 30 天流水；
 * - 会话和“记住的查询密码”按账号存在本机 Keystore 加密存储里，不写明文 prefs。
 */
@Composable
fun EcardScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val manager = remember { UserManager.getInstance().apply { init(context) } }
    val scope = remember { AccountScope.current(manager) }
    val accountKey = scope?.accountKey.orEmpty()
    val coroutineScope = rememberCoroutineScope()

    var idserial by rememberSaveable {
        mutableStateOf(manager.studentId.ifBlank { manager.username })
    }
    var password by remember { mutableStateOf("") }
    var rememberPassword by rememberSaveable { mutableStateOf(true) }
    var account by remember { mutableStateOf<EcardAccount?>(null) }
    var transactions by remember { mutableStateOf<List<EcardTransaction>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var needsLogin by remember { mutableStateOf(true) }
    var autoTrying by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(0) }
    var hasMore by remember { mutableStateOf(false) }

    LaunchedEffect(account) {
        val value = account ?: return@LaunchedEffect
        ToolboxPreviewStore.put(
            context = context,
            accountKey = manager.currentAccountKey,
            moduleId = ToolboxModules.ECARD,
            primary = "¥${toolboxMoney(value.balanceYuan)}",
            secondary = "余额 · ${value.statusLabel}"
        )
    }

    suspend fun loadTransactions(targetId: String, reset: Boolean) {
        if (targetId.isBlank()) return
        val nextPage = if (reset) 0 else page + 1
        val end = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
        val calendar = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -30) }
        val start = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(calendar.time)
        runCatching {
            withContext(Dispatchers.IO) {
                EcardClient.fetchTransactions(
                    idserial = targetId,
                    startDate = start,
                    endDate = end,
                    pageNumber = nextPage,
                    pageSize = 20
                )
            }
        }.onSuccess { result ->
            transactions = if (reset) result.items else transactions + result.items
            page = nextPage
            hasMore = result.hasMore
        }.onFailure { failure ->
            error = failure.message ?: "校园卡流水查询失败"
        }
    }

    suspend fun loadAccount(targetId: String, resetTransactions: Boolean = true) {
        if (targetId.isBlank()) {
            loading = false
            needsLogin = true
            return
        }
        loading = true
        error = null
        runCatching {
            withContext(Dispatchers.IO) { EcardClient.fetchAccount(targetId) }
        }.onSuccess { value ->
            account = value
            needsLogin = false
            if (resetTransactions) {
                transactions = emptyList()
                page = 0
                hasMore = false
                loadTransactions(targetId, reset = true)
            }
        }.onFailure { failure ->
            if (failure is EcardSessionExpiredException) {
                EcardClient.clearSession()
                if (accountKey.isNotBlank()) EcardStore.clearSession(context, accountKey)
                account = null
                needsLogin = true
            }
            error = failure.message ?: "校园卡查询失败"
        }
        loading = false
    }

    suspend fun loginAndLoad(targetId: String, rawPassword: String) {
        if (targetId.isBlank() || rawPassword.isEmpty()) {
            error = "请输入学工号和校园卡查询密码"
            return
        }
        loading = true
        error = null
        runCatching {
            withContext(Dispatchers.IO) {
                EcardClient.login(targetId, rawPassword.toCharArray())
                EcardClient.fetchAccount(targetId)
            }
        }.onSuccess { value ->
            account = value
            needsLogin = false
            if (accountKey.isNotBlank()) {
                if (rememberPassword) {
                    EcardStore.savePassword(context, accountKey, rawPassword)
                } else {
                    EcardStore.savePassword(context, accountKey, null)
                }
                EcardStore.saveSession(context, accountKey, targetId)
            }
            transactions = emptyList()
            page = 0
            hasMore = false
            loadTransactions(targetId, reset = true)
        }.onFailure { failure ->
            account = null
            needsLogin = true
            error = when (failure) {
                is EcardAuthException -> failure.message ?: "校园卡账号或查询密码不正确"
                is EcardSessionExpiredException -> "校园卡会话已过期，请重新登录"
                else -> failure.message ?: "校园卡登录失败"
            }
        }
        loading = false
    }

    /**
     * 读取金智学籍页里的身份证号：先复用 sidportal 会话，失败再用当前账号的教务密码认证一次。
     * 只用只读页面，不提交任何学籍信息。
     */
    suspend fun resolveIdCard(): String? {
        EcardStore.rememberedIdCard(context, accountKey)?.let { return it }
        val username = manager.studentId.ifBlank { manager.username }
        val password = manager.accountPassword
        if (username.isBlank() || password.isNullOrEmpty()) return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val client = JwNoticeClient()
                val vault = SidSessionVault.current(context)
                val cached = vault?.readCookies().orEmpty()
                if (cached.isNotBlank()) client.importSidPortalCookies(cached)
                val reused = cached.isNotBlank() &&
                    runCatching { client.authenticateWithSso() }.getOrDefault(false)
                if (!reused) {
                    client.loginWithSidCredentials(username, password.toCharArray()).getOrThrow()
                    val cookies = client.exportSidPortalCookieHeader()
                    if (cookies.isNotBlank()) vault?.saveCookies(cookies)
                }
                client.fetchStudentIdCard()
            }.getOrNull()
        }
    }

    /**
     * 校园卡查询密码默认是身份证后六位（含字母用 1 代替）。
     *
     * 先读本机缓存的身份证号，没有再走教务学籍页；登录失败不覆盖任何已有密码，
     * 直接回到手动登录表单，由用户输入自己改过的查询密码。
     */
    suspend fun autoLoginWithDefaultPassword(targetId: String): Boolean {
        if (targetId.isBlank() || accountKey.isBlank()) return false
        autoTrying = true
        loading = true
        error = null
        val idCard = resolveIdCard()
        if (idCard == null) {
            autoTrying = false
            loading = false
            error = "未能从教务学籍页读取身份证号，请手动输入校园卡查询密码"
            return false
        }
        EcardStore.saveIdCard(context, accountKey, idCard)
        val defaultPassword = EcardClient.defaultPasswordFor(idCard)
        if (defaultPassword == null) {
            autoTrying = false
            loading = false
            error = "身份证号格式不完整，请手动输入校园卡查询密码"
            return false
        }
        val accountValue: EcardAccount? = runCatching {
            withContext(Dispatchers.IO) {
                EcardClient.clearSession()
                if (!EcardClient.loginWithIdCard(targetId, idCard)) {
                    null
                } else {
                    val value = EcardClient.fetchAccount(targetId)
                    EcardStore.saveSession(context, accountKey, targetId)
                    value
                }
            }
        }.onFailure { failure ->
            error = failure.message ?: "校园卡自动登录失败"
        }.getOrNull()
        autoTrying = false
        loading = false
        if (accountValue == null) {
            EcardClient.clearSession()
            account = null
            needsLogin = true
            if (error == null) {
                error = "身份证后六位不是当前校园卡查询密码，请手动输入"
            }
            return false
        }
        account = accountValue
        needsLogin = false
        transactions = emptyList()
        page = 0
        hasMore = false
        loadTransactions(targetId, reset = true)
        return true
    }

    LaunchedEffect(accountKey) {
        if (accountKey.isBlank()) {
            loading = false
            needsLogin = true
            return@LaunchedEffect
        }
        val remembered = EcardStore.rememberedPassword(context, accountKey)
        if (!remembered.isNullOrEmpty()) password = remembered

        val stored = EcardStore.readSession(context, accountKey)
        if (stored != null) {
            idserial = stored.idserial
            EcardClient.restoreSession(stored.cookie, stored.publicKey)
            loadAccount(stored.idserial)
            if (account != null) return@LaunchedEffect

            // 会话过期时不能停在这里等用户再点一次刷新：
            // 本机已经记住查询密码的话，立即用它重新登录。
            if (!remembered.isNullOrEmpty()) {
                autoTrying = true
                loginAndLoad(stored.idserial, remembered)
                autoTrying = false
                return@LaunchedEffect
            }
        }

        if (!remembered.isNullOrEmpty() && idserial.isNotBlank()) {
            autoTrying = true
            loginAndLoad(idserial, remembered)
            autoTrying = false
            if (account == null) {
                loading = false
                needsLogin = true
            }
        } else {
            autoLoginWithDefaultPassword(idserial)
            if (account == null) {
                loading = false
                needsLogin = true
            }
        }
    }

    val refresh: () -> Unit = {
        if (!loading) {
            coroutineScope.launch {
                when {
                    !needsLogin -> {
                        loadAccount(idserial)
                        // 会话失效时同一次刷新内自动用已保存密码重登，
                        // 不再要求用户再点一次刷新。
                        if (account == null) {
                            val remembered = EcardStore.rememberedPassword(context, accountKey)
                            if (!remembered.isNullOrEmpty()) {
                                password = remembered
                                loginAndLoad(idserial, remembered)
                            } else {
                                autoLoginWithDefaultPassword(idserial)
                            }
                        }
                    }
                    password.isNotEmpty() -> loginAndLoad(idserial, password)
                    else -> autoLoginWithDefaultPassword(idserial)
                }
            }
        }
    }

    GlassPageScaffold(
        title = "校园卡",
        subtitle = "余额、卡片信息与交易流水",
        onBack = onBack,
        actions = {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                SystemIconButton(Icons.Filled.Refresh, "刷新校园卡", onClick = refresh)
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = PagePadding,
                    end = PagePadding,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + 24.dp
                ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            error?.let { EcardErrorCard(it) }

            if (autoTrying) {
                EcardAutoLoginCard()
            }

            if (needsLogin && account == null && !autoTrying) {
                EcardLoginCard(
                    idserial = idserial,
                    onIdserialChange = { idserial = it },
                    password = password,
                    onPasswordChange = { password = it },
                    rememberPassword = rememberPassword,
                    onRememberChange = { rememberPassword = it },
                    loading = loading,
                    onLogin = {
                        coroutineScope.launch { loginAndLoad(idserial, password) }
                    }
                )
            }

            account?.let { value ->
                EcardBalanceCard(value)
                EcardStatsCard(transactions)
                EcardTransactionsCard(
                    transactions = transactions,
                    hasMore = hasMore,
                    loadingMore = loadingMore,
                    onLoadMore = {
                        if (!loadingMore) {
                            loadingMore = true
                            coroutineScope.launch {
                                loadTransactions(idserial, reset = false)
                                loadingMore = false
                            }
                        }
                    }
                )
            }

            Text(
                text = "数据来自 ecard.buct.edu.cn 的只读接口；校外会通过 WebVPN 访问。查询密码和会话只保存在本机加密存储中，不上传服务器。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp
            )
        }
    }
}

@Composable
private fun EcardAutoLoginCard() {
    val shape = RoundedCornerShape(24.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(glassSurfaceColor(), shape)
            .border(1.dp, glassBorderColor(), shape)
            .padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(24.dp),
            strokeWidth = 2.dp,
            color = Color(0xFFFF9F0A)
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "正在自动登录校园卡",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "从教务学籍页读取身份证号，尝试用后六位作为查询密码。身份证号只保存在本机加密存储。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp
            )
        }
    }
}

@Composable
private fun EcardLoginCard(
    idserial: String,
    onIdserialChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    rememberPassword: Boolean,
    onRememberChange: (Boolean) -> Unit,
    loading: Boolean,
    onLogin: () -> Unit
) {
    val shape = RoundedCornerShape(24.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(glassSurfaceColor(), shape)
            .border(1.dp, glassBorderColor(), shape)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Outlined.CreditCard,
                contentDescription = null,
                tint = Color(0xFFFF9F0A),
                modifier = Modifier.size(26.dp)
            )
            Spacer(Modifier.size(10.dp))
            Text(
                text = "登录校园卡",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
        Text(
            text = "使用学工号和校园卡查询密码。默认密码通常是身份证后六位，字母以 1 代替。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            lineHeight = 18.sp
        )
        OutlinedTextField(
            value = idserial,
            onValueChange = onIdserialChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("学工号") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next)
        )
        OutlinedTextField(
            value = password,
            onValueChange = onPasswordChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("校园卡查询密码") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done)
        )
        TextButton(
            onClick = { onRememberChange(!rememberPassword) },
            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)
        ) {
            Text(if (rememberPassword) "已记住查询密码（本机加密）" else "不记住查询密码")
        }
        Button(
            onClick = onLogin,
            enabled = !loading && idserial.isNotBlank() && password.isNotEmpty(),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(Modifier.size(8.dp))
            }
            Text("查询")
        }
    }
}

@Composable
private fun EcardBalanceCard(account: EcardAccount) {
    val shape = RoundedCornerShape(26.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(glassSurfaceColor(), shape)
            .border(1.dp, glassBorderColor(), shape)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "当前余额",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = String.format(Locale.CHINA, "¥ %.2f", account.balanceYuan),
            style = MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = "${account.name.ifBlank { "校园卡" }} · ${account.statusLabel}",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = "卡号 ${account.cardNo.ifBlank { "—" }}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(glassBorderColor())
        )
        EcardInfoRow("卡类型", account.cardTypeName.ifBlank { "—" })
        EcardInfoRow("有效期", account.effectiveDate.ifBlank { "—" })
        EcardInfoRow("单笔限额", String.format(Locale.CHINA, "¥ %.2f", account.singleLimitYuan))
        EcardInfoRow("累计限额", String.format(Locale.CHINA, "¥ %.2f", account.cumulativeLimitYuan))
    }
}

@Composable
private fun EcardStatsCard(transactions: List<EcardTransaction>) {
    val recharge = transactions.filter { it.amountYuan > 0 }.sumOf { it.amountYuan }
    val consumption = transactions.filter { it.amountYuan < 0 }.sumOf { -it.amountYuan }
    val water = transactions.filter {
        it.amountYuan < 0 && (it.merchant.contains("开水") || it.merchant.contains("水") || it.type.contains("水"))
    }.sumOf { -it.amountYuan }
    val dining = transactions.filter {
        it.amountYuan < 0 && (it.merchant.contains("食堂") || it.merchant.contains("餐厅") ||
            it.merchant.contains("餐") || it.type.contains("餐"))
    }.sumOf { -it.amountYuan }
    val other = (consumption - water - dining).coerceAtLeast(0.0)
    val shape = RoundedCornerShape(24.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(glassSurfaceColor(), shape)
            .border(1.dp, glassBorderColor(), shape)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("近 30 天消费分析", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        EcardInfoRow("总充值", String.format(Locale.CHINA, "+ ¥ %.2f", recharge))
        EcardInfoRow("总消费", String.format(Locale.CHINA, "¥ %.2f", consumption))
        EcardInfoRow("餐饮", String.format(Locale.CHINA, "¥ %.2f", dining))
        EcardInfoRow("开水/饮水", String.format(Locale.CHINA, "¥ %.2f", water))
        EcardInfoRow("其他消费", String.format(Locale.CHINA, "¥ %.2f", other))
        Text(
            text = "按商户名称粗略归类；流水不足或商户名不规范时会落入其他消费。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun EcardTransactionsCard(
    transactions: List<EcardTransaction>,
    hasMore: Boolean,
    loadingMore: Boolean,
    onLoadMore: () -> Unit
) {
    val shape = RoundedCornerShape(24.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(glassSurfaceColor(), shape)
            .border(1.dp, glassBorderColor(), shape)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Outlined.ReceiptLong,
                contentDescription = null,
                tint = Color(0xFFFF9F0A),
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.size(8.dp))
            Text(
                text = "近 30 天流水",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "${transactions.size} 笔",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (transactions.isEmpty()) {
            Text(
                text = "近 30 天没有查询到消费记录。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        } else {
            transactions.forEachIndexed { index, item ->
                EcardTransactionRow(item)
                if (index != transactions.lastIndex) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(glassBorderColor())
                    )
                }
            }
            if (hasMore) {
                TextButton(
                    onClick = onLoadMore,
                    enabled = !loadingMore,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (loadingMore) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(8.dp))
                    }
                    Text("加载更多")
                }
            }
        }
    }
}

@Composable
private fun EcardTransactionRow(item: EcardTransaction) {
    val positive = item.amountYuan >= 0
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = item.merchant.ifBlank { item.type.ifBlank { "校园卡交易" } },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = item.time,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.size(12.dp))
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = String.format(Locale.CHINA, "%s¥ %.2f", if (positive) "+" else "", item.amountYuan),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (positive) Color(0xFF34C759) else MaterialTheme.colorScheme.onSurface
            )
            item.balanceYuan?.let { balance ->
                Text(
                    text = String.format(Locale.CHINA, "余额 ¥ %.2f", balance),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun EcardInfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun EcardErrorCard(message: String) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.errorContainer, shape)
            .padding(16.dp)
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer
        )
    }
}
