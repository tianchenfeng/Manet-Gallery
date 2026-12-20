package com.librestatic.lightforge

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import android.content.ContentValues
import android.content.res.Configuration
import android.graphics.Bitmap
import android.provider.MediaStore
import com.librestatic.lightforge.core.database.*
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*

class ManetOrientationTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()

    @Test fun stillAndSlideshowRotateWithoutRecreatingViewer() {
        val activity=compose.activity
        val resolver=activity.contentResolver
        val volume=MediaStore.VOLUME_EXTERNAL_PRIMARY
        val uri=requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(volume),ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME,"manet-orientation-"+java.util.UUID.randomUUID()+".png")
            put(MediaStore.Images.Media.MIME_TYPE,"image/png")
            put(MediaStore.Images.Media.IS_PENDING,1)
        }))
        try {
            resolver.openOutputStream(uri)!!.use {
                Bitmap.createBitmap(300,150,Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.BLUE) }
                    .compress(Bitmap.CompressFormat.PNG,100,it)
            }
            val shot=Shot(volume,uri.lastPathSegment!!.toLong(),1,1L,1L,false)
            val db=GalleryDatabaseFactory.open(activity)
            val mode=androidx.compose.runtime.mutableIntStateOf(0)
            compose.runOnUiThread { activity.setContent {
                androidx.compose.runtime.key(mode.intValue) {
                    ManetViewer(listOf(shot),0,if(mode.intValue==0) null else PlayOptions(20,false,true,true),
                        db,emptyList(),{}, {}, {_,_,_->})
                }
            }
            }
            for(i in 0..1){
                compose.runOnIdle { mode.intValue=i }
                if(i==1) compose.onNodeWithText("暂停").performClick()
                compose.onNodeWithText("横屏").performClick()
                compose.waitUntil(8000){ activity.resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE }
                assertSame(activity,compose.activity)
                if(i==1) compose.onNodeWithText("继续").assertExists()
                compose.onNodeWithText("竖屏").performClick()
                compose.waitUntil(8000){ activity.resources.configuration.orientation==Configuration.ORIENTATION_PORTRAIT }
                compose.onNodeWithText("此媒体无法读取").assertDoesNotExist()
            }
        } finally { resolver.delete(uri,null,null) }
    }
}