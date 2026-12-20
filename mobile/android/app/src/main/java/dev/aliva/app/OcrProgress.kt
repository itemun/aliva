package dev.aliva.app

import kotlinx.serialization.Serializable
import java.util.UUID

/** An ordered prefix of one immutable revision; requestId always belongs to the next page. */
@Serializable
data class OcrProgress(
    val revision:Int,
    val total:Int,
    val done:List<Extraction> = emptyList(),
    val requestId:String = UUID.randomUUID().toString()
) {
    val label get()="Готово: ${done.size} из $total"
    val next get()=done.size+1
    fun append(page:Extraction):OcrProgress {
        require(done.size<total && page.pages.singleOrNull()?.page==1)
        return copy(done=done+page.copy(text=""),requestId=UUID.randomUUID().toString())
    }

    fun combine():Extraction {
        require(done.size==total && total in 1..10)
        val pages=done.mapIndexed{i,e->e.pages.single().copy(page=i+1)}
        val readable=done.filter{it.pages.single().status!="unreadable"}
        val first=readable.firstOrNull() ?: done.first()
        val summaries=readable.map{it.summary.trim()}.filter{it.isNotBlank()}.distinct()
        val tasks=done.flatMapIndexed{i,e->
            if(pages[i].status=="unreadable") emptyList()
            else e.tasks.map{it.copy(sourcePage=i+1)}
        }.distinctBy{listOf(it.title.trim(),it.evidence.trim().replace(Regex("\\s+")," "),it.date)}
        return first.copy(
            date=readable.mapNotNull{it.date}.distinct().singleOrNull(),
            category=readable.firstOrNull{it.category!="Другое"}?.category ?: "Другое",
            summary=summaries.joinToString("\n\n"),
            pages=pages,text=pages.joinToString("\n\n"){"Страница ${it.page}\n${it.text}"},
            tasks=tasks
        )
    }
}

class PageFailure(val reason:String,val transient:Boolean=false,val renew:Boolean=false):Exception(reason)
