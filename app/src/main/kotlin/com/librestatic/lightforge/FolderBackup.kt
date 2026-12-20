package com.librestatic.lightforge

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.util.AtomicFile
import com.librestatic.lightforge.core.database.FolderRules
import com.librestatic.lightforge.core.database.ManetBlock
import com.librestatic.lightforge.core.database.ManetDao
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal object FolderJson {
    const val maxBytes = 4 * 1024 * 1024
    fun encode(rules: FolderRules): ByteArray {
        fun entries(rows: Set<ManetBlock>) = JSONArray().apply {
            for (row in rows.sortedWith(compareBy({ it.volumeName }, { it.path }))) {
                put(JSONObject().put("volume",row.volumeName).put("path",row.path))
            }
        }
        return JSONObject().put("format","manet-folders").put("version",1)
            .put("mode",if(rules.whitelist) "whitelist" else "blacklist")
            .put("blacklist",entries(rules.black)).put("whitelist",entries(rules.white))
            .toString(2).toByteArray()
    }

    fun decode(bytes: ByteArray): FolderRules {
        require(bytes.size in 1..maxBytes)
        val parser=org.json.JSONTokener(bytes.decodeToString(throwOnInvalidSequence=true).removePrefix("\uFEFF"))
        val root=parser.nextValue() as JSONObject
        require(parser.nextClean().code==0 && root.get("format")=="manet-folders" && root.get("version")==1)
        val mode=root.get("mode")
        require(mode=="blacklist" || mode=="whitelist")
        fun entries(name:String):Set<ManetBlock> {
            val list=root.getJSONArray(name)
            return buildSet {
                for(i in 0 until list.length()) {
                    val row=list.getJSONObject(i)
                    val volume=row.get("volume") as String
                    val path=row.get("path") as String
                    require(volume.isNotBlank() && '/' !in volume && '\u0000' !in volume)
                    require(!path.startsWith('/') && '\u0000' !in path && path.split('/').none { it=="." || it==".." })
                    add(ManetBlock(volume,path))
                }
            }
        }
        return FolderRules(mode=="whitelist",entries("blacklist"),entries("whitelist"))
    }
}

internal class FolderBackup(context:Context, private val dao:ManetDao) {
    private val app=context.applicationContext
    private val prefs=app.getSharedPreferences("manet-folders",0)
    private val local=AtomicFile(File(app.filesDir,"manet-folders.json"))
    val linked get()=prefs.contains("uri")
    private val uri get()=prefs.getString("uri",null)?.let(Uri::parse)

    suspend fun read(file:Uri)=withContext(Dispatchers.IO) {
        val bytes=requireNotNull(app.contentResolver.openInputStream(file)).use { input ->
            val out=java.io.ByteArrayOutputStream()
            val buffer=ByteArray(8192)
            while(true) {
                val count=input.read(buffer)
                if(count<0) break
                require(out.size()+count<=FolderJson.maxBytes)
                out.write(buffer,0,count)
            }
            out.toByteArray()
        }
        FolderJson.decode(bytes)
    }

    private val flags=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val name="Manet-folders.json"
    private fun find(tree:Uri):Uri? {
        val children=Docs.buildChildDocumentsUriUsingTree(tree,Docs.getTreeDocumentId(tree))
        val fields=arrayOf(Docs.Document.COLUMN_DOCUMENT_ID,Docs.Document.COLUMN_DISPLAY_NAME)
        requireNotNull(app.contentResolver.query(children,fields,null,null,null)).use { cursor ->
            while(cursor.moveToNext()) if(name.equals(cursor.getString(1),true))
                return Docs.buildDocumentUriUsingTree(tree,cursor.getString(0))
        }
        return null
    }

    suspend fun preview(tree:Uri)=withContext(Dispatchers.IO) { find(tree)?.let { read(it) } }

    suspend fun bindTree(tree:Uri,expected:FolderRules?,restore:Boolean,onChanged:()->Unit)=
        withContext(NonCancellable+Dispatchers.IO) {
            lock.withLock {
                require(preview(tree)==expected)
                app.contentResolver.takePersistableUriPermission(tree,flags)
                val previous=uri
                if(restore) dao.writeRules(requireNotNull(expected))
                prefs.edit().putString("uri",tree.toString()).putBoolean("dirty",true).commit()
                if(restore) withContext(Dispatchers.Main.immediate) { onChanged() }
                if(previous!=null && previous!=tree) release(previous)
                persist(dao.readRules())
            }
        }

    private fun write(tree:Uri,bytes:ByteArray) {
        val resolver=app.contentResolver
        val folder=Docs.buildDocumentUriUsingTree(tree,Docs.getTreeDocumentId(tree))
        val file=find(tree) ?: requireNotNull(Docs.createDocument(resolver,folder,"application/json",name))
        require(find(tree)==file)
        requireNotNull(resolver.openOutputStream(file,"wt")).use { it.write(bytes) }
        requireNotNull(resolver.openInputStream(file)).use { input ->
            val buffer=ByteArray(bytes.size)
            java.io.DataInputStream(input).readFully(buffer)
            require(buffer.contentEquals(bytes) && input.read()==-1)
        }
    }

    private fun release(file:Uri) {
        try { app.contentResolver.releasePersistableUriPermission(file,if(Docs.isTreeUri(file)) flags else Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        catch(_:SecurityException) { }
    }

    suspend fun unbind()=withContext(Dispatchers.IO) {
        lock.withLock {
            uri?.let(::release)
            prefs.edit().remove("uri").commit()
            persist(dao.readRules())
        }
    }

    // Keep Room authoritative. A failed external write must never undo a privacy change.
    suspend fun save(rules:FolderRules,onChanged:()->Unit)=withContext(NonCancellable+Dispatchers.IO) {
        lock.withLock {
            prefs.edit().putBoolean("dirty",true).commit()
            dao.writeRules(rules)
            withContext(Dispatchers.Main.immediate) { onChanged() }
            persist(rules)
        }
    }

    suspend fun sync(force:Boolean=false)=withContext(Dispatchers.IO) {
        lock.withLock {
            if(force || !local.baseFile.exists() || prefs.getBoolean("dirty",false)) persist(dao.readRules())
            else status()
        }
    }

    private fun status()=uri?.let {
        if(Docs.isTreeUri(it)) "已同步 · "+Docs.getTreeDocumentId(it).substringAfter(':').trimEnd('/')+"/"+name
        else "JSON 已同步 · 本机和所选文件"
    } ?: "JSON 已保存 · 应用内"
    private fun persist(rules:FolderRules):String {
        prefs.edit().putBoolean("dirty",true).commit()
        val bytes=FolderJson.encode(rules)
        try {
            val output=local.startWrite()
            try {
                output.write(bytes)
                local.finishWrite(output)
            } catch(e:Exception) {
                local.failWrite(output)
                throw e
            }
        } catch(_:Exception) { return "名单已生效，应用内备份失败，请重试" }
        try {
            uri?.let { file ->
                if(Docs.isTreeUri(file)) write(file,bytes) else requireNotNull(app.contentResolver.openOutputStream(file,"wt")).use { it.write(bytes) }
            }
        } catch(_:Exception) { return "名单已生效，外部同步失败，请重试或重新选目录" }
        prefs.edit().putBoolean("dirty",false).apply()
        return status()
    }
    private companion object { val lock=Mutex() }
}
