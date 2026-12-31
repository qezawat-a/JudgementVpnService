package com.judgementray.app.ui.settings

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.judgementray.app.core.model.EngineSettings
import com.judgementray.app.data.local.AppPreferences
import com.judgementray.app.data.local.ThemeMode
import com.judgementray.app.data.remote.RuleSetManager
import com.judgementray.app.work.SubscriptionUpdateWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class AppEntry(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val icon: Drawable?,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppPreferences,
    private val ruleSets: RuleSetManager,
) : ViewModel() {

    val engine: StateFlow<EngineSettings> =
        preferences.engineSettings.stateIn(viewModelScope, SharingStarted.Eagerly, EngineSettings())
    val theme: StateFlow<ThemeMode> =
        preferences.themeMode.stateIn(viewModelScope, SharingStarted.Eagerly, ThemeMode.SYSTEM)
    val subscriptionHours: StateFlow<Int> =
        preferences.subscriptionUpdateHours.stateIn(viewModelScope, SharingStarted.Eagerly, 12)

    private val _apps = MutableStateFlow<List<AppEntry>?>(null)
    val apps: StateFlow<List<AppEntry>?> = _apps

    private val _ruleSetStatus = MutableStateFlow(ruleSetText())
    val ruleSetStatus: StateFlow<String> = _ruleSetStatus

    fun update(transform: (EngineSettings) -> EngineSettings) = viewModelScope.launch {
        val before = engine.value
        preferences.updateEngine(transform)
        val after = transform(before)
        if (after.bypassIran && !before.bypassIran) refreshRuleSets(force = false)
    }

    fun setTheme(mode: ThemeMode) = viewModelScope.launch { preferences.setThemeMode(mode) }

    fun setSubscriptionHours(hours: Int) = viewModelScope.launch {
        preferences.setSubscriptionUpdateHours(hours)
        SubscriptionUpdateWorker.schedule(context, hours, replace = true)
    }

    fun refreshRuleSets(force: Boolean = true) = viewModelScope.launch {
        _ruleSetStatus.value = "Downloading…"
        ruleSets.ensure(force = force)
        _ruleSetStatus.value = ruleSetText()
    }

    private fun ruleSetText(): String =
        if (ruleSets.available) {
            val days = ((System.currentTimeMillis() - ruleSets.lastUpdated) / 86_400_000L).coerceAtLeast(0)
            "Iran geoip + geosite rule-sets ready (updated ${if (days == 0L) "today" else "$days d ago"})"
        } else "Rule-sets not downloaded yet: .ir domains are still sent direct"

    fun loadApps() {
        if (_apps.value != null) return
        viewModelScope.launch {
            _apps.value = withContext(Dispatchers.IO) {
                val pm = context.packageManager
                @Suppress("DEPRECATION")
                val installed = pm.getInstalledApplications(PackageManager.GET_META_DATA)
                installed.asSequence()
                    .filter { it.packageName != context.packageName }
                    .map { info ->
                        AppEntry(
                            packageName = info.packageName,
                            label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName),
                            isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                                (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0,
                            icon = runCatching { pm.getApplicationIcon(info) }.getOrNull(),
                        )
                    }
                    .sortedWith(compareBy({ it.label.lowercase() }))
                    .toList()
            }
        }
    }

    fun togglePackage(pkg: String, selected: Boolean) = update { e ->
        e.copy(perAppPackages = if (selected) e.perAppPackages + pkg else e.perAppPackages - pkg)
    }

    fun setPackages(pkgs: Set<String>) = update { it.copy(perAppPackages = pkgs) }
}
