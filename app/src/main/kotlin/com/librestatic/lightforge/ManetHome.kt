package com.librestatic.lightforge

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.librestatic.lightforge.core.database.*
import com.librestatic.lightforge.core.ml.*
import com.librestatic.lightforge.core.model.MediaKey
import com.librestatic.lightforge.core.model.GrantLevel
import com.librestatic.lightforge.core.thumbnail.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId

internal data class PlayOptions(val seconds: Int, val shuffle: Boolean, val loop: Boolean, val mute: Boolean)
private data class Session(val shots: List<Shot>, val start: Int, val options: PlayOptions?)
internal fun PersonRow.label() = displayName.orEmpty()
internal val Shot.keyId get() = MediaKey(volumeName,mediaStoreId)

@Composable
internal fun ManetHome(vm: GalleryViewModel) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("manet",0) }
    val access by vm.access.collectAsStateWithLifecycle()
    val engine by vm.engineState.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.onPermissionRequestResult()
    }
    val request: () -> Unit = {
        launcher.launch(when {
            Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        })
    }
    Surface(Modifier.fillMaxSize()) {
        if (access.images == GrantLevel.None && access.videos == GrantLevel.None) {
            Column(Modifier.safeDrawingPadding().padding(32.dp),verticalArrangement=Arrangement.Center) {
                Text("Manet Gallery",style=MaterialTheme.typography.headlineLarge)
                Text("本地相册",style=MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(20.dp))
                Text("请选择可浏览的照片和视频。人物识别需手动开启，分析结果只保存在本机。")
                Spacer(Modifier.height(24.dp))
                Button(onClick=request) { Text("选择媒体访问范围") }
            }
            return@Surface
        }
        val database by produceState<GalleryDatabase?>(null) {
            value = withContext(Dispatchers.IO) { GalleryDatabaseFactory.open(context.applicationContext) }
        }
        val db = database ?: return@Surface
        val dao = db.manet()
        val scope = rememberCoroutineScope()
        val analysis by vm.peopleAnalysis.collectAsStateWithLifecycle()
        val loader by vm.thumbnailLoader.collectAsStateWithLifecycle()
        var video by remember { mutableStateOf(prefs.getBoolean("video",true)) }
        var page by remember { mutableIntStateOf(0) }
        var folder by remember { mutableStateOf<ManetBlock?>(null) }
        var person by remember { mutableStateOf<String?>(null) }
        var term by remember { mutableStateOf("") }
        var session by remember(access) { mutableStateOf<Session?>(null) }
        var configure by remember { mutableStateOf(false) }
        var edit by remember { mutableStateOf<PersonRow?>(null) }
        var pick by remember { mutableStateOf(false) }
        val backup=remember(dao) {FolderBackup(context,dao)}
        LaunchedEffect(backup) {withContext(Dispatchers.IO) {backup.sync()} }
        val manage = page == 4
        val persons by remember(video) { dao.people(video) }.collectAsStateWithLifecycle(emptyList())
        val peopleGrid=rememberLazyGridState()
        var companions by remember { mutableStateOf(emptySet<String>()) }
        var only by remember { mutableStateOf(false) }
        var coverChoice by remember { mutableStateOf<PersonRow?>(null) }
        var coverRevision by remember { mutableIntStateOf(0) }
        fun reset() { companions=emptySet();only=false;page=0; person=null; folder=null; term=""; pick=false }
        var history by remember { mutableStateOf(emptyList<()->Unit>()) }
        fun push() {
            val oldPage=page; val oldFolder=folder; val oldPerson=person; val oldTerm=term
            val oldOnly=only; val oldCompanions=companions
            val restore:()->Unit={
                page=oldPage; folder=oldFolder; person=oldPerson; term=oldTerm
                only=oldOnly; companions=oldCompanions;pick=false
            }
            history=history+restore
        }
        fun go(id:Int) { push();reset();page=id }
        fun back() {
            val restore=history.lastOrNull()
            if(restore==null) reset() else {history=history.dropLast(1);restore()}
        }
        fun backToPeople() {back()}
        BackHandler(history.isNotEmpty() || page!=0 || person!=null || folder!=null || term.isNotEmpty()) { back() }
        var columns by remember {mutableIntStateOf(prefs.getInt("columns",0))}
        var grouped by remember {mutableStateOf(prefs.getBoolean("dates",true))}
        var reverse by remember {mutableStateOf(prefs.getBoolean("reverse",false))}
        fun toggleVideo(){video=!video;prefs.edit().putBoolean("video",video).apply();session=null}
        fun displayColumns()=if(columns in 2..5) columns else if(folder!=null && page!=2) 2 else 3
        fun cycle(){columns=if(displayColumns()==5) 2 else displayColumns()+1;prefs.edit().putInt("columns",columns).apply()}
        fun group(){grouped=!grouped;prefs.edit().putBoolean("dates",grouped).apply()}
        fun sort(){reverse=!reverse;prefs.edit().putBoolean("reverse",reverse).apply()}
        val albumGrid=rememberLazyGridState()
        val overviewList=androidx.compose.foundation.lazy.rememberLazyListState()
        val timeline=rememberLazyStaggeredGridState()
        CompositionLocalProvider(LocalShowVideo provides video) {
        if(configure) PlaySettings { configure=false }
        var review by remember { mutableStateOf(false) }
        var working by remember { mutableStateOf(false) }
        val refiner=remember(db) { PeopleRefiner(db) }
        val repository = remember(db) { PeopleRepository(db) }
        fun update(action: suspend () -> Unit) {
            scope.launch {
                try { action() } catch (e: CancellationException) { throw e }
                catch (_: Exception) { Toast.makeText(context,"操作未完成，请刷新后重试",Toast.LENGTH_SHORT).show() }
            }
        }
        var removeFaces by remember { mutableStateOf<Pair<Shot,List<FaceRow>>?>(null) }
        removeFaces?.let { (shot,faces) ->
            AlertDialog(onDismissRequest={removeFaces=null},title={Text("从此人物移除？")},text={
                Text("只移除此人的归属，保留原文件和其他人物。移除后可在待归类中重新指定，或等待本地 AI 重试。")
            },confirmButton={ TextButton(onClick={
                removeFaces=null
                update {
                    PersonCorrectionRepository(db).rejectAll(faces.map {
                        FaceIdentityKey(shot.volumeName,shot.mediaStoreId,it.faceOrdinal)
                    },faces.first().clusterId)
                }
            }){Text("移到待归类")} },dismissButton={TextButton(onClick={removeFaces=null}){Text("取消")}})
        }
        coverChoice?.let { row ->
            val faces by remember(row,video) {dao.covers(row.clusterId,video)}.collectAsStateWithLifecycle(emptyList())
            AlertDialog(onDismissRequest={coverChoice=null},title={Text("更换精选头像")},text={
                LazyVerticalGrid(GridCells.Adaptive(72.dp),modifier=Modifier.heightIn(max=360.dp),
                    verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    items(faces,key={it.token}) { sample ->
                        Box(Modifier.clickable {
                            update {
                                dao.protectCover(row.clusterId)
                                prefs.edit().putString("cover-"+row.clusterId,sample.token).apply()
                                coverRevision++
                                coverChoice=null
                            }
                        },contentAlignment=Alignment.Center) { FaceTile(sample,68) }
                    }
                }
            },confirmButton={TextButton(onClick={
                prefs.edit().remove("cover-"+row.clusterId).apply()
                coverRevision++;coverChoice=null
            }){Text("恢复自动")}},dismissButton={TextButton(onClick={coverChoice=null}){Text("取消")}})
        }
        var mergePair by remember { mutableStateOf<Pair<PersonRow,PersonRow>?>(null) }
        mergePair?.let { (source,target) ->
            AlertDialog(onDismissRequest={mergePair=null},title={Text("是同一个人吗？")},text={
                Column {
                    Row(horizontalArrangement=Arrangement.spacedBy(20.dp)) {
                        Portrait(dao,source,loader,76)
                        Portrait(dao,target,loader,76)
                    }
                    target.displayName?.let {Text("已有姓名「$it」")}
                    Text("合并会把左侧所有照片归到右侧，保留右侧的名字。")
                }
            },confirmButton={TextButton(onClick={
                update {
                    repository.merge(target.clusterId,source.clusterId)
                    mergePair=null;edit=null
                    if(person==source.clusterId) person=target.clusterId
                    companions=companions-source.clusterId-target.clusterId
                }
            }) {Text("确认合并")}},dismissButton={TextButton(onClick={mergePair=null}) {Text("取消")}})
        }
        edit?.let { row ->
            var name by remember(row) { mutableStateOf(row.displayName.orEmpty()) }
            AlertDialog(onDismissRequest={ edit=null },title={ Text("管理人物") },text={
                Column {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Portrait(dao,row)
                        TextButton(onClick={coverChoice=row;edit=null}) { Text("更换精选头像") }
                    }
                    OutlinedTextField(name,{ name=it.take(80) },label={ Text("姓名") },singleLine=true)
                    Text("合并到以下人物",Modifier.padding(vertical=12.dp))
                    LazyColumn(Modifier.heightIn(max=240.dp)) {
                        items(persons.filterNot { it.clusterId==row.clusterId }) { target ->
                            PersonChoice(dao,target) {
                                mergePair=row to target
                            }
                        }
                    }
                }
            },confirmButton={ TextButton(onClick={
                update {
                    val same=PersonCorrectionRepository(db).sameName(name,row.clusterId)
                    when {
                        same==null -> {repository.rename(row.clusterId,name); edit=null}
                        same.total>0 && persons.none { it.clusterId==same.clusterId } ->
                            Toast.makeText(context,"已有同名人物，请先恢复相关文件夹或显示视频再合并",Toast.LENGTH_LONG).show()
                        else -> mergePair=row to same
                    }
                }
            }) { Text("保存姓名") } },
                dismissButton={ TextButton(onClick={ edit=null }) { Text("取消") } })
        }
        // A sibling of the scaffold, so the grid cannot consume the viewer's height.
        Box(Modifier.fillMaxSize()) {
        val detail=page==2 && person!=null
        val dock=page in listOf(0,5,6) && folder==null && person==null
        val title=folder?.path?.albumName() ?: listOf("照片","本机相册","人物","收藏","文件夹名单","合集","设置","搜索")[page]
        @Composable fun Header(actions:@Composable ()->Unit={}) {
            Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
                if(!dock || history.isNotEmpty()) IconButton(onClick={back()}) {Icon(painterResource(R.drawable.m_back),"返回")}
                Text(title,Modifier.weight(1f).padding(start=10.dp),maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    style=MaterialTheme.typography.headlineSmall)
                actions()
            }
        }
        Column(Modifier.safeDrawingPadding().fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth()) {
            if(page in listOf(1,4,5,6) || page==2 && !detail) Header {
                if(page==1 || page==5) TextButton(onClick={go(4)}) {Text("管理名单")}
            }
            if (engine==LibraryEngineState.Indexing || engine==LibraryEngineState.Starting) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (engine==LibraryEngineState.Error) Text("媒体索引异常，请检查权限并重新打开相册")
            if (manage) {
                FolderManager(dao,backup,vm::folderRulesChanged)
            } else if(page==6) {
                GallerySettings(vm,video,::toggleVideo,::go,request,{configure=true},displayColumns(),::cycle,grouped,::group,reverse,::sort)
            } else if(page==1 || page==5) {
                Albums(dao,video,loader,persons,page==5,albumGrid,overviewList,::go,
                    {id->go(2);person=id},{id->
                        if(page==1 && person!=null) {back();folder=id}
                        else {go(0);folder=id}
                    })
            } else if (page==2 && person==null) {
                val coverage by produceState<ScanCoverage?>(null,analysis.requested,analysis.paused,analysis.status) {
                    do {
                        value=dao.scanCoverage(FaceDetectionMlEngine.ModelVersion)
                        if (!analysis.requested || analysis.paused) break
                        delay(3000)
                    } while (isActive)
                }
                val all by remember(dao) { dao.allMediaCount() }.collectAsStateWithLifecycle(0L)
                val note=coverage?.let { "已检测 ${it.scanned} / ${it.total} 项 · 已排除 ${(all-it.total).coerceAtLeast(0)} 项" } ?: "读取进度中"
                Text(note,Modifier.padding(horizontal=16.dp),style=MaterialTheme.typography.titleMedium)
                Text(when {
                    analysis.paused -> "已暂停"
                    analysis.waitReason!=null -> "等待电量或温度条件满足"
                    analysis.requested -> when (analysis.activeTask) {
                        MlTaskType.FaceEmbeddings -> "正在提取人脸特征"
                        MlTaskType.PersonClustering -> "正在归类 · ${persons.size} 个候选分组"
                        else -> "正在检测人脸 · 建议接入充电器"
                    }
                    analysis.consentGranted -> "本机分析 · ${persons.size} 个候选分组"
                    else -> "尚未开启，开启后将分析照片及视频抽帧"
                },Modifier.padding(horizontal=16.dp))
                if(review) SuggestionDialog(persons,dao,loader,refiner,video,{ review=false }) { id ->
                    review=false; push();person=id; page=2
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick={ if(!analysis.consentGranted) vm.enablePeopleRecognition(); vm.analyzeAllPeople() }) { Text("扫描全部") }
                    TextButton(enabled=analysis.consentGranted,onClick={ if(analysis.paused) vm.resumePeopleRecognition() else vm.pausePeopleRecognition() }) { Text(if(analysis.paused) "继续" else "暂停") }
                    TextButton(enabled=!working && !analysis.requested && persons.isNotEmpty(),onClick={
                        working=true
                        update {
                            try {
                                val result=refiner.optimize()
                                Toast.makeText(context,"分开同框人脸 ${result.separated} 张，合并 ${result.joined} 组",Toast.LENGTH_LONG).show()
                            } finally { working=false }
                        }
                    }) { Text(if(working) "整理中" else "整理分组") }
                    TextButton(enabled=!working && !analysis.requested && persons.isNotEmpty(),onClick={ review=true }) { Text("合并建议") }
                }
                val pending by remember(video) { dao.pendingCount(video) }.collectAsStateWithLifecycle(0L)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick={ push();person="@pending"; page=2 }) { Text("待归类 · $pending") }
                    TextButton(enabled=pending>0 && !working,onClick={
                        working=true
                        update {
                            try {
                                val count=withContext(Dispatchers.IO) { RetrySchedule.run(context) }
                                Toast.makeText(context,if(count<0) "请授权相册并恢复人物分析" else "已重新归类 $count 张脸",Toast.LENGTH_SHORT).show()
                            } finally {working=false}
                        }
                    }) { Text("立即重试") }
                    TextButton(onClick={ configure=true }) { Text("定时归类") }
                }
                LazyVerticalGrid(GridCells.Adaptive(92.dp),state=peopleGrid,
                    verticalArrangement=Arrangement.spacedBy(14.dp),contentPadding=PaddingValues(10.dp)) {
                    items(persons,key={ it.clusterId }) { row ->
                        Column(Modifier.combinedClickable(onClick={push();person=row.clusterId},
                            onLongClick={edit=row}),horizontalAlignment=Alignment.CenterHorizontally) {
                            key(coverRevision) { Portrait(dao,row,loader,84) }
                            row.displayName?.let { Text(it,maxLines=1,style=MaterialTheme.typography.bodyMedium) }
                        }
                    }
                }
            } else key(video,page,folder,person,access,companions,only) {
                val baseFlow = remember(term) { dao.shots(video,page==3,folder?.volumeName,folder?.path,person,term.trim()) }
                val flow = remember(baseFlow,companions,only,person) {
                    val ids=listOfNotNull(person)+companions
                    if(ids.isEmpty() || person=="@pending" || (!only && ids.size==1)) baseFlow
                    else kotlinx.coroutines.flow.combine(baseFlow,dao.intersection(video,ids,ids.size,only)) { base,refs ->
                        val allowed=refs.mapTo(hashSetOf()) { MediaKey(it.volumeName,it.mediaStoreId) }
                        base.filter { it.keyId in allowed }
                    }.flowOn(Dispatchers.Default)
                }
                val raw by flow.collectAsStateWithLifecycle(emptyList())
                val shots=remember(raw,reverse){ if(reverse) raw.asReversed() else raw }
                val current=persons.find { it.clusterId==person }
                fun play(random:Boolean) {
                    if(shots.isNotEmpty()) session=Session(shots,0,PlayOptions(prefs.getInt("seconds",5).coerceAtLeast(1),
                        random,prefs.getBoolean("loop",true),prefs.getBoolean("mute",true)))
                }
                if(detail) {
                    var menu by remember {mutableStateOf(false)}
                    Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
                        TextButton(onClick={backToPeople()}) { Text("‹ 人物") }
                        Spacer(Modifier.weight(1f))
                        TextButton(enabled=shots.isNotEmpty(),onClick={play(prefs.getBoolean("shuffle",false))}) { Text("幻灯片") }
                        Box {
                            TextButton(onClick={menu=true}) { Text("更多") }
                            DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                                current?.let { row ->
                                    DropdownMenuItem(text={Text("更换精选头像")},onClick={coverChoice=row;menu=false})
                                    DropdownMenuItem(text={Text("命名与合并")},onClick={edit=row;menu=false})
                                }
                                DropdownMenuItem(text={Text("选文件夹")},onClick={push();page=1;menu=false})
                                DropdownMenuItem(text={Text("重置筛选")},onClick={companions=emptySet();only=false;term="";folder=null;menu=false})
                                DropdownMenuItem(text={Text("设置")},onClick={go(6);menu=false})
                            }
                        }
                    }
                    if(person=="@pending") {
                        Text("待归类",Modifier.padding(16.dp),style=MaterialTheme.typography.headlineSmall)
                    } else {
                        val co by remember(video,person) {dao.companions(video,person.orEmpty())}.collectAsStateWithLifecycle(emptyList())
                        val options=remember(shots,co,companions) {
                            val eligible=shots.mapTo(hashSetOf()){it.keyId}
                            co.filter { it.clusterId !in companions && MediaKey(it.volumeName,it.mediaStoreId) in eligible }
                                .groupingBy { it.clusterId }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
                        }
                        androidx.compose.foundation.lazy.LazyRow(Modifier.fillMaxWidth(),contentPadding=PaddingValues(horizontal=16.dp),
                            horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                            item { OutlinedButton(onClick={pick=true}) {Text("＋ 人物")} }
                            items(companions.toList()+options,key={it}) { id ->
                                persons.find { it.clusterId==id }?.let { row ->
                                    val selected=id in companions
                                    OutlinedButton(onClick={companions=if(selected) companions-id else companions+id;only=false},
                                        contentPadding=PaddingValues(horizontal=8.dp,vertical=4.dp)) {
                                        Portrait(dao,row,loader,32)
                                        Text(if(selected) "  ×" else "  ＋")
                                    }
                                }
                            }
                            item { FilterChip(selected=only,onClick={only=!only},label={Text(if(companions.isEmpty()) "仅本人" else "仅所选")}) }
                        }
                        Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                            current?.let { row ->
                                Row(Modifier.weight(1f).clickable {edit=row},verticalAlignment=Alignment.CenterVertically) {
                                    key(coverRevision) {Portrait(dao,row,loader,64)}
                                    row.displayName?.let {Text(it,Modifier.padding(start=10.dp),maxLines=1,style=MaterialTheme.typography.titleLarge)}
                                }
                            }
                            FilledTonalButton(enabled=shots.isNotEmpty(),onClick={play(true)}) { Text("随机幻灯片") }
                        }
                        folder?.let { TextButton(onClick={folder=null}) { Text(it.path+" ×") } }
                    }
                    if(shots.isEmpty()) Text("暂无匹配的媒体",Modifier.padding(16.dp))
                } else {
                var menu by remember {mutableStateOf(false)}
                Header {
                    if(page!=7) IconButton(onClick={go(7)}) {Icon(painterResource(R.drawable.m_search),"搜索")}
                    Box {
                        IconButton(onClick={menu=true}) {Icon(painterResource(R.drawable.m_more),"更多")}
                        DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                            @Composable fun Entry(label:String,action:()->Unit) {
                                DropdownMenuItem(text={Text(label)},onClick={menu=false;action()})
                            }
                            Entry(if(reverse) "排序 · 最早优先" else "排序 · 最新优先",::sort)
                            Entry(if(grouped) "取消日期分组" else "按日期分组",::group)
                            Entry("列数 · ${displayColumns()}",::cycle)
                            Entry("筛选人物"){pick=true}
                            Entry("选择相册"){go(1)}
                            HorizontalDivider()
                            Entry("幻灯片"){play(prefs.getBoolean("shuffle",false))}
                            Entry("随机幻灯片"){play(true)}
                            Entry(if(video) "全局隐藏视频" else "全局显示视频",::toggleVideo)
                            Entry("设置"){go(6)}
                        }
                    }
                }
                if(page==7) OutlinedTextField(term,{term=it},Modifier.fillMaxWidth().padding(12.dp),singleLine=true,
                    placeholder={Text("文件名、路径或人名")},shape=RoundedCornerShape(24.dp))
                if(person!=null) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
                    TextButton(onClick={pick=true}){Text("＋ 人物")}
                    if(person!="@pending") {
                        val ids=if(page==2) companions else listOfNotNull(person).toSet()+companions
                        ids.forEach { id ->
                            persons.find { it.clusterId==id }?.let { row ->
                                Row(Modifier.clickable {
                                    if(person==id) {person=companions.firstOrNull();companions=companions.filterNot { it==person }.toSet()}
                                    else companions=companions-id
                                },verticalAlignment=Alignment.CenterVertically) {
                                    Portrait(dao,row,loader,32)
                                    Text(row.label()+" ×  ")
                                }
                            }
                        }
                    }
                    TextButton(onClick={ companions=emptySet();only=false;person=null }) { Text("重置") }
                }
                }
                if(pick) {
                    var chosen by remember { mutableStateOf(listOfNotNull(person).toSet()+companions) }
                    var search by remember { mutableStateOf("") }
                    AlertDialog(onDismissRequest={pick=false},title={Text("同时包含所选人物")},text={
                        Column {
                            OutlinedTextField(search,{search=it},label={Text("搜索姓名")},singleLine=true)
                            LazyColumn(Modifier.heightIn(max=340.dp)) {
                                items(persons.filter { it.label().contains(search,true) },key={it.clusterId}) { row ->
                                    val id=row.clusterId
                                    val locked=page==2 && id==person
                                    Row(verticalAlignment=Alignment.CenterVertically) {
                                        Checkbox(id in chosen,null,enabled=!locked)
                                        PersonChoice(dao,row) {
                                            if(!locked) chosen=if(id in chosen) chosen-id else chosen+id
                                        }
                                    }
                                }
                            }
                        }
                    },confirmButton={TextButton(onClick={
                        val root=if(page==2) person else chosen.firstOrNull()
                        person=root; companions=chosen.filterNot {it==root}.toSet();pick=false
                    }){Text("应用")}},dismissButton={TextButton(onClick={pick=false}){Text("取消")}})
                }

                val waterfall=folder!=null && !detail
                val dates=remember(shots,grouped,detail) {
                    val zone=ZoneId.systemDefault()
                    if(!grouped || detail) mapOf(null to shots)
                    else shots.groupBy { Instant.ofEpochMilli(it.timelineSortMillis).atZone(zone).toLocalDate() }
                }
                val grid=if(page==0 && folder==null && person==null) timeline else rememberLazyStaggeredGridState()
                val count=displayColumns()
                LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(count),state=grid,
                    horizontalArrangement=Arrangement.spacedBy(if(waterfall) 5.dp else 2.dp),
                    verticalItemSpacing=if(waterfall) 5.dp else 2.dp,contentPadding=PaddingValues(if(waterfall) 5.dp else 0.dp)) {
                    dates.forEach { (date,group) ->
                        if(date!=null) item(span=StaggeredGridItemSpan.FullLine) {
                            Text(date.toString(),Modifier.padding(12.dp),style=MaterialTheme.typography.titleSmall)
                        }
                        items(group,key={it.keyId.toString()}) { s ->
                            val ratio=if(waterfall && s.height>0 && s.width>0) (s.width.toFloat()/s.height).coerceIn(.55f,2f) else 1f
                            Box(Modifier.aspectRatio(ratio).clip(RoundedCornerShape(if(waterfall) 8.dp else 0.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant).combinedClickable(
                                onLongClick=if(!detail || current==null) null else ({
                                    update {
                                        val faces=dao.faces(s.volumeName,s.mediaStoreId).first().filter { it.clusterId==current.clusterId }
                                        if(faces.isNotEmpty()) removeFaces=s to faces
                                    }
                                }),onClick={
                                    val index=shots.indexOf(s)
                                    if(index>=0) session=Session(shots,index,null)
                                })) {
                                val bmp by produceState<android.graphics.Bitmap?>(null,loader,s) {
                                    value=try { loader?.load(ThumbnailRequest(s.keyId,s.generationModified,360,360)) }
                                    catch(e: CancellationException) { throw e } catch(_:Exception) { null }
                                }
                                bmp?.let { Image(it.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop) }
                                if(s.mediaType==3 || s.starred) Surface(color=MaterialTheme.colorScheme.surface.copy(alpha=.85f)) {
                                    Text((if(s.mediaType==3) " ▶ " else "")+(if(s.starred) " ★ " else ""))
                                }
                            }
                        }
                    }
                }

            }
        }
        if(dock) GalleryDock(page){id->
            if(id==7) go(id) else {history=emptyList();reset();page=id}
        }
        }
                session?.let { active ->
                    ManetViewer(active.shots,active.start,active.options,db,persons, { session=null },
                        { s -> update { dao.star(ManetStar(s.volumeName,s.mediaStoreId,!s.starred)) } },
                        { face,s,target -> update {
                            val id=FaceIdentityKey(s.volumeName,s.mediaStoreId,face.faceOrdinal)
                            val correction=PersonCorrectionRepository(db)
                            when {
                                target=="@reject" -> {
                                    correction.reject(id,face.clusterId)
                                    Toast.makeText(context,"已移到待归类",Toast.LENGTH_SHORT).show()
                                }
                                target==null -> repository.split(face.clusterId,listOf(id))
                                face.clusterId=="@pending" && target.startsWith("@name:") -> correction.namePending(id,target.removePrefix("@name:"))
                                face.clusterId=="@pending" -> correction.assignPending(id,target)
                                else -> correction.reassign(id,face.clusterId,target)
                            }
                        } })
                }
        }
        }
    }
}

