package io.zer0.muse.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import io.zer0.muse.data.media.readableMediaFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun localMediaAvailable(path: String): Boolean? = key(path) {
    produceState<Boolean?>(null) {
        value = withContext(Dispatchers.IO) { readableMediaFile(path) != null }
    }.value
}
