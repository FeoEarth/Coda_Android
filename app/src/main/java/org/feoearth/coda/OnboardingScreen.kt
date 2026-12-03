// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from Coda v0.1.4, Features/Pages/OnboardingView.swift and DisclaimerView.swift.
package org.feoearth.coda

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private data class OnboardingPage(val step: OnboardingStep, val loginProvider: MusicProvider?)

@Composable
internal fun FirstLaunchOnboarding(model: CodaModel, onDecline: () -> Unit) {
    val progress = model.onboarding
    val step = progress.nextStep ?: return
    val twoSteps = rememberSaveable { step == OnboardingStep.Disclaimer && !progress.signInStepCompleted }
    var loginProvider by rememberSaveable { mutableStateOf<MusicProvider?>(null) }
    val page = OnboardingPage(step, loginProvider.takeIf { step == OnboardingStep.SignIn })
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val signedIn = page.loginProvider?.let { model.profileNickname(it) != null } == true
    LaunchedEffect(page.loginProvider, signedIn) {
        val provider = page.loginProvider
        if (provider != null && signedIn) model.completeFirstLaunch(provider)
    }
    val cancelSignIn: () -> Unit = {
        loginProvider?.let { provider ->
            if (model.profileNickname(provider) != null) model.completeFirstLaunch(provider)
            else model.cancelAccountSignIn(provider)
            loginProvider = null
        }
    }

    OnboardingSheet(label = page.loginProvider?.let { "登录${it.label}" } ?: "首次使用引导",
        dismissible = page.loginProvider != null, onDismiss = cancelSignIn) {
        if (twoSteps) OnboardingStepIndicator(step)
        AnimatedContent(page, Modifier.fillMaxSize().clipToBounds(), transitionSpec = {
            val travel = if (initialState.loginProvider != null && targetState.loginProvider == null) -direction else direction
            (slideInHorizontally(tween(350)) { it * travel } + fadeIn(tween(240))) togetherWith
                (slideOutHorizontally(tween(350)) { -it * travel } + fadeOut(tween(200)))
        }, label = "Onboarding step") { displayed ->
            val visible = displayed == page
            val provider = displayed.loginProvider
            Box(if (visible) Modifier.fillMaxSize() else Modifier.fillMaxSize().clearAndSetSemantics {}) {
                when {
                    displayed.step == OnboardingStep.Disclaimer -> DisclaimerPage(onAgree = model::acceptFirstLaunchDisclaimer,
                        onDismiss = onDecline, enabled = visible)
                    provider != null -> AccountSignInContent(model, provider, onCancel = cancelSignIn,
                        modifier = Modifier.fillMaxSize(), enabled = visible)
                    else -> OnboardingSignInPage(
                        onSignIn = { loginProvider = it },
                        onSkip = { model.completeFirstLaunch() }, enabled = visible,
                    )
                }
            }
        }
    }
}

@Composable
internal fun DisclaimerDialog(dismiss: () -> Unit) {
    OnboardingSheet(label = "免责声明", dismissible = true, onDismiss = dismiss) {
        DisclaimerPage(onDismiss = dismiss)
    }
}

@Composable
private fun OnboardingSheet(
    label: String, dismissible: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(
        dismissOnBackPress = dismissible, dismissOnClickOutside = false,
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
    )) {
        BoxWithConstraints(Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))) {
            val wide = maxWidth >= 600.dp && maxHeight >= 480.dp
            val width = if (wide) 480.dp else 560.dp
            val height = if (wide) minOf(640.dp, maxHeight * .90f) else maxHeight * .97f
            val shape = if (wide) RoundedCornerShape(24.dp) else RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
            Surface(Modifier.align(if (wide) Alignment.Center else Alignment.BottomCenter)
                .widthIn(max = width).fillMaxWidth().height(height).semantics { paneTitle = label },
                shape = shape, color = MaterialTheme.colorScheme.surface) {
                val safeBottom = if (wide) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                Column(Modifier.fillMaxSize().then(safeBottom), content = content)
            }
        }
    }
}

@Composable
private fun OnboardingStepIndicator(step: OnboardingStep) {
    val index = step.ordinal
    val inactive = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .3f)
    Row(Modifier.fillMaxWidth().padding(top = 14.dp).semantics {
        contentDescription = "第 ${index + 1} 步，共 2 步"
    }, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
        repeat(2) { position ->
            val width by animateDpAsState(if (position == index) 18.dp else 6.dp, tween(300), label = "Step indicator")
            Spacer(Modifier.size(width, 6.dp).background(if (position == index) CodaRed else inactive, CircleShape))
        }
    }
}

@Composable
private fun DisclaimerPage(onDismiss: () -> Unit, onAgree: (() -> Unit)? = null, enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(PlayerIcons.Disclaimer, null, Modifier.size(34.dp), tint = CodaRed)
                Text("免责声明", Modifier.semantics { heading() }, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
                Text(Disclaimer.SUMMARY, fontSize = 14.sp, lineHeight = 20.sp, color = colors.onSurfaceVariant)
            }
            Disclaimer.clauses.forEachIndexed { index, clause ->
                Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${index + 1}. ${clause.title}", fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
                    Text(clause.body, fontSize = 16.sp, lineHeight = 23.sp, color = colors.onSurfaceVariant)
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (onAgree != null) {
                Button(onClick = onAgree, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(containerColor = CodaRed, contentColor = Color.White)) {
                    Text("同意并继续", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
                TextButton(onClick = onDismiss, enabled = enabled) {
                    Text("不同意", color = colors.onSurfaceVariant, fontSize = 14.sp)
                }
            } else OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                shape = RoundedCornerShape(12.dp)) {
                Text("关闭", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun OnboardingSignInPage(onSignIn: (MusicProvider) -> Unit, onSkip: () -> Unit, enabled: Boolean) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val viewport = maxHeight
            Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .heightIn(min = viewport).padding(24.dp), verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) {
                val logoShape = RoundedCornerShape(20.dp)
                Image(painterResource(R.drawable.coda_icon), null,
                    Modifier.size(84.dp).shadow(10.dp, logoShape).clip(logoShape))
                Spacer(Modifier.height(20.dp))
                Text("欢迎使用 Coda", Modifier.semantics { heading() }, fontSize = 28.sp, lineHeight = 34.sp,
                    fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
                Text("登录音乐平台账号，使用个人歌单、每日推荐和会员音质。之后可在设置中添加更多平台账号并随时切换。",
                    Modifier.padding(horizontal = 8.dp), fontSize = 14.sp, lineHeight = 20.sp,
                    color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                Spacer(Modifier.height(28.dp))
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    MusicProvider.entries.forEach { provider ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(14.dp))
                            .background(colors.surfaceVariant.copy(alpha = .65f))
                            .clickable(enabled = enabled, role = Role.Button) { onSignIn(provider) }
                            .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(PlayerIcons.AddAccount, null, Modifier.size(21.dp), tint = CodaRed)
                            Text("登录${provider.label}", Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.Medium)
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(19.dp),
                                tint = colors.onSurfaceVariant.copy(alpha = .6f))
                        }
                    }
                }
            }
        }
        TextButton(onClick = onSkip, enabled = enabled, modifier = Modifier.padding(bottom = 16.dp)) {
            Text("稍后再说", fontSize = 14.sp, color = colors.onSurfaceVariant)
        }
    }
}
