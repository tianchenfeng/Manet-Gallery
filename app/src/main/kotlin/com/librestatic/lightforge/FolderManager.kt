package com.librestatic.lightforge

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.librestatic.lightforge.core.database.*
import kotlinx.coroutines.*

@Composable
internal fun FolderManager(dao:ManetDao,backup:FolderBackup,onChanged:()->Unit) {
    val rows by remember(dao) { dao.directories(true,true) }.collectAsStateWithLifecycle(emptyList())
    val white by remember(dao) { dao.whiteMode() }.collectAsStateWithLifecycle(false)
    val scope=rememberCoroutineScope()
    var selected by remember { mutableStateOf(emptySet<ManetBlock>()) }
    var filter by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var proposal by remember { mutableStateOf<FolderRules?>(null) }
    var importing by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(selected.isNotEmpty() || query.isNotEmpty()) {
        if(selected.isNotEmpty()) selected=emptySet() else query=""
    }
    val visible=remember(rows,filter,query,white) {
        rows.filter {
            (filter==0 || (filter==1 && it.blocked!=white) || (filter==2 && it.blocked)) &&
                (it.volumeName+"/"+it.path).contains(query.trim(),ignoreCase=true)
        }
    }
    fun runAction(block:suspend ()->Unit) {
        if(busy) return
        busy=true
        scope.launch {
            try { block() }
            catch(e:CancellationException){ throw e }
            catch(_:Exception){status="操作失败，请检查文件、格式或授权"}
            finally {busy=false}
        }
    }
    suspend fun applyRules(rules:FolderRules) {
        status=backup.save(rules,onChanged)
        selected=emptySet()
        filter=0
        query=""
    }
    var existing by remember { mutableStateOf<Pair<android.net.Uri,FolderRules>?>(null) }
    val treePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if(tree!=null) runAction {
            val saved=backup.preview(tree)
            if(saved!=null) existing=tree to saved
            else status=backup.bindTree(tree,null,false,onChanged)
        }
    }
    existing?.let { (tree,saved) ->
        fun attach(restore:Boolean) {
            existing=null
            runAction {
                status=backup.bindTree(tree,saved,restore,onChanged)
                selected=emptySet(); filter=0; query=""
            }
        }
        AlertDialog(onDismissRequest={existing=null},title={Text("发现已有名单备份")},
            text={Text("Manet-folders.json · "+(if(saved.whitelist) "白名单模式" else "黑名单模式")+
                "\n黑名单 "+saved.black.size+" 个目录，白名单 "+saved.white.size+" 个目录。恢复会替换当前名单，覆盖会替换原文件。后续更改将自动同步。")},
            confirmButton={TextButton(onClick={attach(true)}){Text("恢复并关联")}},
            dismissButton={Row {
                TextButton(onClick={existing=null}){Text("取消")}
                TextButton(onClick={attach(false)}){Text("用当前名单覆盖")}
            }})
    }
    val open=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if(file!=null) runAction { val parsed=backup.read(file); importing=true;proposal=parsed }
    }
    LaunchedEffect(backup) { status=backup.sync() }
    proposal?.let { next ->
        val active=if(next.whitelist) next.white else next.black
        val count=rows.sumOf { row ->
            if((ManetBlock(row.volumeName,row.path) in active)==next.whitelist) row.total else 0L
        }
        AlertDialog(onDismissRequest={proposal=null},title={Text(if(importing) "导入并替换两份名单？" else "切换名单模式？")},
            text={Text(buildString {
                append(if(next.whitelist) "白名单模式，仅允许选中的目录。" else "黑名单模式，排除选中的目录。")
                append("\n黑名单 ${next.black.size} 个目录，白名单 ${next.white.size} 个目录。")
                append("\n预计参与分析 $count 项。")
                if(next.whitelist && next.white.isEmpty()) append("\n白名单为空，所有目录都会被屏蔽。")
                if(!importing && selected.isNotEmpty()) append("\n勾选的目录将加入新模式的名单。")
                if(importing && backup.linked) append("\n已关联的 JSON 文件也会更新。")
            })},
            confirmButton={TextButton(onClick={ proposal=null;runAction {applyRules(next)} }){Text("确认应用")}},
            dismissButton={TextButton(onClick={proposal=null}){Text("取消")}})
    }
    Column(Modifier.fillMaxWidth().padding(horizontal=14.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            for(mode in listOf(false,true)) {
                FilterChip(selected=white==mode,enabled=!busy,onClick={
                    if(white!=mode) runAction {
                        val next=dao.readRules().copy(whitelist=mode)
                        importing=false
                        proposal=next.modify(selected,true)
                    }
                },label={Text(if(mode) "白名单" else "黑名单")})
                Spacer(Modifier.width(8.dp))
            }
            Spacer(Modifier.weight(1f))
            Box {
                TextButton(enabled=!busy,onClick={menu=true}) {Text("JSON 备份")}
                DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                    DropdownMenuItem(text={Text("固定备份文件夹")},onClick={menu=false;treePicker.launch(null)})
                    DropdownMenuItem(text={Text("导入 JSON")},onClick={menu=false;open.launch(arrayOf("application/json","text/plain","application/octet-stream"))})
                    DropdownMenuItem(text={Text("立即同步")},onClick={menu=false;runAction {status=backup.sync(true)}})
                    if(backup.linked) DropdownMenuItem(text={Text("停止外部同步")},onClick={menu=false;runAction {status=backup.unbind()}})
                }
            }
        }
        Text(if(white) "仅白名单内的目录可见并参与分析，新目录默认屏蔽。" else "黑名单内的目录不显示、不分析，新目录默认允许。",
            style=MaterialTheme.typography.bodySmall)
        Text("参与分析 ${rows.filterNot { it.blocked }.sumOf { it.total }} 项 · 已排除 ${rows.filter { it.blocked }.sumOf { it.total }} 项",
            style=MaterialTheme.typography.titleSmall)
        Text(if(busy) "正在更新…" else status,style=MaterialTheme.typography.bodySmall)
        if(!backup.linked) Text("选择固定文件夹后自动更新 Manet-folders.json，建议使用 Documents/Manet。",style=MaterialTheme.typography.bodySmall)
        OutlinedTextField(query,{query=it;selected=emptySet()},Modifier.fillMaxWidth(),singleLine=true,
            placeholder={Text("搜索目录路径，子目录分别设置")})
        Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
            listOf("全部","名单内","已屏蔽").forEachIndexed { i,name ->
                FilterChip(selected=i==filter,onClick={filter=i;selected=emptySet()},label={Text(name)})
                Spacer(Modifier.width(6.dp))
            }
            TextButton(onClick={ selected=if(selected.isEmpty()) visible.map { ManetBlock(it.volumeName,it.path) }.toSet() else emptySet() }) {
                Text(if(selected.isEmpty()) "全选" else "清空")
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
            Text("已选 ${selected.size}")
            for(add in listOf(true,false)) TextButton(enabled=selected.isNotEmpty()&&!busy,onClick={
                val batch=selected
                runAction { applyRules(dao.readRules().modify(batch,add)) }
            }) { Text((if(add) "加入" else "移出")+(if(white) "白名单" else "黑名单")) }
        }
    }
    LazyColumn(Modifier.fillMaxWidth()) {
        items(visible,key={it.volumeName+"/"+it.path}) { row ->
            val id=ManetBlock(row.volumeName,row.path)
            ListItem(headlineContent={Text(row.path.trimEnd('/').substringAfterLast('/').ifEmpty { "根目录" })},
                supportingContent={Text(row.volumeName+"/"+row.path)},
                leadingContent={Checkbox(id in selected,null)},
                trailingContent={Text((if(row.blocked) "已屏蔽" else "允许")+" · "+row.total)},
                modifier=Modifier.clickable(enabled=!busy) {selected=if(id in selected) selected-id else selected+id})
        }
    }
}
