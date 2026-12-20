package com.librestatic.lightforge

import android.app.Activity
import android.content.ContentUris
import android.graphics.ImageDecoder
import android.os.SystemClock
import android.provider.MediaStore
import android.view.TextureView
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlayer
import com.librestatic.lightforge.core.database.*
import kotlinx.coroutines.*

@Composable
internal fun PlaySettings(close: ()->Unit) {
    val prefs=LocalContext.current.getSharedPreferences("manet",0)
    var seconds by remember { mutableStateOf(prefs.getInt("seconds",5).toString()) }
    var shuffle by remember { mutableStateOf(prefs.getBoolean("shuffle",false)) }
    var loop by remember { mutableStateOf(prefs.getBoolean("loop",true)) }
    var mute by remember { mutableStateOf(prefs.getBoolean("mute",true)) }
    var frequency by remember { mutableIntStateOf(prefs.getInt("frequency",0)) }
    val context=LocalContext.current
    val initial=remember { java.time.LocalDateTime.now().plusDays(1).withHour(2).withMinute(0).withSecond(0).withNano(0) }
    var anchor by remember { mutableStateOf(java.time.LocalDateTime.parse(prefs.getString("anchor",initial.toString()))) }
    var menu by remember { mutableStateOf(false) }
    var changed by remember { mutableStateOf(false) }
    val next=RetrySchedule.next(frequency,anchor)
    AlertDialog(onDismissRequest=close,title={ Text("设置") },text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("幻灯片",style=MaterialTheme.typography.titleMedium)
            OutlinedTextField(seconds,{ seconds=it.filter(Char::isDigit).take(5) },label={ Text("每项时长（秒）") },singleLine=true)
            Text("视频从头开始，短片自动循环到指定时长。",style=MaterialTheme.typography.bodySmall)
            Row(verticalAlignment=Alignment.CenterVertically) { Checkbox(shuffle,{shuffle=it}); Text("随机洗牌") }
            Row(verticalAlignment=Alignment.CenterVertically) { Checkbox(loop,{loop=it}); Text("循环播放") }
            Row(verticalAlignment=Alignment.CenterVertically) { Checkbox(mute,{mute=it}); Text("视频静音") }
            HorizontalDivider()
            Text("待归类人脸",style=MaterialTheme.typography.titleMedium)
            Box {
                TextButton(onClick={menu=true}) { Text("自动重试 · "+RetrySchedule.choices[frequency]+" ▾") }
                DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                    RetrySchedule.choices.forEachIndexed { i,s ->
                        DropdownMenuItem(text={Text(s)},onClick={frequency=i;menu=false;changed=true})
                    }
                }
            }
            if(frequency!=0) {
                Row {
                    TextButton(onClick={
                        android.app.DatePickerDialog(context,{_,y,m,d ->
                            anchor=java.time.LocalDateTime.of(java.time.LocalDate.of(y,m+1,d),anchor.toLocalTime());changed=true
                        },anchor.year,anchor.monthValue-1,anchor.dayOfMonth).show()
                    }) { Text(anchor.toLocalDate().toString()) }
                    TextButton(onClick={
                        android.app.TimePickerDialog(context,{_,h,m ->
                            anchor=anchor.withHour(h).withMinute(m);changed=true
                        },anchor.hour,anchor.minute,true).show()
                    }) { Text(anchor.toLocalTime().toString()) }
                }
                Text(if(next==null) "请选择未来的时间" else "下次计划 "+java.text.SimpleDateFormat("yyyy-MM-dd E HH:mm",java.util.Locale.CHINA).format(java.util.Date(next)),
                    style=MaterialTheme.typography.bodySmall)
                Text("以所选日期为起点，仅匹配尚未归类的脸。电量不足、暂停或系统省电时会推迟。",style=MaterialTheme.typography.bodySmall)
            }
            val last=prefs.getLong("lastRetry",0)
            if(last>0) Text("上次自动归类 "+prefs.getInt("lastCount",0)+" 张脸",style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={
        TextButton(enabled=(seconds.toIntOrNull() ?: 0)>0 && (!changed || frequency==0 || next!=null),onClick={
            if(changed) RetrySchedule.save(context,frequency,anchor)
            prefs.edit().putInt("seconds",seconds.toInt()).putBoolean("shuffle",shuffle)
                .putBoolean("loop",loop).putBoolean("mute",mute).apply()
            close()
        }) { Text("保存") }
    },dismissButton={ TextButton(onClick=close) { Text("取消") } })
}

