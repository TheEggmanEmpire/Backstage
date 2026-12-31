package com.eggman.backstage.ui.components

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.eggman.backstage.privileged.PrivilegeProviders
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Opens the page of the privilege manager the desktop needs, with that app's name and icon. */
@Composable
fun PrivilegeManagerButton(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var icon by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(Unit) { icon = withContext(Dispatchers.IO) { PrivilegeManagerIcon.load(context) } }
    FilledTonalButton(onClick = { PrivilegeManagerIcon.open(context, PrivilegeProviders.SHIZUKU_NEXT_DOWNLOAD) }, modifier = modifier.fillMaxWidth()) {
        val shown = icon
        if (shown != null) Image(shown, contentDescription = null, modifier = Modifier.size(24.dp).clip(RoundedCornerShape(6.dp)))
        else Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(8.dp))
        Text(PrivilegeProviders.SHIZUKU_NEXT)
    }
}

internal object PrivilegeManagerIcon {
    const val URL = "https://raw.githubusercontent.com/rushiranpise/Shizuku-Next/HEAD/manager/src/main/res/mipmap-xxxhdpi/ic_launcher.png"
    private val client by lazy { OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build() }

    /** The icon from the app's repository, fetched once and cached. An installed Shizuku with the same package name may be another app. */
    fun load(context: Context): ImageBitmap? {
        val file = File(context.cacheDir, "privilege-icon-shizuku-next.img")
        if (!file.isFile || file.length() == 0L) runCatching {
            client.newCall(Request.Builder().url(URL).build()).execute().use { response ->
                if (response.isSuccessful) response.body?.bytes()?.let { bytes ->
                    if (bytes.size in 1..512_000) file.writeBytes(bytes)
                }
            }
        }
        return runCatching { BitmapFactory.decodeFile(file.path)?.asImageBitmap() }.getOrNull()
    }

    fun open(context: Context, url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
