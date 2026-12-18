package com.polyphemus.feature.models

import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.rememberPolyphemusHaptics

/** Opens the Hugging Face model card of [repo] in the browser. */
@Composable
internal fun HfCardButton(repo: String) {
    val haptics = rememberPolyphemusHaptics()
    val uri = LocalUriHandler.current
    val label = stringResource(R.string.models_hf_card)
    IconButton(
        onClick = { haptics.perform(HapticEvent.Tap); uri.openUri("https://huggingface.co/$repo") },
        modifier = Modifier.semantics { contentDescription = label },
    ) { Text("\uD83E\uDD17") }
}
