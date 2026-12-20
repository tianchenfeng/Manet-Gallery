package com.librestatic.lightforge

import android.content.Context
import androidx.work.*
import com.librestatic.lightforge.core.database.GalleryDatabaseFactory
import com.librestatic.lightforge.core.ml.*
import java.time.*
import java.util.concurrent.TimeUnit

internal object RetrySchedule {
    val choices=listOf("关闭","仅一次","每天","每周","每月")
    fun next(mode:Int,anchor:LocalDateTime,now:ZonedDateTime=ZonedDateTime.now()):Long? {
        if(mode==0) return null
        var date=anchor.atZone(now.zone)
        if(mode==1 && !date.isAfter(now)) return null
        var step=0L
        while(!date.isAfter(now)) {
            step++
            date=when(mode){
                2 -> anchor.plusDays(step)
                3 -> anchor.plusWeeks(step)
                4 -> anchor.plusMonths(step)
                else -> return null
            }.atZone(now.zone)
        }
        return date.toInstant().toEpochMilli()
    }

    private const val work="manet-pending-faces"
    fun save(context:Context,mode:Int,anchor:LocalDateTime) {
        val prefs=context.getSharedPreferences("manet",0)
        val token=java.util.UUID.randomUUID().toString()
        prefs.edit().putString("retryToken",token).putString("anchor",anchor.toString()).putInt("frequency",mode).apply()
        WorkManager.getInstance(context).cancelAllWorkByTag(work)
        next(mode,anchor)?.let { enqueue(context,token,it) }
    }

    fun enqueue(context:Context,token:String,at:Long) {
        val request=OneTimeWorkRequestBuilder<PendingFacesWorker>()
            .setInputData(workDataOf("token" to token))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .setInitialDelay((at-System.currentTimeMillis()).coerceAtLeast(0),TimeUnit.MILLISECONDS)
            .addTag(work).build()
        WorkManager.getInstance(context).enqueueUniqueWork("$work-$token-$at",ExistingWorkPolicy.KEEP,request)
    }

    suspend fun run(context:Context):Int {
        val state=MlStateStore(context)
        fun allowed():Boolean {
            val permission=if(android.os.Build.VERSION.SDK_INT>=33) "android.permission.READ_MEDIA_IMAGES" else "android.permission.READ_EXTERNAL_STORAGE"
            return context.checkSelfPermission(permission)==android.content.pm.PackageManager.PERMISSION_GRANTED &&
                listOf(MlTaskType.FaceDetection,MlTaskType.FaceEmbeddings,MlTaskType.PersonClustering).all {
                    state.isConsentEnabled(it) && !state.isPaused(it)
                }
        }
        if(!allowed()) return -1
        val db=GalleryDatabaseFactory.open(context)
        return PersonClusteringMlEngine(db,::allowed).retryPending()
    }
}

class PendingFacesWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result {
        val token=inputData.getString("token") ?: return Result.failure()
        val prefs=applicationContext.getSharedPreferences("manet",0)
        if(prefs.getString("retryToken",null)!=token) return Result.success()
        val count=try { RetrySchedule.run(applicationContext) }
            catch(e:kotlinx.coroutines.CancellationException){ throw e }
            catch(_:Exception){ return Result.retry() }
        if(prefs.getString("retryToken",null)!=token) return Result.success()
        if(count<0) return Result.retry()
        val mode=prefs.getInt("frequency",0)
        val anchor=LocalDateTime.parse(prefs.getString("anchor",null) ?: return Result.failure())
        val next=RetrySchedule.next(mode,anchor)
        if(mode>1 && next!=null) RetrySchedule.enqueue(applicationContext,token,next)
        else prefs.edit().putInt("frequency",0).apply()
        prefs.edit().putLong("lastRetry",System.currentTimeMillis()).putInt("lastCount",count).apply()
        return Result.success()
    }
}