internal val CoverFace.token get()="${face.volumeName}:${face.mediaStoreId}:$generationModified:${face.faceOrdinal}"
internal val LocalShowVideo=compositionLocalOf { true }

@Composable
internal fun Portrait(dao: ManetDao,row: PersonRow,loader: ThumbnailLoader?=null,size:Int=52) {
    val video=LocalShowVideo.current
    val ctx=LocalContext.current
    val covers by remember(row.clusterId,video) {dao.covers(row.clusterId,video)}.collectAsStateWithLifecycle(emptyList())
    val selected=ctx.getSharedPreferences("manet",0).getString("cover-"+row.clusterId,null)
    FaceTile(covers.find { it.token==selected } ?: covers.firstOrNull(),size)
}

@Composable
internal fun FaceTile(cover:CoverFace?,size:Int=52) {
    val resolver=LocalContext.current.contentResolver
    val bitmap by produceState<android.graphics.Bitmap?>(null,cover) {
        value=null
        val face=cover?.face ?: return@produceState
        value=try {
            withContext(Dispatchers.IO) {
                val image=if(cover.mediaType==3) {
                    portraitFrameFor(resolver,cover) ?: return@withContext null
                } else resolver.loadThumbnail(android.content.ContentUris.withAppendedId(
                    android.provider.MediaStore.Images.Media.getContentUri(face.volumeName),face.mediaStoreId),
                    android.util.Size(640,640),null)
                try {
                    val left=(face.cropLeftPermille*image.width/1000).coerceIn(0,image.width-1)
                    val top=(face.cropTopPermille*image.height/1000).coerceIn(0,image.height-1)
                    val right=(face.cropRightPermille*image.width/1000).coerceIn(left+1,image.width)
                    val bottom=(face.cropBottomPermille*image.height/1000).coerceIn(top+1,image.height)
                    val tile=android.graphics.Bitmap.createBitmap(image,left,top,right-left,bottom-top)
                    if(tile===image) image.copy(android.graphics.Bitmap.Config.ARGB_8888,false) else tile
                } finally { image.recycle() }
            }
        } catch(e: CancellationException) { throw e } catch(_:Exception) { null }
    }
    Surface(shape=androidx.compose.foundation.shape.CircleShape,color=MaterialTheme.colorScheme.surfaceVariant,
        modifier=Modifier.size(size.dp)) {
        bitmap?.let { Image(it.asImageBitmap(),"人物头像",Modifier.fillMaxSize(),contentScale=ContentScale.Crop) }
    }
}

