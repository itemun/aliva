package dev.aliva.app

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.UUID

@Serializable data class SuggestedTask(val title:String, val date:String?=null, val evidence:String="",val sourcePage:Int?=null,val identity:String?=null)
@Serializable data class ReadingFragment(val box:List<Int>,val quote:String="",val alternative:String="")
@Serializable data class PageReview(val reason:String,val firstText:String="",val fragments:List<ReadingFragment> = emptyList())
@Serializable data class PageText(val page:Int,val text:String,val status:String="ok",val detail:PageDetail?=null,
    val review:PageReview?=null,val checkedPrint:Boolean=false,val compared:Boolean=false)
@Serializable data class DocumentPage(val id:String=UUID.randomUUID().toString(),val filename:String,val mime:String,val hash:String,val pdfIndex:Int=0,val officeText:String?=null)
@Serializable data class Extraction(val title:String="", val date:String?=null, val category:String="Другое", val summary:String="", val text:String="", val tasks:List<SuggestedTask> = emptyList(),val pages:List<PageText> = emptyList())
@Serializable data class Document(val id:String=UUID.randomUUID().toString(),val name:String,val filename:String,val mime:String,val hash:String,val person:String="Я",val date:String="",val category:String="Другое",val created:Long=System.currentTimeMillis(),val extraction:Extraction?=null,val reviewed:Boolean=false,val groupId:String?=null,val pages:List<DocumentPage> = emptyList(),val draft:Boolean=false,val revision:Int=0,val recognizedRevision:Int=0,val metadataConfirmed:Boolean=false,val ocrState:String="",val ocrJobId:String?=null,val ocrError:String="",val resultForTaskId:String?=null,val ocr:OcrProgress?=null,val draftOwner:String="Я",
    val corrections:Map<String,TextCorrection> = emptyMap(),val pendingResult:String?=null)
@Serializable data class Task(val id:String=UUID.randomUUID().toString(),val title:String,val person:String="Я",val due:Long?=null,val remind:Boolean=false,val done:Boolean=false,val documentId:String?=null,val evidence:String="",val notifiedAt:Long?=null,val dateOnly:Boolean=false,val suggestionId:String?=null,
    val leads:List<Int> = listOf(0),val delivered:List<Int> = emptyList(),
    val repeatUnit:RepeatUnit=RepeatUnit.NONE,val repeatEvery:Int=1,val repeatAnchor:String?=null,
    val completedAt:Long?=null)
@Serializable data class ExamGroup(val id:String=UUID.randomUUID().toString(),val name:String,val person:String="Я",val date:String="")
@Serializable data class Library(val documents:List<Document> = emptyList(),val tasks:List<Task> = emptyList(),val groups:List<ExamGroup> = emptyList())
internal fun Extraction.allowedSuggestions():List<SuggestedTask>{
    if(pages.none{it.review!=null})return tasks
    val printed=pages.filter{it.review==null && it.status=="ok"}.map{it.page}.toSet()
    return tasks.filter{it.sourcePage in printed}
}
private fun Document.checkNewSuggestion(task:Task){
    val key=task.suggestionId ?: return // manual entry
    val e=extraction ?: return
    if(e.pages.none{it.review!=null})return
    check(!stale() && !ocrBusy() && e.allowedSuggestions().separateVisits().any{it.key()==key && it.evidence==task.evidence}){
        "Результат изменился. Сверьте страницу с оригиналом."
    }
}
fun Document.hasDraftContent(name:String=this.name,person:String=this.person)=
    pages.isNotEmpty() || filename.isNotBlank() || (name.isNotBlank() && name.trim()!="Новое исследование") ||
        person.trim()!=draftOwner || date.isNotBlank() || extraction!=null || groupId!=null || resultForTaskId!=null || reviewed || metadataConfirmed
