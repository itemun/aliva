package dev.aliva.app

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.*

fun Document.ocrBusy()=ocrState=="queued" || ocrState=="running"

object RecognitionWork {
    suspend fun enqueue(c:Context,d:Document){
        check(Recognition(c).configured){"Сначала подключите распознавание в настройках. Документ сохранён."}
        val request=OneTimeWorkRequestBuilder<RecognitionWorker>()
            .setInputData(workDataOf("document" to d.id,"revision" to d.revision))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        val job=request.id.toString()
        c.app().store.beginOcr(d.id,job)
        try{withContext(Dispatchers.IO){WorkManager.getInstance(c).enqueueUniqueWork("ocr-${d.id}",ExistingWorkPolicy.REPLACE,request).result.get()}}
        catch(e:Exception){c.app().store.setOcrState(d.id,job,"failed","Не удалось поставить документ в очередь. Повторите попытку.");throw e}
    }
    suspend fun cancel(c:Context,d:Document){
        withContext(Dispatchers.IO){WorkManager.getInstance(c).cancelUniqueWork("ocr-${d.id}").result.get()}
        d.ocrJobId?.let{c.app().store.setOcrState(d.id,it,"failed","Распознавание остановлено. Оригиналы сохранены.")}
    }
    suspend fun recover(c:Context){
        // Handle a process exit between writing the local state and enqueueing work.
        for(d in c.app().store.state.value.documents.filter{it.ocrBusy()}){
            val id=d.ocrJobId ?: continue
            val work=withContext(Dispatchers.IO){runCatching{WorkManager.getInstance(c).getWorkInfoById(java.util.UUID.fromString(id)).get()}.getOrNull()}
            if(work==null || work.state.isFinished)c.app().store.setOcrState(d.id,id,"failed","Распознавание прервано. Оригиналы сохранены; можно повторить.")
        }
    }
}
class RecognitionWorker(c:Context,p:WorkerParameters):CoroutineWorker(c,p){
    override suspend fun doWork():Result {
        val c=applicationContext;val store=c.app().store
        store.load()
        val documentId=inputData.getString("document") ?: return Result.failure()
        val d=store.state.value.documents.firstOrNull{it.id==documentId} ?: return Result.success()
        val job=id.toString()
        if(d.ocrJobId!=job)return Result.success()
        if(runAttemptCount>0){store.setOcrState(d.id,job,"failed","Распознавание было прервано. Повторите его, когда будет удобно.");return Result.failure()}
        return try{
            check(d.revision==inputData.getInt("revision",-1)){"Страницы изменились. Запустите распознавание ещё раз."}
            store.setOcrState(d.id,job,"running")
            val result=Recognition(c).recognize(d)
            store.saveExtraction(d.id,result,d.revision,job)
            Result.success()
        }catch(e:CancellationException){
            withContext(NonCancellable){store.setOcrState(d.id,job,"failed","Распознавание прервано. Оригиналы сохранены; можно повторить.")};throw e
        }catch(e:Exception){store.setOcrState(d.id,job,"failed",e.message ?: "Не удалось распознать документ. Можно повторить.");Result.failure()}
    }
}
