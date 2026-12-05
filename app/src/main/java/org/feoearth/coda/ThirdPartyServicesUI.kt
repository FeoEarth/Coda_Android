// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

@Composable
internal fun ThirdPartyServiceSettings(account: String?) {
    val state by ThirdPartyServices.policy.collectAsState()
    var details by remember { mutableStateOf<SignerPurpose?>(null) }
    var editing by remember { mutableStateOf(false) }
    SettingsSection("第三方服务") {
        SettingsLine(state.provider, state.endpoint, action = { editing = true })
        SignerPurpose.entries.forEach { purpose ->
            SettingsDivider()
            SettingsLine(purpose.title, when {
                purpose == SignerPurpose.Account && account == null -> "请先登录并启用汽水账号"
                else -> state.permission(purpose, account).label
            }, enabled = purpose == SignerPurpose.Search || account != null, action = { details = purpose })
        }
        SettingsDivider()
        SettingsLine("更换签名服务", action = { editing = true })
    }
    details?.let { SignerPermissionDialog(it, account, onDismiss = { details = null }) }
    if (editing) SignerEndpointDialog(state.endpoint) { editing = false }
}

private val SignerPermission.label get() = when (this) {
    SignerPermission.Allowed -> "已授权"
    SignerPermission.Denied -> "已拒绝"
    SignerPermission.Undecided -> "未授权"
}

@Composable
internal fun SignerPermissionDialog(
    purpose: SignerPurpose, account: String? = null, onAllowed: () -> Unit = {}, onDismiss: () -> Unit,
) {
    val current by ThirdPartyServices.policy.collectAsState()
    val displayedEndpoint = remember { current.endpoint }
    val displayedAccount = remember { account }
    if (current.endpoint != displayedEndpoint || account != displayedAccount ||
        purpose == SignerPurpose.Account && account == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val listed = current.permission(purpose, account)
    AlertDialog(onDismissRequest = onDismiss, title = { Text("查看服务详情与风险说明") },
        text = {
            Column(Modifier.heightIn(max = 375.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(current.provider, style = MaterialTheme.typography.titleSmall)
                Text(current.endpoint)
                Text("用途：为汽水音乐请求生成签名。")
                Text(if (purpose == SignerPurpose.Search)
                    "匿名搜索会向服务发送搜索关键词、筛选类型、分页游标、设备协议参数和签名所需的请求头。匿名请求不传输音乐账号凭证。"
                else "账号请求会向服务发送签名所需的请求路径、查询参数、请求头和请求正文（例如歌曲标识或你输入的歌单名称），以及当前账号的 sessionid。服务提供方可使用此凭证冒用该账号，直至凭证失效。此授权仅对当前账号和地址有效。")
                Text("服务提供方将看到连接的网络地址。你可以在设置中拒绝或撤销授权。")
                Text(listed.label, style = MaterialTheme.typography.labelMedium)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val value = if (listed == SignerPermission.Allowed) SignerPermission.Undecided else SignerPermission.Allowed
                ThirdPartyServices.decide(purpose, account, value)
                if (value == SignerPermission.Allowed) onAllowed()
                onDismiss()
            }) { Text(if (listed == SignerPermission.Allowed) "撤销授权" else "允许") }
        },
        dismissButton = {
            TextButton(onClick = {
                if (listed != SignerPermission.Allowed) ThirdPartyServices.decide(purpose, account, SignerPermission.Denied)
                onDismiss()
            }) { Text(if (listed == SignerPermission.Allowed) "关闭" else "拒绝") }
        })
}

@Composable
private fun SignerEndpointDialog(endpoint: String, onDismiss: () -> Unit) {
    var address by remember(endpoint) { mutableStateOf(endpoint) }
    var token by remember(endpoint) { mutableStateOf("") }
    var error by remember(endpoint) { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("签名服务") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(address, { if (it.length <= 1024) address = it },
                    label = { Text("HTTPS 请求地址") }, singleLine = true)
                OutlinedTextField(token, { if (it.length <= 2048) token = it },
                    label = { Text("服务访问令牌，可选") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
                TextButton(onClick = { address = DEFAULT_QISHUI_SIGNER; token = "" }) { Text("恢复 SodaM 预设") }
                Text("更换地址或服务令牌后，需要重新确认数据传输授权。")
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = signerEndpoint(address) != null, onClick = {
                runCatching { ThirdPartyServices.changeEndpoint(address, token) }
                    .onSuccess { onDismiss() }.onFailure { error = it.localizedMessage ?: "无法保存签名服务" }
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}

@Composable
internal fun QishuiAccountPermissionLink(account: String?, onAllowed: () -> Unit = {}) {
    val state by ThirdPartyServices.policy.collectAsState()
    var permission by remember(account) { mutableStateOf(false) }
    if (account != null && state.permission(SignerPurpose.Account, account) != SignerPermission.Allowed) {
        TextButton(onClick = { permission = true }) { Text("查看服务详情与风险说明") }
    }
    if (permission) SignerPermissionDialog(SignerPurpose.Account, account, onAllowed, onDismiss = { permission = false })
}