fun SuggestedTask.key():String=identity ?: MessageDigest.getInstance("SHA-256").digest((title+"\u0000"+evidence+"\u0000"+date.orEmpty()).toByteArray()).joinToString(""){"%02x".format(it)}
// Older re-recognition could copy one identity to several dates in the same quote.
// Fall back to the date-bearing key only for collisions, preserving legitimate renamed tasks.
internal fun List<SuggestedTask>.separateVisits():List<SuggestedTask>{
    if(none{it.identity!=null})return this
    val ambiguous=groupBy{it.key()}.filterValues{visits->visits.any{it.date!=visits.first().date}}.keys
    return if(ambiguous.isEmpty())this else map{if(it.identity in ambiguous)it.copy(identity=null)else it}
}
private fun Task.matchesLegacy(title:String,evidence:String,due:Long?) =
    suggestionId==null && this.title==title && this.evidence==evidence && this.due==due

fun Library.taskForSuggestion(documentId:String,s:SuggestedTask):Task?=tasks.firstOrNull{
    it.documentId==documentId && (it.suggestionId==s.key() || it.matchesLegacy(s.title,s.evidence,isoMillis(s.date.orEmpty())))
}

enum class OwnerChoice { KEEP_TASKS, TRANSFER_TASKS }
data class OwnerLinks(val tasks:Set<String>,val results:Set<String>,val groupId:String?,val resultFor:String?){
    val connected get()=tasks.isNotEmpty() || groupId!=null || resultFor!=null
}
fun Library.ownerLinks(d:Document):OwnerLinks{
    val ids=tasks.filter{it.documentId==d.id}.map{it.id}.toSet()
    return OwnerLinks(ids,documents.filter{it.resultForTaskId in ids}.map{it.id}.toSet(),d.groupId,d.resultForTaskId)
}
class DuplicateOriginal(val existing:Document,val digest:String):Exception("Этот файл уже есть в другом документе")

private fun Library.cleanGroups()=copy(groups=groups.filter{g->documents.any{it.groupId==g.id}})

val json = Json { ignoreUnknownKeys=true; encodeDefaults=true }

const val MAX_ORIGINAL_BYTES=100L*1024*1024

