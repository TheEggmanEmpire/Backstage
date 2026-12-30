package com.eggman.backstage.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The wavy bar of work in progress; [progress] is null while its end is unknown. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BackstageProgress(modifier: Modifier = Modifier, progress: Float? = null) =
    if (progress == null) LinearWavyProgressIndicator(modifier.fillMaxWidth())
    else LinearWavyProgressIndicator({ progress.coerceIn(0f, 1f) }, modifier.fillMaxWidth())

/** The shape-shifting mark of something that is running. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BusyMark(modifier: Modifier = Modifier, size: Dp = 24.dp, color: Color = MaterialTheme.colorScheme.primary) = LoadingIndicator(modifier.size(size), color)
