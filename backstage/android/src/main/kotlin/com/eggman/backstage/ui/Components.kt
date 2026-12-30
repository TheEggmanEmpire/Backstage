package com.eggman.backstage.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eggman.backstage.ui.components.ActionButton
import com.eggman.backstage.ui.components.BackstageTextField
import com.eggman.backstage.ui.components.GroupHeading
import com.eggman.backstage.ui.components.SegmentedGroup
import com.eggman.backstage.ui.components.SwitchRow

/** The one card of every screen: quiet container, 20 dp corners (the theme's medium shape), no shadow. */
@Composable
fun BackstageCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = CardDefaults.cardColors(containerColor = containerColor)
    if (onClick == null) Card(modifier, colors = colors, content = content)
    else Card(onClick, modifier, colors = colors, content = content)
}

/** A page's main action. */
@Composable
fun PrimaryButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    Button(onClick, modifier.heightIn(min = 56.dp), enabled = enabled) {
        ProvideTextStyle(MaterialTheme.typography.titleMedium) { content() }
    }
}

/** Height of the title row, equal to the app bar of the Flutter pages and the head of the menu. */
internal val HEADER_HEIGHT = 64.dp

/** The widest a page of settings, tasks or messages gets; wider windows centre it. */
internal val CONTENT_MAX_WIDTH = 760.dp

/**
 * Title row of a page. A page below another one has [onBack], a main page the [menu] button, which is null while the menu
 * stays open beside the page. [icon] is the one the page has in the menu.
 */
@Composable
fun PageHeader(
    title: String, onBack: (() -> Unit)? = null, menu: (@Composable () -> Unit)? = null, icon: ImageVector? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val button = onBack != null || menu != null
    Row(Modifier.fillMaxWidth().heightIn(min = HEADER_HEIGHT).padding(start = if (button) 4.dp else 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) ActionButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack) else menu?.invoke()
        if (icon != null) Icon(icon, null, Modifier.padding(start = if (button) 4.dp else 0.dp, end = 8.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, Modifier.weight(1f).padding(horizontal = 4.dp), style = MaterialTheme.typography.headlineSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

/** A scrolling page body: centred, at most [CONTENT_MAX_WIDTH] wide. */
@Composable
fun PageBody(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Box(modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = CONTENT_MAX_WIDTH).fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

/** A titled group of settings. Its rows are segments of one rounded list ([SegmentedGroup]). */
@Composable
fun Section(title: String?, subtitle: String? = null, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        if (title != null) GroupHeading(title, detail = subtitle)
        else if (subtitle != null) Text(subtitle, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        SegmentedGroup(content = content)
    }
}

@Composable
fun ToggleRow(label: String, detail: String?, checked: Boolean, enabled: Boolean = true, icon: ImageVector? = null, onChange: (Boolean) -> Unit) =
    SwitchRow(label, detail, checked, enabled, icon, onChange)

/** A toggle bound to a settings getter/setter, re-read on each composition key change. */
@Composable
fun SettingToggle(label: String, detail: String?, get: () -> Boolean, enabled: Boolean = true, icon: ImageVector? = null, set: (Boolean) -> Unit) {
    var v by remember { mutableStateOf(get()) }
    ToggleRow(label, detail, v, enabled, icon) { v = it; set(it) }
}

@Composable
fun NumberSetting(label: String, value: Int, modifier: Modifier = Modifier, onChange: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    BackstageTextField(
        text, { t -> text = t.filter(Char::isDigit).take(6); text.toIntOrNull()?.let(onChange) }, modifier,
        label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

@Composable
fun CodeBlock(text: String) {
    Text(
        text, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

fun copyToClipboard(context: Context, label: String, text: String, sensitive: Boolean = false) {
    val clip = ClipData.newPlainText(label, text)
    if (sensitive) {
        // Hide secrets from the clipboard preview / keyboard suggestions (Android 13+).
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
}
