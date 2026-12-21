package dev.aliva.app

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

fun Document.ocrBusy()=ocrState=="queued" || ocrState=="running"

const val OCR_PARALLELISM=6
private val inferenceSlots=Semaphore(OCR_PARALLELISM)

object RecognitionWork {
    private val scheduling=Mutex()
    suspend fun enqueue(c:Context,d:Document,selection:Set<Int>?=null)=withContext(Dispatchers.IO){
        scheduling.withLock {
            if(selection?.isEmpty()!=true)check(Recognition(c).configured){"Сначала подключите распознавание в настройках. Документ сохранён."}
            val store=c.app().store
            val current=store.state.value.documents.first{it.id==d.id}
            if(current.ocrBusy())return@withLock
            // The final WorkRequest stays BLOCKED until all predecessors have completed.
            // Its UUID identifies the entire run, including across process restarts.
            val job=UUID.randomUUID()
            store.beginOcr(d.id,job.toString(),d.revision,selection)
            try{
                val progress=store.state.value.documents.first{it.id==d.id}.ocr!!
                // Small WorkData even for long PDFs. A checkpointed last batch can need only assembly.
                val batches=progress.pending.chunked(OCR_PARALLELISM).ifEmpty{listOf(emptyList())}
                val requests=batches.mapIndexed{index,numbers->
                    OneTimeWorkRequestBuilder<RecognitionWorker>()
                        .apply{if(index==batches.lastIndex)setId(job)}
                        .setInputData(workDataOf("document" to d.id,"revision" to d.revision,
                            "job" to job.toString(),"numbers" to numbers.toIntArray()))
                        .setBackoffCriteria(BackoffPolicy.LINEAR,15,TimeUnit.SECONDS)
                        .apply{if(numbers.isNotEmpty())setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())}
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

internal suspend fun processBatch(store:Store,d:Document,job:String,numbers:List<Int>,
    recognize:suspend (DocumentPage,String)->Extraction,ack:suspend(String)->Unit,
    onSaved:()->Unit={}):Map<Int,PageFailure> {
    val progress=checkNotNull(d.ocr)
    require(progress.revision==d.revision && numbers.size<=OCR_PARALLELISM && numbers.all{it in progress.selected})
    val pages=withContext(Dispatchers.IO){store.pages(d)}
    val failures=supervisorScope{
        numbers.distinct().mapNotNull{n->
            val key=progress.requestIds[n] ?: return@mapNotNull null // already committed before restart
            async{
                try{
                    inferenceSlots.withPermit{
                        ensureActive()
                        val active=store.state.value.documents.firstOrNull{it.id==d.id && it.ocrJobId==job}
                        if(active?.ocr?.requestIds?.get(n)==key){
                            val result=recognize(pages[n-1],key)
                            store.checkpoint(d.id,job,n,key,result)
                            ack(key)
                        }
                    }
                    null
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    n to (e as? PageFailure ?: PageFailure("Не удалось обработать страницу. Проверьте оригинал и свободное место."))
                }
            }
        }.awaitAll().filterNotNull().toMap()
    }
    val current=store.state.value.documents.firstOrNull{it.id==d.id && it.ocrJobId==job} ?: return emptyMap()
    val latest=checkNotNull(current.ocr)
    if(latest.done.size==latest.total){
        val previous=current.extraction?.takeUnless{current.stale()}
        store.saveExtraction(d.id,latest.combine(previous),d.revision,job)
        onSaved()
        return emptyMap()
    }
    return failures
}

class RecognitionWorker(c:Context,p:WorkerParameters):CoroutineWorker(c,p){
    override suspend fun doWork():Result {
        val store=applicationContext.app().store
        if(!store.ready.value)store.load()
        if(!store.ready.value)return Result.failure()
        val documentId=inputData.getString("document") ?: return Result.failure()
        val job=inputData.getString("job") ?: id.toString()
        val d=store.state.value.documents.firstOrNull{it.id==documentId && it.ocrJobId==job} ?: return Result.success()
        val numbers=inputData.getIntArray("numbers")?.toList()
        if(numbers==null || d.revision!=inputData.getInt("revision",-1) || d.ocr==null){
            store.setOcrState(d.id,job,"failed","Задание изменилось. Продолжите с сохранённого места.")
            return Result.failure()
        }
        val client=Recognition(applicationContext)
        try{
            store.setOcrState(d.id,job,"running")
            val pageNumbers=numbers.associateBy{d.ocr.requestIds[it]}
            val errors=processBatch(store,d,job,numbers,{page,key->
                val number=pageNumbers.getValue(key)
                try{
                    withTimeoutOrNull(320_000L){
                        try{client.recognizePage(d,page,key){OcrStages.report(job,number,it)}}
                        catch(e:IOException){throw PageFailure("Сервер не отвечает. Проверьте подключение к интернету.",transient=true)}
                    } ?: throw PageFailure("Сервер не ответил вовремя.",transient=true)
                }finally{OcrStages.finish(job,number)}
            },client::acknowledge,onSaved={OcrNotifications.completed(applicationContext,d.id)})
            if(errors.isEmpty())return Result.success()
            val retry=errors.values.all{it.transient && (it.quota || runAttemptCount<3)}
            val reason=errors.values.firstOrNull{!it.transient} ?: errors.values.first()
            val note=when{
                retry->"${reason.reason} Повторим автоматически."
                reason.transient->"${reason.reason} Продолжите с сохранённого места."
                else->reason.reason
            }
            val label=if(errors.size==1)"Страница" else "Страницы"
            store.setOcrState(d.id,job,if(retry)"queued" else "failed","$label ${errors.keys.joinToString()}. $note",
                renew=errors.filterValues{it.renew}.keys)
            return if(retry)Result.retry() else Result.failure()
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            store.setOcrState(d.id,job,"failed","Не удалось собрать документ. Продолжите с сохранённого места.")
            return Result.failure()
        }
    }
}
