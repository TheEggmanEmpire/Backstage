package com.eggman.backstage.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.eggman.backstage.host.AppPopupSize
import com.eggman.backstage.host.AppScreenSize
import com.eggman.backstage.host.DeviceScreens
import com.eggman.backstage.ui.NumberSetting
import com.eggman.backstage.ui.components.ChoiceGroup
import com.eggman.backstage.ui.components.SettingBlock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun AppScreenSettings(store: BackstageSettingsStore) {
    var size by remember { mutableStateOf(store.appScreenSize) }
    var popup by remember { mutableStateOf(store.appPopupSize) }
    val context = LocalContext.current
    // Unfolding while the page is open adds the screen.
    val own by produceState(emptyMap<AppScreenSize, com.eggman.backstage.host.DeviceScreen>(), LocalConfiguration.current) {
        value = withContext(Dispatchers.IO) { DeviceScreens.choices(context) }
    }
    val sizes = AppScreenSize.entries.filter {
        it in own || it !in setOf(AppScreenSize.INNER_SCREEN,
            AppScreenSize.MIDDLE_SCREEN, AppScreenSize.OUTER_SCREEN)
    }
    SettingsSection("Per-app screens", "Apps that run on a screen of their own. A new size applies to the next app you or the agent opens.") {
        SettingBlock("Per-app screen size") {
            ChoiceGroup(sizes.map { it to it.label }, size, { size = it; store.appScreenSize = it })
            if (size == AppScreenSize.CUSTOM) {
                NumberSetting("Width in dp (240–1920)", store.appScreenWidthDp, Modifier.fillMaxWidth()) { store.appScreenWidthDp = it }
                NumberSetting("Height in dp (240–1920)", store.appScreenHeightDp, Modifier.fillMaxWidth()) { store.appScreenHeightDp = it }
            } else if (size in own) own.getValue(size).let { Text("Lays apps out like this phone's ${size.label.lowercase()} (${it.width} × ${it.height})", style = MaterialTheme.typography.bodySmall) }
            else if (size.widthDp > 0) Text("${size.widthDp} × ${size.heightDp} dp", style = MaterialTheme.typography.bodySmall)
        }
        SettingBlock("Pop-out size", "Resize a popped-out screen by dragging one of its top corners, or with two fingers.") {
            ChoiceGroup(AppPopupSize.entries.map { it to it.label }, popup, { popup = it; store.appPopupSize = it })
        }
    }
}