private fun portraitFrameFor(resolver:android.content.ContentResolver,cover:CoverFace) =
    resolver.portraitFrame(cover.face.volumeName,cover.face.mediaStoreId,cover.durationMillis,cover.face.faceOrdinal)

@Composable
internal fun PersonChoice(dao:ManetDao,row:PersonRow,onClick:()->Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick=onClick).padding(6.dp),verticalAlignment=Alignment.CenterVertically) {
        Portrait(dao,row)
        row.displayName?.let { Text(it,Modifier.padding(start=10.dp)) }
    }
}

@Composable
private fun SuggestionDialog(persons:List<PersonRow>,dao:ManetDao,loader:ThumbnailLoader?,
    refiner:PeopleRefiner,video:Boolean,close:()->Unit,open:(String)->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val prefs=remember { context.getSharedPreferences("manet-suggestions",0) }
    val byId=remember(persons) { persons.associateBy { it.clusterId } }
    var revision by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<PersonSuggestion?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    fun token(p:PersonSuggestion)=p.first+"|"+p.second
    val pairs by produceState<List<PersonSuggestion>?>(null,video,revision,persons) {
        value=null
        try {
            value=refiner.suggestions(video).filter { !prefs.getBoolean(token(it),false) &&
                it.first in byId && it.second in byId }
        } catch(e:CancellationException){ throw e } catch(_:Exception){ error=true }
    }
    AlertDialog(onDismissRequest=close,title={ Text("合并建议") },text={
        Column {
            Text("点头像查看相册。请确认两边是同一人再合并。",style=MaterialTheme.typography.bodySmall)
            val rows=pairs
            when {
                error -> Text("读取失败，请重新打开")
                rows==null -> Text("正在本机比对…")
                rows.isEmpty() -> Text("暂无待确认的相似人物")
                else -> LazyColumn(Modifier.heightIn(max=440.dp)) {
                    items(rows,key={ token(it) }) { pair ->
                        Row(Modifier.fillMaxWidth().padding(top=12.dp)) {
                            for(id in listOf(pair.first,pair.second)) {
                                val row=byId[id] ?: continue
                                Column(Modifier.weight(1f).clickable { open(id) },horizontalAlignment=Alignment.CenterHorizontally) {
                                    Portrait(dao,row,loader)
                                    row.displayName?.let { Text(it,style=MaterialTheme.typography.bodySmall) }
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                            TextButton(enabled=!busy,onClick={
                                busy=true
                                scope.launch {
                                    try { refiner.different(pair) }
                                    catch(e:CancellationException){throw e}
                                    catch(_:Exception){error=true}
                                    finally {busy=false;revision++}
                                }
                            }) { Text("不同的人") }
                            TextButton(enabled=!busy,onClick={ pending=pair }) { Text("同一个人") }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    },confirmButton={ TextButton(onClick=close) { Text("关闭") } })
    pending?.let { pair ->
        AlertDialog(onDismissRequest={pending=null},title={ Text("确认是同一人？") },
            text={ Text("合并后保留左侧分组，并将归属保存为人工纠正。") },
            dismissButton={ TextButton(onClick={pending=null}) { Text("取消") } },
            confirmButton={ TextButton(onClick={
                pending=null; busy=true
                scope.launch {
                    try { refiner.confirm(pair,video) }
                    catch(e:CancellationException){ throw e }
                    catch(_:Exception){Toast.makeText(context,"分组已变化或合并失败，请重新核对",Toast.LENGTH_SHORT).show()}
                    finally { busy=false;revision++ }
                }
            }) { Text("确认合并") } })
    }
}