@Composable
internal fun ManetViewer(shots: List<Shot>,start: Int,options: PlayOptions?,db: GalleryDatabase,persons: List<PersonRow>,
                         close: ()->Unit,star: (Shot)->Unit,correct: (FaceRow,Shot,String?)->Unit) {
    val context=LocalContext.current
    val activity=context as Activity
    val window=activity.window
    val horizontal=androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    DisposableEffect(activity) {
        val previous=activity.requestedOrientation
        onDispose { activity.requestedOrientation=previous }
    }
    val view=LocalView.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground=lifecycle==Lifecycle.State.RESUMED
    val queue=remember { ManetQueue(shots.size,options?.shuffle==true,options?.loop==true,start) }
    var epoch by remember { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    var mute by remember { mutableStateOf(options?.mute ?: false) }
    var controls by remember { mutableStateOf(true) }
    val playing=foreground && !paused
    fun move(next: Boolean) {
        if(if(next) queue.advance() else queue.back()) epoch++
        else if(next && options!=null) close()
    }
    BackHandler(onBack=close)
    DisposableEffect(playing,horizontal) {
        val previous=view.keepScreenOn
        view.keepScreenOn=playing
        val bars=window.insetsController
        val old=bars?.systemBarsBehavior
        bars?.systemBarsBehavior=WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsets.Type.systemBars())
        onDispose {
            view.keepScreenOn=previous
            bars?.show(WindowInsets.Type.systemBars())
            if(old!=null) bars?.systemBarsBehavior=old
        }
    }
    key(epoch) {
        val shot=shots[queue.index]
        val video=shot.mediaType==3
        val uri=ContentUris.withAppendedId(if(video) MediaStore.Video.Media.getContentUri(shot.volumeName)
            else MediaStore.Images.Media.getContentUri(shot.volumeName),shot.mediaStoreId)
        var ready by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        var remaining by remember { mutableLongStateOf((options?.seconds ?: 0)*1000L) }
        LaunchedEffect(playing,ready,failed) {
            if(options==null || !playing) return@LaunchedEffect
            if(failed) { delay(900); move(true); return@LaunchedEffect }
            if(!ready) { delay(15000); failed=true; return@LaunchedEffect }
            val t=SystemClock.elapsedRealtime()
            try { delay(remaining); move(true) }
            finally { remaining=(remaining-(SystemClock.elapsedRealtime()-t)).coerceAtLeast(0) }
        }
        LaunchedEffect(controls,playing,epoch) {
            if(controls && playing && options!=null) { delay(2500); controls=false }
        }
        Box(Modifier.fillMaxSize().background(Color.Black).clickable { controls=!controls }
            .pointerInput(epoch) {
                var drag=0f
                detectHorizontalDragGestures(onDragStart={ drag=0f },
                    onDragEnd={ if(kotlin.math.abs(drag)>64.dp.toPx()) move(drag<0) }) { _,x -> drag+=x }
            },contentAlignment=Alignment.Center) {
            if(video) {
                var aspect by remember { mutableFloatStateOf(1f) }
                val player=remember { ExoPlayer.Builder(context).build() }
                DisposableEffect(player) {
                    player.addListener(object: Player.Listener {
                        override fun onRenderedFirstFrame() { ready=true }
                        override fun onPlayerError(error: PlaybackException) { failed=true }
                        override fun onVideoSizeChanged(videoSize: VideoSize) {
                            if(videoSize.height>0 && videoSize.width>0)
                                aspect=videoSize.width.toFloat()*videoSize.pixelWidthHeightRatio/videoSize.height
                        }
                    })
                    player.repeatMode=Player.REPEAT_MODE_ONE
                    player.setMediaItem(MediaItem.fromUri(uri))
                    player.prepare()
                    onDispose { player.release() }
                }
                SideEffect { player.volume=if(mute) 0f else 1f; player.playWhenReady=playing && !failed }
                AndroidView(factory={ TextureView(it).also(player::setVideoTextureView) },modifier=Modifier.aspectRatio(aspect))
            } else {
                val image by produceState<android.graphics.Bitmap?>(null) {
                    try {
                        value=withContext(Dispatchers.IO) {
                            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver,uri)) { decoder,info,_ ->
                                val size=info.size
                                val scale=2400f/maxOf(size.width,size.height)
                                if(scale<1) decoder.setTargetSize(maxOf(1,(size.width*scale).toInt()),maxOf(1,(size.height*scale).toInt()))
                            }
                        }
                        ready=true
                    } catch(e: CancellationException) { throw e } catch(_:Exception) { failed=true }
                }
                image?.let { Image(it.asImageBitmap(),null,Modifier.fillMaxSize()) }
            }
            if(failed) Text("此媒体无法读取",color=Color.White)
            if(controls || paused) {
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha=.72f))
                    .navigationBarsPadding().padding(8.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    CompositionLocalProvider(LocalContentColor provides Color.White) {
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton(onClick=close) { Text("返回",color=Color.White) }
                            TextButton(onClick={
                                activity.requestedOrientation=if(horizontal)
                                    android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            }) { Text(if(horizontal) "竖屏" else "横屏",color=Color.White) }
                            TextButton(onClick={ move(false) }) { Text("上一项",color=Color.White) }
                            if(video || options!=null) TextButton(onClick={ paused=!paused }) { Text(if(paused) "继续" else "暂停",color=Color.White) }
                            TextButton(onClick={ move(true) }) { Text("下一项",color=Color.White) }
                            if(video) TextButton(onClick={ mute=!mute }) { Text(if(mute) "开声音" else "静音",color=Color.White) }
                        }
                        if(options==null) {
                            val faces by remember { db.manet().faces(shot.volumeName,shot.mediaStoreId) }.collectAsState(emptyList())
                            val starred by remember { db.manet().starred(shot.volumeName,shot.mediaStoreId) }.collectAsState(shot.starred)
                            var correcting by remember { mutableStateOf<FaceRow?>(null) }
                            val tiles by produceState<Map<Int,CoverFace?>>(emptyMap(),faces) {
                                value=faces.associate { it.faceOrdinal to db.manet().faceAt(shot.volumeName,shot.mediaStoreId,it.faceOrdinal) }
                            }
                            val editScope=rememberCoroutineScope()
                            correcting?.let { face ->
                                var input by remember(face) { mutableStateOf("") }
                                var duplicate by remember(face) { mutableStateOf<PersonRow?>(null) }
                                var warning by remember(face) { mutableStateOf(false) }
                                duplicate?.let { row ->
                                    AlertDialog(onDismissRequest={duplicate=null},title={Text("已有同名人物")},
                                        text={ Column {
                                            Row { FaceTile(tiles[face.faceOrdinal]); Portrait(db.manet(),row) }
                                            Text("将这张脸归到已有的「${row.label()}」吗？")
                                        } },
                                        confirmButton={TextButton(onClick={correct(face,shot,row.clusterId);correcting=null}){Text("确认合并")}},
                                        dismissButton={TextButton(onClick={duplicate=null}){Text("取消")}})
                                }
                                if(duplicate==null) AlertDialog(onDismissRequest={ correcting=null },title={
                                    Row(verticalAlignment=Alignment.CenterVertically) {
                                        FaceTile(tiles[face.faceOrdinal])
                                        Text("  纠正人物归属")
                                    }
                                },text={
                                    Column {
                                        if(face.clusterId!="@pending") TextButton(onClick={
                                            correct(face,shot,"@reject"); correcting=null
                                        }) { Text("分错了，移到待归类") }
                                        OutlinedTextField(input,{input=it.take(80);warning=false},label={Text("查找或输入姓名")},singleLine=true)
                                        if(warning) Text("已有同名人物，请先恢复相关文件夹或显示视频")
                                        if(face.clusterId=="@pending" && input.isNotBlank()) TextButton(onClick={
                                            editScope.launch {
                                                val old=com.librestatic.lightforge.core.ml.PersonCorrectionRepository(db).sameName(input)
                                                if(old==null) {correct(face,shot,"@name:"+input.trim());correcting=null}
                                                else if(old.total>0 && persons.none { it.clusterId==old.clusterId }) warning=true
                                                else duplicate=old
                                            }
                                        }) { Text("保存姓名") }
                                        Text("指定人物",style=MaterialTheme.typography.titleSmall)
                                        LazyColumn(Modifier.heightIn(max=250.dp)) {
                                            items(persons.filter { it.clusterId!=face.clusterId && it.label().contains(input.trim(),true) },key={it.clusterId}) { target ->
                                                PersonChoice(db.manet(),target) {correct(face,shot,target.clusterId);correcting=null}
                                            }
                                        }
                                    }
                                },confirmButton={
                                    if(face.clusterId!="@pending") TextButton(onClick={ correct(face,shot,null); correcting=null }) { Text("拆为新人物") }
                                },dismissButton={ TextButton(onClick={ correcting=null }) { Text("取消") } })
                            }
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                TextButton(onClick={ star(shot.copy(starred=starred)) }) { Text(if(starred) "★ 取消收藏" else "☆ 收藏",color=Color.White) }
                                faces.forEach { face ->
                                    TextButton(onClick={ correcting=face }) {
                                        FaceTile(tiles[face.faceOrdinal],36)
                                        Text(" 纠正"+face.displayName?.let { " $it" }.orEmpty(),color=Color.White)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
