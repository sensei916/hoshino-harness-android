package app.hoshino.harness.ui

import app.hoshino.harness.ui.tools.TweaksScreen
import app.hoshino.harness.ui.iui.PinnedToolsSheet
import app.hoshino.harness.ui.studio.CustomAiDirectoryScreen
import app.hoshino.harness.core.M2Intents
import app.hoshino.harness.core.MicroToolWidget
import app.hoshino.harness.core.SharedTask
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.hoshino.harness.ui.automation.GoalsScreen
import app.hoshino.harness.ui.automation.SchedulesScreen
import app.hoshino.harness.ui.chat.ChatScreen
import app.hoshino.harness.ui.chat.ChatViewModel
import app.hoshino.harness.ui.extensions.HooksScreen
import app.hoshino.harness.ui.extensions.McpScreen
import app.hoshino.harness.ui.extensions.McpViewportScreen
import app.hoshino.harness.ui.extensions.WorkflowScreen
import app.hoshino.harness.ui.extensions.ConnectorHubScreen
import app.hoshino.harness.ui.settings.DeviceHealthScreen
import app.hoshino.harness.ui.settings.ExternalExecutorScreen
import app.hoshino.harness.ui.extensions.McpDetailScreen
import app.hoshino.harness.ui.extensions.PluginsScreen
import app.hoshino.harness.ui.extensions.SkillsScreen
import app.hoshino.harness.ui.nav.Routes
import app.hoshino.harness.ui.settings.AboutScreen
import app.hoshino.harness.ui.settings.AppKnowledgeScreen
import app.hoshino.harness.ui.settings.SpeechModelScreen
import app.hoshino.harness.ui.settings.AppearanceScreen
import app.hoshino.harness.ui.settings.CredentialsScreen
import app.hoshino.harness.ui.settings.PhoneSetupScreen
import app.hoshino.harness.ui.phone.VirtualScreenPage
import app.hoshino.harness.ui.phone.VirtualScreenChrome
import app.hoshino.harness.ui.settings.DataPrivacyScreen
import app.hoshino.harness.ui.settings.FeedbackScreen
import app.hoshino.harness.ui.settings.KernelScreen
import app.hoshino.harness.ui.settings.ModelsScreen
import app.hoshino.harness.ui.settings.PhoneCapabilitiesScreen
import app.hoshino.harness.ui.settings.PresetEditScreen
import app.hoshino.harness.ui.settings.PresetsScreen
import app.hoshino.harness.ui.settings.ProviderEditScreen
import app.hoshino.harness.ui.settings.SecurityScreen
import app.hoshino.harness.ui.settings.SettingsHomeScreen
import app.hoshino.harness.ui.settings.ShizukuScreen
import app.hoshino.harness.ui.workbench.PreferencesScreen
import app.hoshino.harness.ui.workbench.TrackersScreen
import app.hoshino.harness.ui.workbench.LocalTriggersScreen
import app.hoshino.harness.ui.workbench.TokenUsageScreen
import app.hoshino.harness.ui.workbench.DeviceUsageScreen
import app.hoshino.harness.ui.workbench.DemonstrationScreen
import app.hoshino.harness.ui.workbench.ScreenAssistantSettings
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.HoshinoMotion
import app.hoshino.harness.ui.settings.M2Screen
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.diy.DiyNode
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.hoshinoBackdrop
import app.hoshino.harness.ui.tools.InspectorScreen
import app.hoshino.harness.ui.tools.LspScreen
import app.hoshino.harness.ui.tools.TerminalScreen
import app.hoshino.harness.ui.tools.TrajectoryScreen
import app.hoshino.harness.ui.tools.WebPreviewScreen
import app.hoshino.harness.ui.tools.ScreenshotScreen
import app.hoshino.harness.ui.tools.FilesScreen
import app.hoshino.harness.ui.tools.DesktopSessionsScreen
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.squad.SquadPresentation
import app.hoshino.harness.ui.squad.SquadStudioScreen
import app.hoshino.harness.ui.tools.TaskExchangeScreen
import app.hoshino.harness.ui.components.GlassMenuFlightHost
import app.hoshino.harness.ui.components.toast

