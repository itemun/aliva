package dev.aliva.app

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class PageDetail(val title:String,val date:String?,val category:String,val summary:String,val tasks:List<SuggestedTask> = emptyList())

/** Numbers are one-based positions in the original revision, including for sparse selections. */
@Serializable
data class OcrProgress(
    val revision:Int,
    val total:Int,
    val done:List<Extraction> = emptyList(),
    val requestId:String? = null, // 0.1.9: one key for the next page of an ordered prefix
    val selected:List<Int> = emptyList(),
    val requestIds:Map<Int,String> = emptyMap(),
    val handwritten:Boolean=false,
    val startedAt:Long=0L
) {
    val label get()="Готово: ${done.size} из $total"
    val pending get()=selected.filter{it in requestIds}

    fun upgraded():OcrProgress{
        if(selected.isNotEmpty())return this
        val numbers=(1..total).toList()
        return copy(selected=numbers,done=done.mapIndexed{i,e->
            e.copy(pages=listOf(e.pages.single().copy(page=i+1)))
        },requestIds=numbers.drop(done.size).associateWith{n->
            if(n==done.size+1 && requestId!=null)requestId else newKey()
        },requestId=null)
    }

    fun renew(numbers:Set<Int>)=if(numbers.isEmpty())this else copy(
        requestIds=requestIds.mapValues{(n,key)->if(n in numbers)newKey() else key}
    )

    fun append(number:Int,page:Extraction):OcrProgress{
        require(number in requestIds && page.pages.singleOrNull()?.page==1)
        val source=page.pages.single()
        val saved=page.copy(text="",pages=listOf(source.copy(page=number,detail=null,compared=false)),
            tasks=if(source.review!=null)emptyList() else page.tasks,summary=if(source.review!=null)"" else page.summary)
        return copy(done=(done+saved).sortedBy{it.pages.single().page},requestIds=requestIds-number)
    }

    fun combine(previous:Extraction?=null):Extraction {
        require(total>0 && requestIds.isEmpty() && done.map{it.pages.single().page}==selected)
        // Keep untouched pages only when the caller has verified the document revision.
        val replaced=selected.toSet()
        val old=if(previous==null)emptyList() else {
            val tasksByPage=previous.tasks.groupBy{it.sourcePage}
            previous.pages.filterNot{it.page in replaced}.map{page->
                // Keep per-page evidence before document-wide deduplication. The same
                // recommendation may survive on another page when one is replaced.
                val info=page.detail ?: PageDetail(previous.title,previous.date,previous.category,
                    "",tasksByPage[page.page].orEmpty())
                Extraction(title=info.title,date=info.date,category=info.category,summary=info.summary,
                    pages=listOf(page),tasks=info.tasks)
            }
        }
        val ordered=(old+done).map{if(it.pages.single().review!=null)it.copy(tasks=emptyList(),summary="")else it}
            .sortedBy{it.pages.single().page}
        val pages=ordered.map{e->e.pages.single().copy(detail=PageDetail(e.title,e.date,e.category,e.summary,e.tasks))}
        val readable=ordered.filter{it.pages.single().status!="unreadable"}
        val first=readable.firstOrNull() ?: ordered.first()
        val summaries=readable.map{it.summary.trim()}.filter{it.isNotBlank()}.distinct()
        val tasks=readable.flatMap{e->e.tasks.map{it.copy(sourcePage=e.pages.single().page)}}
            .distinctBy{listOf(it.title.trim(),it.evidence.trim().replace(Regex("\\s+")," "),it.date)}
        return first.copy(
            date=readable.mapNotNull{it.date}.distinct().singleOrNull(),
            category=readable.firstOrNull{it.category!="Другое"}?.category ?: "Другое",
            summary=summaries.joinToString("\n\n"),
            pages=pages,text=pages.joinToString("\n\n"){"Страница ${it.page}\n${it.text}"},
            tasks=tasks
        )
    }

    companion object{
        private fun newKey()=UUID.randomUUID().toString()
        fun start(revision:Int,count:Int,selection:Set<Int>?,previous:OcrProgress?):OcrProgress{
            val saved=previous?.done.orEmpty()
            val ready=saved.map{it.pages.single().page}.toSet()
            val requested=selection ?: previous?.selected?.toSet() ?: (1..count).toSet()
            val numbers=(requested+ready).sorted()
            require(numbers.isNotEmpty() && numbers.first()>=1 && numbers.last()<=count){"Выберите страницы документа"}
            // A legacy manual upload used a different server fingerprint. Keep completed
            // pages, but never submit the old key with a different recognition mode.
            return OcrProgress(revision,numbers.size,done=saved,selected=numbers,startedAt=System.currentTimeMillis(),
                requestIds=numbers.filterNot{it in ready}.associateWith{
                    previous?.takeUnless{it.handwritten}?.requestIds?.get(it) ?: newKey()})
        }
    }
}

class PageFailure(val reason:String,val transient:Boolean=false,val renew:Boolean=false,val quota:Boolean=false):Exception(reason)
