package dev.aliva.app

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import java.time.*

@OptIn(ExperimentalLayoutApi::class)
@Composable fun TaskDateTimeDialog(due:Long?,dateOnly:Boolean,requireTime:Boolean=false,onDismiss:()->Unit,onSelect:(Long?,Boolean)->Unit){
    val initial=due?.let{Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())} ?: ZonedDateTime.now().plusDays(1).withHour(10).withMinute(0)
    var date by rememberSaveable{mutableStateOf(initial.toLocalDate())}
    var withTime by rememberSaveable{mutableStateOf(requireTime || due!=null && !dateOnly)}
    var hour by rememberSaveable{mutableStateOf((if(dateOnly)10 else initial.hour).toString().padStart(2,'0'))}
    var minute by rememberSaveable{mutableStateOf((if(dateOnly)0 else initial.minute).toString().padStart(2,'0'))}
    val valid= !withTime || hour.toIntOrNull() in 0..23 && minute.toIntOrNull() in 0..59
    AlertDialog(onDismissRequest=onDismiss,title={Text("Дата и время",style=MaterialTheme.typography.titleLarge)},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
            CalendarPicker(date){date=it}
            HorizontalDivider(color=Line)
            if(requireTime)Caption("Для напоминания выберите время.") else FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                FilterChip(!withTime,{withTime=false},label={Text("Только дата",maxLines=1)})
                FilterChip(withTime,{withTime=true},label={Text("Со временем",maxLines=1)})
            }
            if(withTime){
                Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    OutlinedTextField(hour,{hour=it.filter{ch->ch.isDigit()}.take(2)},label={Text("Часы")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),modifier=Modifier.weight(1f),shape=RoundedCornerShape(14.dp))
                    OutlinedTextField(minute,{minute=it.filter{ch->ch.isDigit()}.take(2)},label={Text("Минуты")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),modifier=Modifier.weight(1f),shape=RoundedCornerShape(14.dp))
                }
                if(!valid)Caption("Часы: от 0 до 23, минуты: от 0 до 59.")
            }
            if(!requireTime)TextButton({onSelect(null,true)}){Text("Без даты")}
        }
    },confirmButton={TextButton({val time=if(withTime)LocalTime.of(hour.toInt(),minute.toInt())else LocalTime.of(10,0);onSelect(date.atTime(time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),!withTime)},enabled=valid){Text("Выбрать")}},dismissButton={TextButton(onDismiss){Text("Отмена")}})
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun DocumentBinding(value:String?,person:String,documents:List<Document>,onChange:(String?)->Unit){
    var show by remember{mutableStateOf(false)};var search by remember{mutableStateOf("")}
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        Caption("Документ-основание")
        OutlinedButton({show=true},Modifier.fillMaxWidth().heightIn(min=52.dp),shape=RoundedCornerShape(14.dp)){
            Icon(Icons.Outlined.Description,null,Modifier.size(20.dp));Spacer(Modifier.width(10.dp))
            Text(documents.firstOrNull{it.id==value}?.displayName() ?: "Без документа",Modifier.weight(1f),maxLines=2,overflow=TextOverflow.Ellipsis)
            Icon(Icons.Outlined.ExpandMore,null)
        }
    }
    if(show)ModalBottomSheet(onDismissRequest={show=false},containerColor=Paper,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        var all by remember{mutableStateOf(false)}
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).imePadding().padding(horizontal=24.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("Документ-основание",style=MaterialTheme.typography.headlineSmall)
            Field(search,"Найти документ"){search=it}
            TextButton({onChange(null);show=false}){Text("Без документа")}
            val available=documents.filter{!it.draft && it.person==person && (it.displayName()+" "+it.date).contains(search,true)}.sortedByDescending{it.displayDate().ifBlank{java.time.Instant.ofEpochMilli(it.created).toString()}}
            Caption(if(search.isNotBlank())"Найдено: ${available.size}" else if(all)"Все документы: ${available.size}" else "Последние документы")
            androidx.compose.foundation.lazy.LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)){
                items(if(all || search.isNotBlank())available.size else minOf(5,available.size)){index->val d=available[index]
                    OutlinedButton({onChange(d.id);show=false},Modifier.fillMaxWidth(),shape=RoundedCornerShape(12.dp)){
                        DocumentPreview(d,Modifier.width(36.dp).height(48.dp),pageIndex=d.pages.firstOrNull()?.pdfIndex ?: 0){onChange(d.id);show=false}
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)){Text(d.displayName(),style=MaterialTheme.typography.bodyMedium);Caption(d.dateLabel())}
                        if(d.id==value)Icon(Icons.Outlined.Check,"Выбран")
                    }
                }
                if(!all && search.isBlank() && available.size>5)item{TextButton({all=true}){Text("Показать все (${available.size})")}}
                if(available.isEmpty())item{Caption("Подходящих документов нет")}
            }
            TextButton({show=false},Modifier.fillMaxWidth()){Text("Закрыть")}
        }
    }
}

fun pageCountLabel(count:Int):String{
    val noun=when{count%100 in 11..14->"страниц";count%10==1->"страница";count%10 in 2..4->"страницы";else->"страниц"}
    return "$count $noun"
}

@Composable fun documentPageCount(d:Document):Int?{
    val store=LocalContext.current.app().store
    val immediate=when{d.pages.isNotEmpty()->d.pages.size;d.filename.isBlank()->0;d.mime!="application/pdf"->1;else->null}
    var count by remember(d.id,d.revision,d.filename,d.pages){mutableStateOf(immediate)}
    LaunchedEffect(d.id,d.revision,d.filename,d.pages){
        if(immediate==null)count=withContext(Dispatchers.IO){runCatching{store.pageCount(d)}.getOrNull()}
    }
    return count
}

