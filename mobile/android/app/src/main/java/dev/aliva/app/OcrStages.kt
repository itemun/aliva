package dev.aliva.app

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import java.util.Locale

internal enum class OcrStage(val caption:String,val fastPoll:Boolean=false){
    CONNECTING("Проверяем соединение"),
    PREPARING("Готовим страницу"),
    UPLOADING("Отправляем страницу"),
    GENERIC("Распознаём страницу"),
    READING("Читаем страницу"),
    STRUCTURING("Разбираем текст"),
    HANDWRITING("Проверяем почерк",true),
    FRAGMENT("Сверяем фрагмент",true),
    FIRST("Сверяем фрагмент 1 из 2",true),
    SECOND("Сверяем фрагмент 2 из 2",true)
}

@Serializable private data class ServerProgress(val stage:String="",val fragment:Int=0,val fragments:Int=0)

internal fun serverStage(body:String):OcrStage{
    val info=try{json.decodeFromString<ServerProgress>(body)}catch(_:IllegalArgumentException){return OcrStage.GENERIC}
    return when(info.stage){
        "reading"->OcrStage.READING
        "text"->OcrStage.STRUCTURING
        "handwriting"->OcrStage.HANDWRITING
        "fragment"->when(info.fragment to info.fragments){
            1 to 1 -> OcrStage.FRAGMENT
            1 to 2 -> OcrStage.FIRST
            2 to 2 -> OcrStage.SECOND
            else -> OcrStage.GENERIC
        }
        else->OcrStage.GENERIC
    }
}

// Stages live only while a worker is active. The next authenticated poll restores them
// after process death. Never persist page capabilities, server text or per-second ticks here.
internal object OcrStages{
    private val current=MutableStateFlow<Map<Pair<String,Int>,OcrStage>>(emptyMap())
    fun report(job:String,page:Int,stage:OcrStage){
        current.update{it+((job to page) to stage)}
    }
    fun finish(job:String,page:Int){current.update{it-(job to page)}}
    fun forJob(job:String)=current.map{values->
        values.filterKeys{it.first==job}.mapKeys{it.key.second}.toSortedMap().toMap()
    }.distinctUntilChanged()
}

internal fun elapsedLabel(start:Long,now:Long):String{
    val seconds=if(start<=0L||now<=start)0L else (now-start)/1000L
    return if(seconds<3600)String.format(Locale.ROOT,"%d:%02d",seconds/60,seconds%60)
    else String.format(Locale.ROOT,"%d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60)
}

@Composable private fun Elapsed(start:Long){
    if(start<=0L)return
    var clock by remember(start){mutableStateOf(System.currentTimeMillis())}
    LaunchedEffect(start){while(true){clock=System.currentTimeMillis();delay(1000)}}
    Text(elapsedLabel(start,clock),style=MaterialTheme.typography.titleMedium,color=Terra)
}

@Composable private fun DoneStep(text:String){
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Icon(Icons.Outlined.CheckCircle,null,Modifier.size(18.dp),tint=Terra)
        Text(text,style=MaterialTheme.typography.bodyMedium,color=Muted)
    }
}

@Composable private fun CurrentStep(text:String){
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        CircularProgressIndicator(Modifier.size(18.dp),color=Terra,strokeWidth=2.dp)
        Text(text,style=MaterialTheme.typography.titleSmall,color=Terra)
    }
}

@Composable internal fun RunningProgress(d:Document,offline:Boolean,detail:Boolean){
    val job=d.ocrJobId ?: return Caption(d.statusLine())
    val progress=d.ocr ?: return Caption(d.statusLine())
    val updates=remember(job){OcrStages.forJob(job)}
    val stages by updates.collectAsStateWithLifecycle(emptyMap())
    val active=stages.filterKeys{it in progress.requestIds}
    val total=progress.total
    val done=progress.done.size
    val waiting=when{
        done==total->"Собираем документ"
        offline->"Ждём подключения"
        d.ocrState=="queued"->"В очереди"
        else->null
    }
    val heading=waiting ?: if(total==1 && !detail)active.values.firstOrNull()?.caption ?: "Распознаём страницу"
        else "Распознаём документ"
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
        Text(heading,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,color=Terra)
        Elapsed(progress.startedAt)
    }
    if(total>1){
        Caption("Готово страниц · $done из $total")
        LinearProgressIndicator(progress={done.toFloat()/total},modifier=Modifier.fillMaxWidth(),color=Terra)
    }
    if(offline && done<total)Caption("Нет сети. Продолжим автоматически, когда появится интернет.")
    if(waiting!=null)return
    if(!detail){
        if(total==1)LinearProgressIndicator(Modifier.fillMaxWidth(),color=Terra)
        else if(active.isNotEmpty()){
            val (number,stage)=active.entries.first()
            Caption("Стр. $number · ${stage.caption}")
        }
        return
    }
    if(total==1){
        val stage=active.values.firstOrNull()
        if(stage!=null && stage>=OcrStage.GENERIC)DoneStep("Страница отправлена")
        if(stage!=null && stage>=OcrStage.HANDWRITING)DoneStep("Первичное чтение завершено")
        CurrentStep(stage?.caption ?: "Готовим документ")
    }else if(active.isEmpty()){
        CurrentStep("Готовим страницы")
    }else{
        Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
            active.forEach{(n,stage)->
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    Text("Стр. $n",style=MaterialTheme.typography.bodyMedium,color=Muted)
                    Text(stage.caption,style=MaterialTheme.typography.titleSmall,color=Terra)
                }
            }
        }
    }
}
