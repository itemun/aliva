package dev.aliva.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.launch
import java.time.*
import androidx.compose.runtime.saveable.Saver
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

enum class DocStatus(val label:String,val attention:Boolean=false){
    DRAFT("Черновик",true), PROCESSING("Распознаётся"), PAUSED("Остановлено",true),
    STALE("Изменены страницы",true), PARTIAL("Нужно сверить страницы",true),
    REVIEW("Проверить данные",true), SAVED("Без распознавания"), READY("Подтверждено")
}
fun Document.status():DocStatus=when{
    draft->DocStatus.DRAFT
    ocrBusy()->DocStatus.PROCESSING
    ocrState=="failed" || ocr!=null->DocStatus.PAUSED
    stale()->DocStatus.STALE
    extraction?.pages?.any{needsReview(it)}==true->DocStatus.PARTIAL
    extraction==null->DocStatus.SAVED
    !reviewed->DocStatus.REVIEW
    else->DocStatus.READY
}
fun Document.statusLine():String{
    val status=status()
    if(status==DocStatus.PROCESSING || status==DocStatus.PAUSED){
        val label=when(ocrState){
            "queued"->"В очереди"
            "running"->if(ocr!=null && ocr.done.size==ocr.total)"Собираем документ" else "Распознаём"
            else->"На паузе"
        }
        return label+(ocr?.let{" · ${it.done.size} из ${it.total}"} ?: "")
    }
    return status.label
}

@Composable fun ProgressLine(d:Document,detail:Boolean=false){
    val manager=LocalContext.current.getSystemService(android.net.ConnectivityManager::class.java)
    var offline by remember{mutableStateOf(manager.activeNetwork==null)}
    if(d.ocrBusy())DisposableEffect(manager){
        val callback=object:android.net.ConnectivityManager.NetworkCallback(){
            override fun onAvailable(network:android.net.Network){offline=false}
            override fun onLost(network:android.net.Network){offline=manager.activeNetwork==null}
        }
        val registered=runCatching{manager.registerDefaultNetworkCallback(callback)}.isSuccess
        onDispose{if(registered)manager.unregisterNetworkCallback(callback)}
    }
    if(d.ocrBusy()){
        key(d.ocrJobId){RunningProgress(d,offline,detail)}
        return
    }
    Text(d.statusLine(),style=MaterialTheme.typography.bodyMedium,color=Terra)
    d.ocr?.takeIf{it.total>0}?.let{progress->
        LinearProgressIndicator(progress={progress.done.size.toFloat()/progress.total},modifier=Modifier.fillMaxWidth())
    }
}
@Composable fun HomeDocuments(docs:List<Document>,onOpen:(Document)->Unit,onAttention:()->Unit){
    val attention=docs.filter{it.status().attention}
    val running=docs.filter{it.ocrBusy()}
    if(running.isNotEmpty()){
        val d=running.firstOrNull{it.ocrState=="running"} ?: running.first()
        Panel(Modifier.clickable{onOpen(d)}){
            Text(d.displayName(),maxLines=1,overflow=TextOverflow.Ellipsis)
            ProgressLine(d)
            if(running.size>1)Caption("Ещё в работе · "+(running.size-1))
        }
    }
    if(attention.isNotEmpty())Surface(Modifier.fillMaxWidth().clickable{onAttention()},color=Soft,shape=RoundedCornerShape(16.dp)){
        Row(Modifier.padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
            Icon(Icons.Outlined.FactCheck,null,tint=Terra)
            Column(Modifier.weight(1f)){
                Text("Требует внимания · ${attention.size}",style=MaterialTheme.typography.titleMedium,color=Terra)
                Text(attention.groupingBy{it.status().label}.eachCount().entries.joinToString(" · "){"${it.key} (${it.value})"},
                    style=MaterialTheme.typography.bodySmall,color=Muted)
            }
            Icon(Icons.Outlined.ChevronRight,null,tint=Terra)
        }
    }
}

fun Document.archiveDay()=displayDate().ifBlank{Instant.ofEpochMilli(created).atZone(ZoneId.systemDefault()).toLocalDate().toString()}
fun Document.archiveCategory()=if(reviewed || metadataConfirmed)category else extraction?.category ?: category

