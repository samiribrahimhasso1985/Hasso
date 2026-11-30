package com.fx3studio.app.ui.background

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.fx3studio.app.AppContainer
import com.fx3studio.app.ui.Navigator
import com.fx3studio.domain.model.Photo
import com.fx3studio.domain.model.PhotoSource
import com.fx3studio.domain.repository.NewPhoto
import com.fx3studio.feature.background.domain.BackgroundOption
import com.fx3studio.feature.background.ui.SmartBackgroundDirector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Hosts the AI Smart Background Director for one photo and stores the approved composite as a NEW photo. */
@Composable
fun BackgroundRoute(c: AppContainer, nav: Navigator, photoId: Long, preselected: String?) {
    var photo by remember { mutableStateOf<Photo?>(null) }
    LaunchedEffect(photoId) { photo = c.photos.get(photoId) }
    val p = photo ?: run { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return }
    SmartBackgroundDirector(
        photoPath = p.editSourcePath,
        repository = c.backgrounds,
        composer = c.backgroundComposer,
        advisor = c.backgroundAdvisor,
        preselectedBackgroundId = preselected,
        onKeepOriginal = { nav.editor(p.id) },
        onSaveComposite = { bmp, option -> saveComposite(c, p, bmp, option) },
        onOpenEditor = { nav.editor(it) },
    )
}

suspend fun saveComposite(c: AppContainer, original: Photo, bmp: Bitmap, option: BackgroundOption): Long = withContext(Dispatchers.IO) {
    val tmp = File.createTempFile("composite", ".jpg", c.app.cacheDir)
    try {
        tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        val name = original.fileName.substringBeforeLast('.') + "_bg_" + option.id.removePrefix("file:").take(20) + ".jpg"
        tmp.inputStream().use {
            c.photos.importFromStream(NewPhoto(name, "image/jpeg", System.currentTimeMillis(), PhotoSource.BACKGROUND_COMPOSITE, original.customerId, original.sessionId), it)
        }.id
    } finally { tmp.delete() }
}
