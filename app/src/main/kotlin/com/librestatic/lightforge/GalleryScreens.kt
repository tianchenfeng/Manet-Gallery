package com.librestatic.lightforge

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.librestatic.lightforge.core.preferences.ThemeMode
import com.librestatic.lightforge.core.preferences.ThemePalette
import com.librestatic.lightforge.core.database.*
import com.librestatic.lightforge.core.thumbnail.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn

internal fun String.albumName()=trimEnd('/').substringAfterLast('/').ifEmpty { "根目录" }

@Composable
internal fun GalleryDock(page:Int,go:(Int)->Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical=6.dp),horizontalArrangement=Arrangement.Center,
        verticalAlignment=Alignment.CenterVertically) {
        Surface(shape=CircleShape,color=MaterialTheme.colorScheme.surfaceContainer,shadowElevation=3.dp) {
            Row(Modifier.padding(4.dp)) {
                listOf(0 to "照片",5 to "合集",6 to "设置").forEachIndexed { index,(id,label) ->
                    val active=id==page
                    Surface(onClick={go(id)},shape=CircleShape,
                        color=if(active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer) {
                        Row(Modifier.height(48.dp).padding(horizontal=13.dp),verticalAlignment=Alignment.CenterVertically) {
                            if(active) Icon(painterResource(listOf(R.drawable.m_photo,R.drawable.m_album,R.drawable.m_settings)[index]),
                                null,Modifier.size(24.dp).padding(end=4.dp))
                            Text(label,style=MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Surface(onClick={go(7)},shape=CircleShape,color=MaterialTheme.colorScheme.surfaceContainer,shadowElevation=3.dp) {
            Icon(painterResource(R.drawable.m_search),"搜索",Modifier.size(54.dp).padding(15.dp))
        }
    }
}

private data class Album(val id:ManetBlock,val cover:Shot,var count:Int=0)

@Composable
private fun AlbumCard(row:Album,loader:ThumbnailLoader?,modifier:Modifier,open:(ManetBlock)->Unit) {
    val s=row.cover
    Column(modifier.clip(RoundedCornerShape(14.dp)).clickable {open(row.id)}) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.07f).clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
            val image by produceState<android.graphics.Bitmap?>(null,s,loader) {
                value=try { loader?.load(ThumbnailRequest(s.keyId,s.generationModified,480,480)) }
                catch(e:CancellationException){throw e} catch(_:Exception){null}
            }
            image?.let {Image(it.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)}
        }
        Row(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(row.id.path.albumName(),Modifier.weight(1f,false),maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text("  ("+row.count+")",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun Albums(dao:ManetDao,video:Boolean,loader:ThumbnailLoader?,people:List<PersonRow>,overview:Boolean,
    grid:LazyGridState,overviewState:LazyListState,go:(Int)->Unit,openPerson:(String)->Unit,open:(ManetBlock)->Unit) {
    val albums by remember(dao,video) {
        dao.shots(video,false,null,null,null,"").map { shots ->
            val grouped=linkedMapOf<ManetBlock,Album>()
            shots.forEach { shot ->
                val id=ManetBlock(shot.volumeName,shot.relativePath.orEmpty())
                grouped.getOrPut(id){ Album(id,shot) }.count++
            }
            grouped.values.toList()
        }.flowOn(Dispatchers.Default)
    }.collectAsStateWithLifecycle(emptyList())
    if(!overview) {
        LazyVerticalGrid(GridCells.Fixed(if(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp>=600) 4 else 2),
            state=grid,contentPadding=PaddingValues(12.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)) {
            items(albums,key={it.id.toString()}) {AlbumCard(it,loader,Modifier.fillMaxWidth(),open)}
        }
    } else LazyColumn(state=overviewState,verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(bottom=20.dp)) {
        item {Section("人物"){go(2)}}
        item {
            if(people.isEmpty()) TextButton(onClick={go(2)},modifier=Modifier.padding(horizontal=12.dp)){Text("查看本机人物分析")}
            else LazyRow(contentPadding=PaddingValues(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                items(people.take(16),key={it.clusterId}) { row ->
                    Column(Modifier.width(100.dp).clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
                        .clickable {openPerson(row.clusterId)}.padding(vertical=12.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        Portrait(dao,row,loader,80)
                        row.displayName?.takeIf{it.isNotBlank()}?.let {Text(it,Modifier.padding(top=6.dp),maxLines=1)}
                    }
                }
            }
        }
        item {Section("本机相册"){go(1)}}
        item {
            LazyRow(contentPadding=PaddingValues(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                items(albums.take(16),key={it.id.toString()}) {AlbumCard(it,loader,Modifier.width(156.dp),open)}
            }
        }
        item {
            Row(Modifier.padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                listOf(3 to "收藏",4 to "文件夹名单").forEach { (id,label) ->
                    FilledTonalButton(onClick={go(id)},modifier=Modifier.weight(1f).height(56.dp),shape=RoundedCornerShape(18.dp)){Text(label)}
                }
            }
        }
    }
}

@Composable private fun Section(title:String,open:()->Unit) {
    Row(Modifier.padding(horizontal=20.dp),verticalAlignment=Alignment.CenterVertically) {
        Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
        TextButton(onClick=open){Text("查看全部")}
    }
}

@Composable private fun GroupTitle(title:String) {
    Text(title,Modifier.padding(start=18.dp,top=22.dp,bottom=6.dp),color=MaterialTheme.colorScheme.primary,
        style=MaterialTheme.typography.labelLarge)
}

@Composable private fun Option(title:String,note:String="",toggle:Boolean?=null,click:()->Unit) {
    ListItem(headlineContent={Text(title)},supportingContent=if(note.isBlank()) null else {{Text(note)}},
        modifier=Modifier.clickable(onClick=click),trailingContent={
            if(toggle!=null) Switch(toggle,null) else Text("›",style=MaterialTheme.typography.titleLarge)
        })
    HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=.45f))
}

@Composable internal fun GallerySettings(vm:GalleryViewModel,folded:Boolean,fold:()->Unit,video:Boolean,setVideo:()->Unit,go:(Int)->Unit,request:()->Unit,
    schedule:()->Unit,columns:Int,cycle:()->Unit,grouped:Boolean,group:()->Unit,reverse:Boolean,sort:()->Unit) {
    val context=LocalContext.current
    val prefs=remember { context.getSharedPreferences("manet",0) }
    var seconds by remember {mutableIntStateOf(prefs.getInt("seconds",5))}
    var input by remember {mutableStateOf<String?>(null)}
    input?.let { text ->
        val value=text.toIntOrNull()?:0
        AlertDialog(onDismissRequest={input=null},title={Text("单项播放时长")},text={
            OutlinedTextField(text,{input=it.filter(Char::isDigit).take(5)},singleLine=true,label={Text("秒")},
                keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Number))
        },confirmButton={TextButton(enabled=value>0,onClick={seconds=value;prefs.edit().putInt("seconds",value).apply();input=null}){Text("保存")}},
            dismissButton={TextButton(onClick={input=null}){Text("取消")}})
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        val settings by vm.gallerySettings.collectAsStateWithLifecycle()
        val theme=settings.appearance
        GroupTitle("主题")
        Option("主题模式",listOf("跟随系统","浅色","深色")[theme.mode.ordinal]) {
            val next=ThemeMode.entries[(theme.mode.ordinal+1)%ThemeMode.entries.size]
            vm.updateGallerySettings { it.copy(appearance=it.appearance.copy(mode=next,
                palette=if(it.appearance.palette==ThemePalette.MinimalistBlack) ThemePalette.Neutral else it.appearance.palette)) }
        }
        Option("主题颜色",listOf("系统配色","中性","柔和","清爽","暖色","极简黑 · 始终深色")[theme.palette.ordinal]) {
            val next=ThemePalette.entries[(theme.palette.ordinal+1)%ThemePalette.entries.size]
            vm.updateGallerySettings { it.copy(appearance=it.appearance.copy(palette=next)) }
        }
        GroupTitle("媒体与隐私")
        Option("文件夹名单与 JSON 备份","管理黑名单、白名单和固定备份文件夹"){go(4)}
        Option("媒体访问权限","选择允许相册访问的照片和视频",click=request)
        Option("显示视频","同时影响相册、人物、搜索和幻灯片",video,setVideo)
        GroupTitle("显示")
        Option("折叠同名文件","照片和人物页按完整文件名保留第一项。同名不同图也会折叠，文件夹可查看全部。",folded,fold)
        MotionOption("浏览图片动画","browseMotion",0)
        Option("缩略图列数","$columns 列",click=cycle)
        Option("按日期分组",toggle=grouped,click=group)
        Option("时间排序",if(reverse) "最早优先" else "最新优先",click=sort)
        GroupTitle("人物")
        Option("本地人物分析","扫描进度、暂停与恢复、相似人物"){go(2)}
        Option("待归类人脸","设置自动重试日期和时间",click=schedule)
        GroupTitle("幻灯片")
        MotionOption("幻灯片播放动画","slideMotion",3)
        Option("单项播放时长",seconds.toString()+" 秒 · 短视频自动循环补足时长"){input=seconds.toString()}
        listOf("shuffle" to "随机洗牌","loop" to "循环播放","mute" to "视频静音").forEach { (key,label) ->
            var checked by remember {mutableStateOf(prefs.getBoolean(key,key!="shuffle"))}
            Option(label,toggle=checked){checked=!checked;prefs.edit().putBoolean(key,checked).apply()}
        }
        GroupTitle("关于")
        ListItem(headlineContent={Text("Manet Gallery")},supportingContent={Text("本机处理 · 基于 Lightforge")})
    }
}