@Serializable data class ArchiveFilter(val owner:String?=null,val category:String?=null,val status:DocStatus?=null,
    val group:String?=null,val from:String="",val to:String=""){
    fun accepts(d:Document,query:String=""):Boolean{
        if(owner!=null && owner!=d.person || group!=null && group!=d.groupId || category!=null && category!=d.archiveCategory() ||
            status!=null && d.status()!=status)return false
        if(from.isNotBlank() && d.archiveDay()<from || to.isNotBlank() && d.archiveDay()>to)return false
        val term=query.trim()
        return term.isEmpty() || d.displayName().contains(term,true) || d.archiveCategory().contains(term,true) ||
            d.person.contains(term,true) || d.transcript().any{it.text.contains(term,true)}
    }
}
private val filterSaver=Saver<ArchiveFilter,String>(save={json.encodeToString(it)},restore={json.decodeFromString<ArchiveFilter>(it)})
private val emptyFilters=ArchiveFilter()

@Composable fun ColumnScope.DocumentsScreen(documents:List<Document>,groups:List<ExamGroup>,attention:Boolean,
    onBack:()->Unit,onAdd:(String)->Unit,onOpen:(Document)->Unit){
    var search by rememberSaveable{mutableStateOf("")}
    var filter by rememberSaveable(stateSaver=filterSaver){mutableStateOf(emptyFilters)}
    var show by rememberSaveable{mutableStateOf(false)}
    val filtered=filter!=emptyFilters
    val pool=remember(documents,attention){if(attention)documents.filter{it.status().attention} else documents}
    var visible by remember{mutableStateOf<List<Document>?>(null)}
    val currentFilter=filter
    val term=search
    LaunchedEffect(pool,currentFilter,term){
        visible=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default){
            pool.filter{currentFilter.accepts(it,term)}.sortedWith(compareByDescending<Document>{it.archiveDay()}.thenByDescending{it.created})
        }
    }
    if(attention)Row(verticalAlignment=Alignment.CenterVertically){
        IconButton(onBack){Icon(Icons.Outlined.ArrowBack,"На главную")}
        Text("Требует внимания",style=MaterialTheme.typography.titleLarge)
    }
    Column{
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically){
            OutlinedTextField(search,{search=it},placeholder={Text("Найти документ",maxLines=1,overflow=TextOverflow.Ellipsis)},
                leadingIcon={Icon(Icons.Outlined.Search,null)},singleLine=true,modifier=Modifier.weight(1f),shape=RoundedCornerShape(28.dp))
            if(!attention)FilledIconButton({onAdd(filter.owner ?: groups.firstOrNull{it.id==filter.group}?.person ?: "Я")},modifier=Modifier.size(56.dp)){
                Icon(Icons.Outlined.Add,"Добавить документ",Modifier.size(28.dp))
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            FilterChip(filtered,{show=true},label={Text("Фильтры")},leadingIcon={Icon(Icons.Outlined.Tune,null,Modifier.size(18.dp))})
            if(filtered)TextButton({filter=emptyFilters}){Text("Сбросить")}
            visible?.let{Caption("Найдено · ${it.size}")}
        }
        if(filtered)Caption(listOfNotNull(filter.owner,filter.category,filter.status?.label,groups.find{it.id==filter.group}?.name,
            filter.from.takeIf{it.isNotBlank()}?.let{"с "+readableDate(it)},filter.to.takeIf{it.isNotBlank()}?.let{"по "+readableDate(it)}).joinToString(" · "))
    }
    val list=visible
    if(list==null)LinearProgressIndicator(Modifier.fillMaxWidth())
    else LazyColumn(Modifier.fillMaxWidth().weight(1f)){
        if(list.isEmpty())item{
            when{
                pool.isEmpty() && attention->Column{Text("Всё проверено");TextButton(onBack){Text("На главную")}}
                pool.isEmpty()->Panel{Text("Здесь будут ваши документы");Caption("Добавьте фото, PDF, DOCX или XLSX кнопкой «+».")}
                else->Column{Text("Ничего не найдено");TextButton({filter=emptyFilters;search=""}){Text("Сбросить поиск и фильтры")}}
            }
        }
        items(list,key={it.id}){d->
            Row(Modifier.fillMaxWidth().clickable{onOpen(d)}.padding(vertical=12.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically){
                DocumentPreview(d,Modifier.size(52.dp),pageIndex=d.pages.firstOrNull()?.pdfIndex ?: 0){onOpen(d)}
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)){
                    Text(d.displayName(),style=MaterialTheme.typography.titleMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Text(listOfNotNull(d.person,d.dateLabel(),documentPageCount(d)?.let{pageCountLabel(it)}).joinToString(" · "),style=MaterialTheme.typography.bodySmall,color=Muted)
                    if(d.ocrBusy() || d.ocr!=null)ProgressLine(d)
                    else Text(listOfNotNull(groups.firstOrNull{it.id==d.groupId}?.name,d.archiveCategory().takeUnless{it=="Другое"},d.statusLine()).joinToString(" · "),style=MaterialTheme.typography.bodySmall,color=Terra)
                }
                Icon(Icons.Outlined.ChevronRight,null,tint=Muted,modifier=Modifier.size(18.dp))
            }
            HorizontalDivider(color=Line)
        }
    }
    if(show)FilterDialog(filter,pool,groups,{show=false}){filter=it;show=false}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun FilterDialog(filter:ArchiveFilter,docs:List<Document>,groups:List<ExamGroup>,close:()->Unit,apply:(ArchiveFilter)->Unit){
    var pending by rememberSaveable(stateSaver=filterSaver){mutableStateOf(filter)}
    val valid=pending.to.isBlank() || pending.from<=pending.to
    @Composable fun choices(title:String,options:List<Pair<String,String>>,current:String?,set:(String?)->Unit){
        if(options.isEmpty())return
        Caption(title)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
            FilterChip(current==null,{set(null)},label={Text("Все")})
            options.forEach{(value,label)->FilterChip(current==value,{set(if(current==value)null else value)},label={Text(label)})}
        }
    }
    AlertDialog(onDismissRequest=close,title={Text("Фильтры")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            choices("Чьи документы",docs.map{it.person}.distinct().map{it to it},pending.owner){pending=pending.copy(owner=it,group=null)}
            choices("Категория",docs.map{it.archiveCategory()}.distinct().map{it to it},pending.category){pending=pending.copy(category=it)}
            choices("Состояние",docs.map{it.status()}.distinct().map{it.name to it.label},pending.status?.name){v->pending=pending.copy(status=v?.let{DocStatus.valueOf(it)})}
            Caption("Если дата исследования неизвестна, используем день добавления.")
            DateControl(pending.from,"С даты"){pending=pending.copy(from=it)}
            DateControl(pending.to,"По дату"){pending=pending.copy(to=it)}
            if(!valid)Text("Начало периода позже окончания",color=MaterialTheme.colorScheme.error)
            val groupOptions=groups.filter{pending.owner==null || it.person==pending.owner}
            if(groupOptions.size>8){
                var query by rememberSaveable{mutableStateOf("")}
                val options=groupOptions.filter{it.name.contains(query.trim(),true)}
                Caption("Обследование")
                Field(query,"Поиск обследования"){query=it}
                FilterChip(pending.group==null,{pending=pending.copy(group=null)},label={Text("Все обследования")})
                if(options.isEmpty())Caption("По этому запросу ничего нет")
                LazyColumn(Modifier.fillMaxWidth().heightIn(max=180.dp)){
                    items(options,key={it.id}){g->
                        Row(Modifier.fillMaxWidth().clickable{pending=pending.copy(group=g.id)}.padding(vertical=10.dp)){
                            Text(g.name+" · "+g.person,Modifier.weight(1f))
                            if(g.id==pending.group)Icon(Icons.Outlined.Check,"Выбрано",tint=Terra)
                        }
                    }
                }
            }else choices("Обследование",groupOptions.map{it.id to it.name},pending.group){pending=pending.copy(group=it)}
        }
    },confirmButton={TextButton({apply(pending)},enabled=valid){Text("Показать")}},
        dismissButton={TextButton({apply(emptyFilters)}){Text("Сбросить")}})
}
