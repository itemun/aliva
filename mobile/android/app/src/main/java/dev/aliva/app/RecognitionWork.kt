package dev.aliva.app

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

fun Document.ocrBusy()=ocrState=="queued" || ocrState=="running"

object RecognitionWork {
    private val scheduling=Mutex()
    suspend fun enqueue(c:Context,d:Document)=withContext(Dispatchers.IO){
        scheduling.withLock {
            check(Recognition(c).configured){"Сначала подключите распознавание в настройках. Документ сохранён."}
            val store=c.app().store
            val current=store.state.value.documents.first{it.id==d.id}
            if(current.ocrBusy())return@withLock
            // The final WorkRequest stays BLOCKED until all predecessors have completed.
            // Its UUID identifies the entire run, including across process restarts.
            val job=UUID.randomUUID()
            store.beginOcr(d.id,job.toString(),d.revision)
            try{
                val progress=store.state.value.documents.first{it.id==d.id}.ocr!!
                val first=progress.done.size.coerceAtMost(progress.total-1)
                val requests=(first until progress.total).map{index->
                    OneTimeWorkRequestBuilder<RecognitionWorker>()
                        .apply{if(index==progress.total-1)setId(job)}
                        .setInputData(workDataOf("document" to d.id,"revision" to d.revision,
                            "job" to job.toString(),"index" to index))
                        .setBackoffCriteria(BackoffPolicy.LINEAR,15,TimeUnit.SECONDS)
                        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                        .build()
                }
                var chain=WorkManager.getInstance(c).beginUniqueWork("ocr-${d.id}",ExistingWorkPolicy.REPLACE,requests.first())
                for(request in requests.drop(1))chain=chain.then(request)
                chain.enqueue().result.get()
            }catch(e:Exception){
                store.setOcrState(d.id,job.toString(),"failed","Не удалось поставить документ в очередь. Повторите попытку.")
                throw e
            }
        }
    }

    suspend fun cancel(c:Context,d:Document)=withContext(Dispatchers.IO){
        scheduling.withLock{
            val store=c.app().store
            val job=d.ocrJobId ?: return@withLock
            if(store.state.value.documents.none{it.id==d.id && it.ocrJobId==job})return@withLock
            store.setOcrState(d.id,job,"failed","Распознавание остановлено. Оригиналы сохранены.")
            WorkManager.getInstance(c).cancelUniqueWork("ocr-${d.id}").result.get()
            Unit
        }
    }

    suspend fun recover(c:Context)=withContext(Dispatchers.IO){
        scheduling.withLock{
            val store=c.app().store
            for(d in store.state.value.documents.filter{it.ocrBusy()}){
                val id=d.ocrJobId ?: continue
                val work=WorkManager.getInstance(c).getWorkInfoById(UUID.fromString(id)).get()
                if(work==null || work.state.isFinished)
                    store.setOcrState(d.id,id,"failed","Задание остановлено. Можно продолжить с сохранённого места.")
            }
        }
    }
}

internal suspend fun processPage(store:Store,d:Document,job:String,index:Int,
    recognize:suspend (DocumentPage,String)->Extraction,ack:suspend(String)->Unit){
    val progress=checkNotNull(d.ocr)
    check(progress.revision==d.revision && progress.done.size>=index)
    if(progress.done.size==index){
        val page=store.pages(d)[index]
        val result=recognize(page,progress.requestId)
        store.checkpoint(d.id,job,progress,result)
        ack(progress.requestId)
    }
    // A worker can be restarted between its checkpoint and Result.success().
    val current=store.state.value.documents.firstOrNull{it.id==d.id && it.ocrJobId==job}?.ocr ?: return
    if(current.done.size==current.total)store.saveExtraction(d.id,current.combine(),d.revision,job)
}

class RecognitionWorker(c:Context,p:WorkerParameters):CoroutineWorker(c,p){
    override suspend fun doWork():Result {
        val store=applicationContext.app().store
        if(!store.ready.value)store.load()
        if(!store.ready.value)return Result.failure()
        val documentId=inputData.getString("document") ?: return Result.failure()
        val job=inputData.getString("job") ?: id.toString()
        val d=store.state.value.documents.firstOrNull{it.id==documentId && it.ocrJobId==job} ?: return Result.success()
        val index=inputData.getInt("index",-1)
        if(index<0 || d.revision!=inputData.getInt("revision",-1) || d.ocr==null){
            store.setOcrState(d.id,job,"failed","Задание изменилось. Подтвердите распознавание ещё раз.")
            return Result.failure()
        }
        val client=Recognition(applicationContext)
        try{
            store.setOcrState(d.id,job,"running")
            processPage(store,d,job,index,{page,key->
                withTimeoutOrNull(320_000L){
                    try{client.recognizePage(d,page,key)}
                    catch(e:IOException){throw PageFailure("Не удалось связаться с сервером.",transient=true)}
                } ?: throw PageFailure("Сервер не ответил вовремя.",transient=true)
            },client::acknowledge)
            return Result.success()
        }catch(e:CancellationException){
            // WorkManager will reschedule a system stop. Explicit user cancellation
            // already invalidated the job under Store's lock.
            throw e
        }catch(e:Exception){
            val failure=e as? PageFailure
            val reason=failure?.reason ?: "Не удалось обработать страницу. Проверьте оригинал и свободное место."
            val retry=failure?.transient==true && runAttemptCount<3
            val note=if(retry)"$reason Повторим автоматически." else reason
            store.setOcrState(d.id,job,if(retry)"queued" else "failed","Страница ${index+1}. $note",renew=failure?.renew==true)
            return if(retry)Result.retry() else Result.failure()
        }
    }
}