class Store(val context:Context) {
    private val lock=Mutex()
    internal val vault=Vault(context)
    val state=MutableStateFlow(Library())
    val ready=MutableStateFlow(false)
    val failure=MutableStateFlow<String?>(null)
    suspend fun load()=withContext(Dispatchers.IO) { lock.withLock {
        if(ready.value)return@withLock
        failure.value=null
        try {
            state.value=vault.open()
            if(this@Store===context.app().store)Recognition(context).protectCredential()
            ready.value=true
        } catch(e:Exception){
            ready.value=false
            failure.value=when(e){
                is NeedSpace->"Для защиты архива нужно больше свободного места. Освободите место для второй копии и повторите."
                is MissingSource->"Не найден индекс или один из оригиналов. Архив не заменён пустым."
                else->"Не удалось открыть защищённый архив. Проверьте свободное место и разблокировку телефона."
            }
        }
    } }
    suspend fun change(block:(Library)->Library)=withContext(Dispatchers.IO) { lock.withLock {
        check(ready.value){"Библиотека ещё не открыта"}
        val changed=block(state.value)
        val next=changed.copy(documents=changed.documents.map{d->
            if(d.resultForTaskId!=null && changed.tasks.none{it.id==d.resultForTaskId && it.person==d.person && it.documentId!=d.id})d.copy(resultForTaskId=null)else d
        }).cleanGroups()
        vault.save(json.encodeToString(next).toByteArray())
        state.value=next
    } }
    suspend fun <T> snapshot(block:(Library)->T):T=withContext(Dispatchers.IO){lock.withLock{check(ready.value);block(state.value)}}
    fun original(d:Document)=vault.original(d.filename)
    // Content providers may omit or misreport size. Bound the stream itself.
    private suspend fun copyOriginal(uri:Uri,target:File):String{
        val digest=MessageDigest.getInstance("SHA-256")
        val contextJob=currentCoroutineContext()
        requireNotNull(context.contentResolver.openInputStream(uri)){"Не удалось открыть файл"}.use{input->
            vault.write(target){output->
                val buffer=ByteArray(64*1024)
                var total=0L
                while(true){
                    contextJob.ensureActive()
                    val n=input.read(buffer)
                    if(n<0)break
                    total+=n
                    require(total<=MAX_ORIGINAL_BYTES){"Размер одного файла — до 100 МБ"}
                    digest.update(buffer,0,n)
                    output.write(buffer,0,n)
                }
                require(total>0){"Файл пуст"}
            }
        }
        return digest.digest().joinToString(""){"%02x".format(it)}
    }
    private fun importMime(uri:Uri):String{
        val resolver=context.contentResolver
        val type=resolver.getType(uri)?.lowercase()
        if(type!=null && type in importTypes)return type
        if(type==null || type=="application/octet-stream" || type=="application/zip"){
            val ext=resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{
                if(it.moveToFirst())it.getString(0)?.substringAfterLast('.')?.lowercase() else null
            }
            if(ext=="jpeg")return "image/jpeg"
            importTypes.entries.firstOrNull{it.value==ext}?.let{return it.key}
        }
        error("Поддерживаются PDF, DOCX, XLSX, JPEG, PNG, WebP и HEIC/HEIF")
    }
    private fun filePages(file:File,mime:String,hash:String):List<DocumentPage>{
        val office=if(mime.isOffice())try{vault.read(file).use{OfficeReader.read(it,mime)}}
            catch(e:Exception){throw IllegalArgumentException(e.message?.takeIf{it.startsWith("Слишком сложный") || it.startsWith("В файле нет доступного")} ?:
                "Не удалось прочитать файл Word или Excel. Проверьте формат и защиту паролем.")} else null
        val count=when{
            office!=null->office.size
            mime=="application/pdf"->descriptor(file.name).use{fd->android.graphics.pdf.PdfRenderer(fd).use{it.pageCount}}
            mime=="image/heic" || mime=="image/heif"->{
                try{decodePageBitmap(file.name,640).recycle()}catch(e:Exception){
                    error("Телефон не смог открыть HEIC/HEIF. Выберите копию в JPEG или PNG.")
                }
                1
            }
            else->{
                val bounds=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                vault.read(file).use{android.graphics.BitmapFactory.decodeStream(it,null,bounds)}
                require(bounds.outWidth>0 && bounds.outHeight>0){"Не удалось прочитать фото"};1
            }
        }
        require(count>0){"В файле нет страниц"}
        return (0 until count).map{DocumentPage(filename=file.name,mime=mime,hash=hash,pdfIndex=it,officeText=office?.get(it))}
    }
    suspend fun import(uri:Uri,person:String):Document=withContext(Dispatchers.IO) {
        val resolver=context.contentResolver
        val mime=importMime(uri)
        var name="Документ"
        resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())name=it.getString(0) ?: name}
        val directory=vault.documents
        val extension=importTypes.getValue(mime)
        val target=File(directory,"${UUID.randomUUID()}.$extension")
        try {
            val digest=copyOriginal(uri,target)
            // Duplicate check and metadata commit share a lock via change.
            val parts=if(mime.isOffice() || mime=="image/heic" || mime=="image/heif")filePages(target,mime,digest) else emptyList()
            var document=Document(name=name,filename=target.name,mime=mime,hash=digest,person=person.trim().ifBlank{"Я"},pages=parts)
            change { library ->
                val duplicate=library.documents.firstOrNull{it.hash==digest && it.person==document.person}
                if(duplicate!=null){document=duplicate;library}else library.copy(documents=library.documents+document)
            }
            if(document.filename!=target.name)target.delete()
            document
        } catch(e:Exception){target.delete();throw e}
    }
    suspend fun saveTask(task:Task):Task{
        var saved=task
        change{library->
            val previous=library.tasks.firstOrNull{it.id==task.id}
            task.validatePlan(System.currentTimeMillis(),previous)
            // Changing the source invalidates the quote and recognition identity, even if a caller forgets.
            saved=if(previous!=null && previous.documentId!=task.documentId)task.copy(evidence="",suggestionId=null) else task
            if(previous!=null){
                val retained=previous.due==saved.due && previous.remind && saved.remind
                val delivered=when{
                    !retained->emptyList()
                    previous.notifiedAt!=null->previous.leads.intersect(saved.leads.toSet()).toList()
                    else->previous.delivered.filter{it in saved.leads}
                }
                val sameSeries=previous.due==saved.due && previous.repeatUnit==saved.repeatUnit && previous.repeatEvery==saved.repeatEvery
                saved=saved.copy(delivered=delivered,
                    notifiedAt=previous.notifiedAt?.takeIf{retained && delivered.containsAll(saved.leads)},
                    repeatAnchor=if(sameSeries)previous.repeatAnchor else null)
            }
            if(previous!=null && previous.documentId==saved.documentId && saved.evidence==previous.evidence && saved.suggestionId==null){
                if(previous.suggestionId!=null)saved=saved.copy(suggestionId=previous.suggestionId)
                val source=library.documents.firstOrNull{it.id==previous.documentId}?.extraction?.tasks?.separateVisits()?.singleOrNull{previous.matchesLegacy(it.title,it.evidence,isoMillis(it.date.orEmpty()))}
                if(source!=null && saved.suggestionId==null)saved=saved.copy(suggestionId=source.key())
            }
            require(saved.documentId==null || library.documents.any{it.id==saved.documentId && it.person==saved.person}){"Документ-основание больше недоступен"}
            if(previous==null)library.documents.firstOrNull{it.id==saved.documentId}?.checkNewSuggestion(saved)
            val duplicate=if(previous==null && saved.suggestionId!=null)library.tasks.firstOrNull{it.documentId==saved.documentId && it.suggestionId==saved.suggestionId} else null
            if(duplicate!=null){saved=duplicate;library}else library.copy(tasks=library.tasks.filterNot{it.id==saved.id}+saved)
        }
        Reminders.schedule(context,saved);return saved
    }
    suspend fun setCompleted(id:String,done:Boolean,now:Long=System.currentTimeMillis()){
        var updates=listOf<Task>()
        change{library->
            val result=library.toggleCompletion(id,done,now)
            updates=result.tasks.filter{it.id==id}+result.tasks.drop(library.tasks.size)
            result
        }
        updates.forEach{Reminders.schedule(context,it)}
    }
    suspend fun deleteTask(task:Task){change{it.copy(tasks=it.tasks.filterNot{t->t.id==task.id},documents=it.documents.map{d->if(d.resultForTaskId==task.id)d.copy(resultForTaskId=null)else d})};Reminders.cancel(context,task.id)}
    suspend fun deleteDocument(d:Document){
        val current=state.value.documents.firstOrNull{it.id==d.id} ?: return
        val files=(current.pages.map{it.filename}+current.filename).filter{it.isNotBlank()}.distinct()
        change{it.copy(documents=it.documents.filterNot{x->x.id==d.id},tasks=it.tasks.map{t->if(t.documentId==d.id)t.copy(documentId=null,evidence="",suggestionId=null) else t}).cleanGroups()}
        withContext(Dispatchers.IO){files.forEach{deleteUnused(it)}}
    }
    suspend fun saveExtraction(id:String,e:Extraction,expectedRevision:Int?=null,jobId:String?=null){change{library->library.copy(documents=library.documents.map{d->
        if(d.id!=id)d else {
            check(jobId==null || d.ocrJobId==jobId){"Запрос больше не актуален"}
            check(expectedRevision==null || d.revision==expectedRevision){"Страницы изменились. Запустите распознавание ещё раз."}
            // A repeated quote can contain several visits. Never borrow another date's identity.
            val remaining=d.extraction?.tasks.orEmpty().separateVisits().toMutableList()
            val tasks=e.allowedSuggestions().map{n->
                val candidates=remaining.filter{it.date==n.date && it.evidence.trim()==n.evidence.trim()}
                val old=candidates.firstOrNull{it.title==n.title} ?: candidates.singleOrNull()?.takeIf{
                    e.tasks.count{next->next.date==n.date && next.evidence.trim()==n.evidence.trim()}==1
                }
                if(old!=null){
                    remaining.remove(old)
                    n.copy(identity=old.key())
                }else n
            }
            d.copy(extraction=e.copy(tasks=tasks.separateVisits()),metadataConfirmed=d.metadataConfirmed || d.reviewed,reviewed=false,recognizedRevision=d.revision,ocr=null,ocrState="",ocrJobId=null,ocrError="")
        }
    })}}
    private fun deleteUnused(filename:String){
        if(state.value.documents.none{d->d.pages.any{it.filename==filename} || d.pages.isEmpty() && d.filename==filename})vault.original(filename).delete()
    }
    fun pageCount(d:Document):Int{
        if(d.pages.isNotEmpty())return d.pages.size
        if(d.filename.isBlank())return 0
        return if(d.mime=="application/pdf")descriptor(d.filename).use{fd->android.graphics.pdf.PdfRenderer(fd).use{it.pageCount}}else 1
    }
    fun pages(d:Document):List<DocumentPage>{
        if(d.pages.isNotEmpty())return d.pages
        val count=pageCount(d)
        return (0 until count).map{DocumentPage(id="${d.id}-page-$it",filename=d.filename,mime=d.mime,hash=d.hash,pdfIndex=it)}
    }
    suspend fun createDraft(owner:String="Я",resultFor:String?=null):Document{
        require(owner.isNotBlank())
        val d=Document(person=owner,draftOwner=owner,pendingResult=resultFor,name="Новое исследование",filename="",mime="image/jpeg",hash="",draft=true)
        change{lib->
            require(resultFor==null || lib.tasks.any{it.id==resultFor && it.person==owner && it.done}){"Проверьте владельца и состояние задачи"}
            lib.copy(documents=lib.documents+d)
        };return d
    }
    /** Re-check under the write lock: a page imported meanwhile must never be discarded. */
    suspend fun discardEmptyDraft(id:String):Boolean{
        var removed=false
        change{library->
            val d=library.documents.firstOrNull{it.id==id}
            removed=d==null || (d.draft && !d.hasDraftContent() && library.tasks.none{it.documentId==id})
            if(removed)library.copy(documents=library.documents.filterNot{it.id==id})else library
        }
        return removed
    }
    private fun revised(d:Document,pages:List<DocumentPage>):Document=d.copy(
        corrections=d.corrections.filterKeys{key->pages.any{it.id==key} || key==LEGACY_TEXT},pages=pages,filename=pages.firstOrNull()?.filename.orEmpty(),mime=pages.firstOrNull()?.mime ?: "image/jpeg",hash=pages.firstOrNull()?.hash.orEmpty(),revision=d.revision+1,ocr=null,ocrState="",ocrJobId=null,ocrError="")
    suspend fun addPages(id:String,uri:Uri,replaceId:String?=null,approvedDuplicate:String?=null)=withContext(Dispatchers.IO){
        val mime=importMime(uri)
        val extension=importTypes.getValue(mime)
        val file=vault.original("${UUID.randomUUID()}.$extension")
        try{
            val hash=copyOriginal(uri,file)
            val added=filePages(file,mime,hash)
            val count=added.size
            var removed:String?=null
            change{library->
                val d=library.documents.firstOrNull{it.id==id} ?: error("Черновик не найден")
                val current=pages(d).toMutableList()
                val replacement=replaceId?.let{rid->current.indexOfFirst{it.id==rid}.also{require(it>=0){"Страница уже удалена"}}}
                require(count>0){"В файле нет страниц"}
                require(replacement==null || count==1){"Для пересъёмки выберите одну страницу"}
                if(replacement==null && current.any{it.hash==hash})error("Этот файл уже добавлен в документ")
                if(replacement==null && approvedDuplicate!=hash){
                    val match=library.documents.firstOrNull{other->other.id!=id &&
                        (other.hash==hash || other.pages.any{it.hash==hash})}
                    if(match!=null)throw DuplicateOriginal(match,hash)
                }
                if(replacement!=null){removed=current[replacement].filename;current[replacement]=added.single()}else current.addAll(added)
                library.copy(documents=library.documents.map{if(it.id==id)revised(d,current)else it})
            }
            removed?.let{deleteUnused(it)}
        }catch(e:Exception){deleteUnused(file.name);throw e}
    }
    suspend fun movePage(id:String,pageId:String,delta:Int)=withContext(Dispatchers.IO){change{library->
        library.copy(documents=library.documents.map{d->if(d.id!=id)d else{
            val list=pages(d).toMutableList();val index=list.indexOfFirst{it.id==pageId};val target=index+delta
            require(index>=0 && target in list.indices){"Нельзя переместить страницу"}
            val page=list.removeAt(index);list.add(target,page);revised(d,list)
        }})
    }}
    suspend fun removePage(id:String,pageId:String)=withContext(Dispatchers.IO){
        var removed:String?=null
        change{library->library.copy(documents=library.documents.map{d->if(d.id!=id)d else{
            val list=pages(d);require(d.draft || list.size>1){"В документе должна остаться хотя бы одна страница"}
            removed=list.firstOrNull{it.id==pageId}?.filename;require(removed!=null){"Страница не найдена"}
            revised(d,list.filterNot{it.id==pageId})
        }})};removed?.let{deleteUnused(it)}
    }
    suspend fun updateDraftMetadata(id:String,person:String,name:String){require(person.isNotBlank());change{library->library.copy(documents=library.documents.map{if(it.id==id && it.draft){check(it.person==person.trim() || !library.ownerLinks(it).connected){"Сначала измените связи документа"};it.copy(name=name.trim().ifBlank{"Новое исследование"},person=person.trim())}else it})}}
    suspend fun finishDraft(id:String,person:String,name:String?=null){require(person.isNotBlank());change{library->
        library.copy(documents=library.documents.map{d->if(d.id!=id)d else{
            require(d.pages.isNotEmpty() || d.filename.isNotBlank()){"Сначала добавьте страницу"}
            check(d.person==person.trim() || (d.draft && !library.ownerLinks(d).connected)){"Измените владельца в карточке документа"}
            val result=d.pendingResult?.let{taskId->library.tasks.firstOrNull{
                it.id==taskId && it.done && it.person==person.trim() && it.documentId!=d.id
            }?.id}
            d.copy(pendingResult=null,metadataConfirmed=d.metadataConfirmed || (name?.trim()?.isNotBlank()==true && name.trim()!="Новое исследование"),draft=false,person=person.trim(),resultForTaskId=result ?: if(d.person==person.trim())d.resultForTaskId else null,name=name?.trim()?.ifBlank{d.name} ?: d.name,groupId=if(d.person==person.trim())d.groupId else null)
        }})
    }}

    suspend fun confirm(id:String,title:String,date:String,person:String,category:String,tasks:List<Task>,
                        choice:OwnerChoice?=null,confirmedLinks:OwnerLinks?=null):Int{
        var count=0
        change{library->
            val old=library.documents.firstOrNull{it.id==id} ?: error("Документ больше недоступен")
            val reassigning=old.person!=person
            if(reassigning){
                val links=library.ownerLinks(old)
                check(!links.connected || (choice!=null && confirmedLinks==links)){"Проверьте связанные задачи и обследования перед сменой владельца"}
            }
            val accepted=library.tasks.map{task->
                when{
                    !reassigning || task.documentId!=id -> task
                    choice==OwnerChoice.TRANSFER_TASKS -> task.copy(person=person)
                    else -> task.copy(documentId=null,evidence="",suggestionId=null)
                }
            }.toMutableList()
            tasks.forEach{n->
                val duplicate=accepted.any{it.documentId==id && (n.suggestionId!=null && it.suggestionId==n.suggestionId || it.matchesLegacy(n.title,n.evidence,n.due))}
                if(!duplicate){
                    old.checkNewSuggestion(n)
                    n.validatePlan(System.currentTimeMillis())
                    accepted+=n.copy(documentId=id,person=person);count++
                }
            }
            library.copy(documents=library.documents.map{d->if(d.id==id)d.copy(name=title,date=date,person=person,category=category,reviewed=true,metadataConfirmed=true,resultForTaskId=if(old.person==person)old.resultForTaskId else null,groupId=if(old.person==person)d.groupId else null)else d},tasks=accepted).cleanGroups()
        }
        state.value.tasks.filter{it.documentId==id}.forEach{Reminders.schedule(context,it)}
        return count
    }
    suspend fun linkResult(documentId:String,taskId:String?,complete:Boolean,onlyFree:Boolean=false){
        var updates=listOf<Task>()
        change{library->
            val doc=library.documents.first{it.id==documentId}
            if(onlyFree)require(!doc.draft && doc.resultForTaskId==null){"Документ уже связан с другой задачей"}
            if(taskId!=null)require(library.tasks.any{it.id==taskId && it.person==doc.person && it.documentId!=documentId && (!onlyFree || it.done)}){"Выберите задачу этого человека"}
            val next=if(taskId!=null && complete)library.toggleCompletion(taskId,true,System.currentTimeMillis()) else library
            updates=next.tasks.filter{it.id==taskId}+next.tasks.drop(library.tasks.size)
            next.copy(documents=next.documents.map{if(it.id==documentId)it.copy(resultForTaskId=taskId)else it})
        }
        updates.forEach{Reminders.schedule(context,it)}
    }
    suspend fun correctText(id:String,revision:Int,key:String,expected:String,value:String?){
        change{lib->
            val d=lib.documents.first{it.id==id}
            check(!d.stale() && !d.ocrBusy() && d.revision==revision){"Документ изменился. Откройте текст заново."}
            val page=d.transcript().firstOrNull{it.key==key}
            check(page!=null && page.text==expected){"Текст уже изменился. Проверьте страницу."}
            val edits=if(value==null)d.corrections-key else {
                require(value.isNotBlank()){"Введите текст или вернитесь к распознанному варианту"}
                d.corrections+(key to TextCorrection(value,d.corrections[key]?.original ?: page.machine))
            }
            val updated=d.extraction?.let{e->e.copy(pages=e.pages.map{
                if(it.page==page.number && it.review!=null)it.copy(compared=false) else it
            })}
            lib.copy(documents=lib.documents.map{if(it.id==id)d.copy(corrections=edits,extraction=updated)else it})
        }
    }
    suspend fun compareReading(document:Document,page:PageText,edited:String){
        change{lib->
            val d=lib.documents.first{it.id==document.id}
            val e=checkNotNull(d.extraction)
            check(!d.stale() && !d.ocrBusy() && d.revision==document.revision &&
                page.review!=null && page in e.pages && document.corrections==d.corrections){
                "Распознавание изменилось. Сверьте страницу заново."
            }
            val current=d.transcript().first{it.number==page.page}
            require(edited.isNotBlank() && edited.length<=100000){"Проверьте текст страницы"}
            val edits=if(edited==current.text)d.corrections else d.corrections+
                (current.key to TextCorrection(edited,current.correction?.original ?: current.machine))
            val checked=e.copy(pages=e.pages.map{if(it.page==page.page)it.copy(compared=true) else it})
            lib.copy(documents=lib.documents.map{if(it.id==d.id)d.copy(extraction=checked,corrections=edits)else it})
        }
    }
    suspend fun setOcrState(id:String,jobId:String,state:String,message:String="",renew:Set<Int> = emptySet()){
        change{library->library.copy(documents=library.documents.map{d->
            if(d.id!=id || d.ocrJobId!=jobId)d else d.copy(
                ocrState=state,ocrError=message,ocrJobId=if(state=="failed")null else jobId,
                ocr=d.ocr?.renew(renew)
            )
        })}
    }
    suspend fun beginOcr(id:String,jobId:String,revision:Int?=null,selection:Set<Int>?=null){
        change{library->
            val d=library.documents.first{it.id==id}
            require(revision==null || d.revision==revision){"Страницы изменились. Подтвердите отправку ещё раз."}
            val total=pageCount(d)
            val prev=d.ocr?.takeIf{it.revision==d.revision}?.upgraded()
            val progress=OcrProgress.start(d.revision,total,selection,prev)
            library.copy(documents=library.documents.map{if(it.id!=id)it else d.copy(ocr=progress,ocrState="queued",ocrJobId=jobId,ocrError="")})
        }
    }
    suspend fun checkpoint(id:String,job:String,number:Int,key:String,page:Extraction){
        change{library->
            val d=library.documents.first{it.id==id}
            val current=checkNotNull(d.ocr)
            check(d.ocrJobId==job && d.revision==current.revision && current.requestIds[number]==key)
            // Siblings finish in any order. Merge under the write lock against the latest snapshot.
            val updated=current.append(number,page)
            library.copy(documents=library.documents.map{if(it.id!=id)it else d.copy(ocr=updated,ocrError="")})
        }
    }
    suspend fun saveGroup(id:String?,name:String,person:String,date:String,documentIds:Set<String>){
        require(name.isNotBlank() && documentIds.isNotEmpty()){"Укажите название и выберите документы"}
        require(validDate(date)){"Проверьте дату обследования"}
        change{library->
            require(documentIds.all{docId->library.documents.any{it.id==docId && it.person==person}}){"В обследовании должны быть документы одного человека"}
            require(id==null || library.groups.any{it.id==id && it.person==person}){"Обследование больше недоступно"}
            val group=ExamGroup(id=id ?: UUID.randomUUID().toString(),name=name.trim(),person=person,date=date)
            library.copy(groups=library.groups.filterNot{it.id==group.id}+group,documents=library.documents.map{d->when{
                d.id in documentIds->d.copy(groupId=group.id)
                d.groupId==group.id->d.copy(groupId=null)
                else->d
            }}).cleanGroups()
        }
    }
    suspend fun ungroup(id:String){change{library->library.copy(documents=library.documents.map{if(it.id==id)it.copy(groupId=null)else it}).cleanGroups()}}

}
class AlivaApplication:Application(){
    @Volatile var visible=false
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    val store by lazy{Store(this)}
    override fun onCreate(){
        super.onCreate()
        Reminders.channel(this)
        scope.launch{
            listOf(cacheDir,noBackupFilesDir).forEach{parent->
                parent.listFiles()?.filter{it.name.startsWith("backup-") || it.name=="camera"}?.forEach{it.deleteRecursively()}
            }
            openArchive()
        }
    }
    fun openArchive()=scope.launch{
        store.load()
        if(store.ready.value){
            Reminders.refresh(this@AlivaApplication)
            RecognitionWork.recover(this@AlivaApplication)
        }
    }
}
fun Context.app()=applicationContext as AlivaApplication
