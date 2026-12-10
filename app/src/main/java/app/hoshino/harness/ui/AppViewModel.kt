package app.hoshino.harness.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import app.hoshino.harness.core.ApprovalPolicy
import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 本机 UI 偏好（主题、字号、语言、默认权限、审批策略）。持久化可替换为 DataStore。 */
data class UiPrefs(
    val themeMode: ThemeMode = ThemeMode.System,
    val bodyScale: Float = 1f,
    val codeScale: Float = 1f,
    val language: String = "简体中文",
    val defaultTier: PermissionTier = PermissionTier.WorkspaceWrite,
    val approvalPolicy: ApprovalPolicy = ApprovalPolicy.Dangerous,
    /** m2.21 动效强度。 */
    val motion: MotionLevel = MotionLevel.Standard,
    val themeStyle: ThemeStyle = ThemeStyle.Original,
)

class AppViewModel : ViewModel() {
    val customization=app.hoshino.harness.core.Hoshino.client.uiCustomization
    val customizationError=app.hoshino.harness.core.Hoshino.client.uiCustomizationError
    private val disk = app.hoshino.harness.core.Hoshino.applicationContext
        ?.getSharedPreferences(UiPrefsStorage.NAME, Context.MODE_PRIVATE)
    private val _prefs = MutableStateFlow(UiPrefsStorage.decode(disk?.all.orEmpty()))
    val prefs: StateFlow<UiPrefs> = _prefs.asStateFlow()

    init {
        viewModelScope.launch {
            _prefs.collect { prefs -> disk?.let { UiPrefsStorage.save(prefs, it) } }
        }
    }

    fun setThemeStyle(style: ThemeStyle) {
        _prefs.update { it.copy(themeStyle = style) }
    }
    fun setTheme(mode: ThemeMode) = _prefs.update { it.copy(themeMode = mode) }
    fun cycleTheme(currentlyDark: Boolean) =
        _prefs.update { it.copy(themeMode = if (currentlyDark) ThemeMode.Light else ThemeMode.Dark) }
    fun setBodyScale(v: Float) = _prefs.update { it.copy(bodyScale = v) }
    fun setCodeScale(v: Float) = _prefs.update { it.copy(codeScale = v) }
    fun setLanguage(v: String): Boolean {
        if (v == _prefs.value.language || v !in setOf("简体中文", "English")) return false
        _prefs.update { it.copy(language = v) }
        disk?.edit()?.putString("language", v)?.apply()
        return true
    }
    fun setDefaultTier(t: PermissionTier) { if(t in app.hoshino.harness.core.Hoshino.client.supportedPermissionTiers)_prefs.update { it.copy(defaultTier = t) } }
    fun setApprovalPolicy(p: ApprovalPolicy) = _prefs.update { it.copy(approvalPolicy = p) }
    fun setMotion(m: MotionLevel) = _prefs.update { it.copy(motion = m) }
}