@Composable fun OriginalCard(d:Document,onOpen:()->Unit){
    val pages=documentPageCount(d)
    Panel{
        Row(horizontalArrangement=Arrangement.spacedBy(16.dp),verticalAlignment=Alignment.CenterVertically){
            DocumentPreview(d,Modifier.width(96.dp).height(136.dp),pageIndex=d.pages.firstOrNull()?.pdfIndex ?: 0,onOpen=onOpen)
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("Оригинал документа",style=MaterialTheme.typography.titleMedium)
                Caption(pages?.let{pageCountLabel(it)} ?: "Количество страниц не определено")
                Caption("Сохранён на телефоне")
            }
        }
        OutlinedButton(onOpen,Modifier.fillMaxWidth()){Icon(Icons.Outlined.OpenInNew,null,Modifier.size(18.dp));Spacer(Modifier.width(8.dp));Text("Открыть документ")}
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun DocumentGroupDialog(d:Document,library:Library,onDismiss:()->Unit,onSave:(String?,String,String,Set<String>)->Unit,onRemove:()->Unit){
    var selectedGroup by remember{mutableStateOf(d.groupId)}
    val groups=library.groups.filter{it.person==d.person};val initial=groups.firstOrNull{it.id==d.groupId}
    var name by remember{mutableStateOf(initial?.name ?: "Обследование")};var date by remember{mutableStateOf(initial?.date ?: d.displayDate())}
    var choose by remember{mutableStateOf(false)};var search by remember{mutableStateOf("")};var all by remember{mutableStateOf(false)};var discard by remember{mutableStateOf(false)}
    val initialIds=library.documents.filter{it.id==d.id || d.groupId!=null && it.groupId==d.groupId}.map{it.id}.toSet()
    val selected=remember{mutableStateMapOf<String,Boolean>().apply{initialIds.forEach{put(it,true)}}}
    val dirty=selectedGroup!=d.groupId || name!=(initial?.name ?: "Обследование") || date!=(initial?.date ?: d.displayDate()) || selected.filterValues{it}.keys!=initialIds
    val dismiss={if(dirty)discard=true else onDismiss()};val dirtyNow by rememberUpdatedState(dirty)
    ModalBottomSheet(onDismissRequest=dismiss,containerColor=Paper,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true,confirmValueChange={if(it==SheetValue.Hidden && dirtyNow){discard=true;false}else true})){
        Column(Modifier.fillMaxWidth().fillMaxHeight(.95f).imePadding().padding(horizontal=24.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Документы обследования",style=MaterialTheme.typography.headlineSmall)
            androidx.compose.foundation.lazy.LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)){
                item{Box{
                    OutlinedButton({choose=true},Modifier.fillMaxWidth()){Text(groups.firstOrNull{it.id==selectedGroup}?.name ?: "Новое обследование");Icon(Icons.Outlined.ExpandMore,null)}
                    DropdownMenu(choose,{choose=false},modifier=Modifier.heightIn(max=300.dp)){
                        DropdownMenuItem(text={Text("+ Новое обследование")},onClick={selectedGroup=null;name="Обследование";date=d.displayDate();selected.clear();selected[d.id]=true;choose=false})
                        groups.forEach{g->DropdownMenuItem(text={Text(g.name)},onClick={selectedGroup=g.id;name=g.name;date=g.date;selected.clear();library.documents.filter{it.id==d.id || it.groupId==g.id}.forEach{selected[it.id]=true};choose=false})}
                    }
                }}
                item{Field(name,"Название обследования"){name=it}}
                item{DateControl(date,"Дата обследования"){date=it}}
                item{Caption("Группа самостоятельных документов одного человека. Для страниц одного документа используйте «Изменить страницы».")}
                item{Field(search,"Найти документ"){search=it}}
                item{Caption("Выбрано: ${selected.count{it.value}}")}
                val available=library.documents.filter{!it.draft && it.person==d.person && (it.id==d.id || it.groupId==null || it.groupId==selectedGroup) && (it.displayName()+" "+it.displayDate()).contains(search,true)}.sortedWith(compareByDescending<Document>{selected[it.id]==true}.thenByDescending{it.displayDate()})
                val visible=if(all || search.isNotBlank())available else available.take(maxOf(5,available.count{selected[it.id]==true}))
                items(visible.size,key={visible[it].id}){index->val doc=visible[index]
                    Row(Modifier.fillMaxWidth().clickable(enabled=doc.id!=d.id){selected[doc.id]=selected[doc.id]!=true}.padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                        Checkbox(selected[doc.id]==true,{selected[doc.id]=it},enabled=doc.id!=d.id)
                        Column(Modifier.weight(1f)){Text(doc.displayName(),style=MaterialTheme.typography.bodyMedium);Caption(doc.dateLabel())}
                    }
                }
                if(visible.size<available.size)item{TextButton({all=true}){Text("Показать все (${available.size})")}}
                if(available.isEmpty())item{Caption("По запросу ничего не найдено")}
                if(d.groupId!=null)item{TextButton(onRemove){Text("Убрать этот документ из обследования")}}
            }
            Primary("Сохранить обследование",name.isNotBlank() && validDate(date)){onSave(selectedGroup,name,date,selected.filterValues{it}.keys)}
            TextButton(dismiss,Modifier.fillMaxWidth()){Text("Отмена")}
        }
    }
    if(discard)AlertDialog(onDismissRequest={discard=false},title={Text("Не сохранять изменения обследования?")},confirmButton={TextButton(onDismiss){Text("Не сохранять")}},dismissButton={TextButton({discard=false}){Text("Продолжить")}})
}