/** 应用根：主题 + 导航。ChatViewModel / AppViewModel 为 Activity 级，跨页面共享。 */
@Composable
fun HoshinoApp() {
    val app: AppViewModel = viewModel()
    val chat: ChatViewModel = viewModel()
    val prefs by app.prefs.collectAsStateWithLifecycle()
    val custom by app.customization.collectAsStateWithLifecycle()
    val customizationError by app.customizationError.collectAsStateWithLifecycle()
    val context=LocalContext.current
    LaunchedEffect(customizationError){customizationError?.let{toast(context,it)}}
    val systemDark = isSystemInDarkTheme()
    val isDark = when (prefs.themeMode) {
        ThemeMode.System -> systemDark
        ThemeMode.Light -> false
        ThemeMode.Dark, ThemeMode.Oled -> true
    }

    HoshinoTheme(mode = prefs.themeMode, bodyScale = custom.bodyScale ?: prefs.bodyScale, codeScale = custom.codeScale ?: prefs.codeScale,
        accent=custom.accent?.let{Color(android.graphics.Color.parseColor(it))},tokens=custom.raw.optJSONObject("themes")?.optJSONObject(custom.raw.optString("theme"))?:custom.raw.optJSONObject("tokens"), motion = prefs.motion, style = prefs.themeStyle) {
        val nav = rememberNavController()
        LaunchedEffect(nav) {
            M2Intents.pending.collect { task ->
                if (task != null && nav.currentDestination?.route != Routes.CHAT) {
                    if (!nav.popBackStack(Routes.CHAT, inclusive = false)) nav.navigate(Routes.CHAT)
                }
            }
        }
        LaunchedEffect(nav) {
            MicroToolWidget.requested.collect { request ->
                if (request!=null && nav.currentDestination?.route!=Routes.MICRO_TOOLS) {
                    nav.navigate(Routes.MICRO_TOOLS) { launchSingleTop=true }
                }
            }
        }
        val back: () -> Unit = { nav.popBackStack() }
        val go: (String) -> Unit = { route -> nav.navigate(route) { launchSingleTop = true } }
        // m2.21：iOS / Mika 式推入——新页从右整屏滑入，旧页左移 1/4 并略暗（视差）；返回反向。动效强度「关闭」时直接切换。
        val motion = HoshinoTheme.motion
        val dur = HoshinoMotion.ms(motion, HoshinoMotion.PAGE_MS)
        val ease = HoshinoMotion.Decelerate

        GlassMenuFlightHost {
        NavHost(
            navController = nav,
            startDestination = Routes.CHAT,
            modifier = Modifier.fillMaxSize().hoshinoBackdrop(),
            // m2.22：推入推出改为统一弹簧（低弹跳、中高刚度），旧页 1/4 视差 + 压暗，返回反向；淡入淡出仍用 Apple 式减速曲线。
            enterTransition = { if (!motion.enabled) EnterTransition.None else slideInHorizontally(HoshinoMotion.pageSpring(motion)) { it } },
            // m2.25：进入虚拟屏页是「从小窗/状态条处放大」，底下的对话页只轻压暗、不滑走（同一时刻只有一种运动）。
            exitTransition = { if (targetState.destination.route == Routes.VIRTUAL_SCREEN) VirtualScreenChrome.under(motion) else if (!motion.enabled) ExitTransition.None else slideOutHorizontally(HoshinoMotion.pageSpring(motion)) { -it / 4 } + fadeOut(tween(dur, easing = ease), targetAlpha = 0.6f) },
            popEnterTransition = { if (initialState.destination.route == Routes.VIRTUAL_SCREEN) VirtualScreenChrome.underReturn(motion) else if (!motion.enabled) EnterTransition.None else slideInHorizontally(HoshinoMotion.pageSpring(motion)) { -it / 4 } + fadeIn(tween(dur, easing = ease), initialAlpha = 0.6f) },
            popExitTransition = { if (!motion.enabled) ExitTransition.None else slideOutHorizontally(HoshinoMotion.pageSpring(motion)) { it } },
        ) {
            composable(Routes.CHAT) {
                ChatScreen(
                    vm = chat,
                    isDark = isDark,
                    onToggleTheme = { app.cycleTheme(isDark) },
                    onNavigate = go,
                )
            }
            composable(Routes.TRAJECTORY) { TrajectoryScreen(chat, back) }

            // ---------- 设置
            composable(Routes.SETTINGS) { SettingsHomeScreen(viewModel(), back, go) }
            composable(Routes.M2) { M2Screen(back) }
            custom.raw.optJSONArray("pages")?.let{pages->for(i in 0 until pages.length()){val page=pages.getJSONObject(i);composable(page.getString("route")){PageScaffold(page.getString("title"),back){DiyNode(page.getJSONObject("root"),custom.raw,go)}}}}
            composable(Routes.APPEARANCE) { AppearanceScreen(app, back) }
            composable(Routes.MODELS) { ModelsScreen(viewModel(), back, go) }
            composable(Routes.SPEECH) { SpeechModelScreen(back) }
            composable(Routes.PROVIDER, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
                ProviderEditScreen(viewModel(), entry.arguments?.getString("id") ?: "", back)
            }
            composable(Routes.PRESETS) { PresetsScreen(viewModel(), back, go) }
            composable(Routes.PRESET, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
                PresetEditScreen(viewModel(), entry.arguments?.getString("id") ?: Routes.NEW_PRESET, back)
            }
            composable(Routes.SECURITY) { SecurityScreen(viewModel(), app, back, go) }
            composable(Routes.SHIZUKU) { ShizukuScreen(viewModel(), back) }
            composable(Routes.PHONE) { PhoneCapabilitiesScreen(viewModel(), back) }
            composable(Routes.PHONE_SETUP) { PhoneSetupScreen(back) }
            composable(
                Routes.VIRTUAL_SCREEN,
                enterTransition = { VirtualScreenChrome.enter(motion) },
                popExitTransition = { VirtualScreenChrome.exit(motion) },
            ) { VirtualScreenPage(back) { go(Routes.MCP_VIEW) } }
            composable(Routes.APP_KNOWLEDGE) { AppKnowledgeScreen(back) }
            composable(Routes.TWEAKS) { TweaksScreen(back) { go(Routes.PHONE_SETUP) } }
            composable(Routes.KERNEL) { KernelScreen(viewModel(), back) }
            composable(Routes.DATA) { DataPrivacyScreen(viewModel(), back) }
            composable(Routes.CREDENTIALS) { CredentialsScreen(viewModel(), back) }
            composable(Routes.FEEDBACK) { FeedbackScreen(viewModel(), back) }
            composable(Routes.ABOUT) { AboutScreen(back) }

            // ---------- 扩展
            composable(Routes.PLUGINS) { PluginsScreen(viewModel(), back) }
            composable(Routes.SKILLS) { SkillsScreen(viewModel(), back) }
            composable(Routes.MCP) { McpScreen(viewModel(), back) { go(Routes.mcpServer(it)) } }
            composable(Routes.EXTERNAL_EXECUTOR) { ExternalExecutorScreen(back) }
            composable(Routes.DEVICE_HEALTH) { DeviceHealthScreen(back) { go(Routes.PHONE_SETUP) } }
            composable(Routes.CONNECTORS) { ConnectorHubScreen(back) }
            composable(Routes.MCP_VIEW) { McpViewportScreen(back) }
            composable(Routes.WORKFLOWS) { WorkflowScreen(back) }
            composable(Routes.MCP_SERVER, arguments = listOf(navArgument("name") { type = NavType.StringType })) { entry ->
                McpDetailScreen(viewModel(), entry.arguments?.getString("name") ?: "", back)
            }
            composable(Routes.HOOKS) { HooksScreen(viewModel(), back) }

            // ---------- 自动化
            composable(Routes.SCHEDULES) { SchedulesScreen(viewModel(), back) { go(Routes.LOCAL_TRIGGERS) } }
            composable(Routes.LOCAL_TRIGGERS) { LocalTriggersScreen(back) { id ->
                chat.openSession(id)
                if (!nav.popBackStack(Routes.CHAT, inclusive = false)) go(Routes.CHAT)
            } }
            composable(Routes.WORKBENCH) { TrackersScreen(back, onMicroTools={go(Routes.MICRO_TOOLS)}) }
            composable(Routes.MICRO_TOOLS) {
                PinnedToolsSheet(onDismiss=back,onAction={ action ->
                    chat.handleLiveAction(action,openOrigin=true,review={go(Routes.customAiDiff(it))},draft={ sid,value ->
                        chat.setLiveDraft(sid,value)
                        if (!nav.popBackStack(Routes.CHAT, false)) go(Routes.CHAT)
                    })
                })
            }
            composable(Routes.CUSTOM_AI) {
                CustomAiDirectoryScreen(onBack=back,onLaunch={id ->
                    chat.openCustomAi(id) { if (!nav.popBackStack(Routes.CHAT, false)) go(Routes.CHAT) }
                })
            }
            composable(Routes.CUSTOM_AI_DIFF,arguments=listOf(navArgument("key"){type=NavType.StringType})) { entry ->
                CustomAiDirectoryScreen(onBack=back,onLaunch={id->
                    chat.openCustomAi(id){if(!nav.popBackStack(Routes.CHAT,false))go(Routes.CHAT)}
                },initialProposal=entry.arguments?.getString("key"))
            }
            composable(Routes.DEMONSTRATION) { DemonstrationScreen(back) { go(Routes.VIRTUAL_SCREEN) } }
            composable(Routes.PREFERENCES) { PreferencesScreen(back) }
            composable(Routes.TOKEN_USAGE) { TokenUsageScreen(back) }
            composable(Routes.DEVICE_USAGE) { DeviceUsageScreen(back) }
            composable(Routes.ASSISTANT) { ScreenAssistantSettings(back) }
            composable(Routes.GOALS) { GoalsScreen(viewModel(), back) }

            // ---------- 工具台
            composable(Routes.TERMINAL) { TerminalScreen(viewModel(), back) }
            composable(Routes.SCREENSHOT) { ScreenshotScreen(back,{chat.attach(it)}) }
            composable(Routes.FILES) { FilesScreen(back) }
            composable(Routes.INSPECTOR) { InspectorScreen(viewModel(), back) }
            composable(Routes.WEB) { WebPreviewScreen(back) }
            composable(Routes.DESKTOP) { DesktopSessionsScreen(back) }
            composable(Routes.SQUAD) {
                val studio = androidx.compose.runtime.remember(context.applicationContext, Hoshino.client) {
                    SquadPresentation.of(context.applicationContext, Hoshino.client)
                }
                SquadStudioScreen(studio, back, onModels = { go(Routes.MODELS) },onHandoff={draft,choice->
                    if(M2Intents.pending.value==null){
                        M2Intents.pending.value=SharedTask(
                            text=draft,newTask=true,groupDraft=true,suggestedModel=studio.selectedModel(choice))
                    }else toast(context,"单聊还有待接收的草稿，请先处理。")
                })
            }
            composable(Routes.TASK_EXCHANGE) { TaskExchangeScreen(back) }
            composable(Routes.LSP) { LspScreen(viewModel(), back) }
        }
        }
    }
}
