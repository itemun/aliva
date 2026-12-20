package dev.aliva.app

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import java.time.LocalDate

@Composable fun reminderPermissions():Pair<Boolean,Boolean>{
    val c=LocalContext.current;val owner=LocalLifecycleOwner.current
    var permissions by remember{mutableStateOf(Reminders.allowed(c) to Reminders.precise(c))}
    DisposableEffect(owner){val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_RESUME)permissions=Reminders.allowed(c) to Reminders.precise(c)};owner.lifecycle.addObserver(observer);onDispose{owner.lifecycle.removeObserver(observer)}}
    return permissions
}
fun reminderLabel(task:Task,allowed:Boolean,precise:Boolean):String=when{
    task.done->"Выполнено"
    !allowed->"Уведомления запрещены · настройте в задаче"
    task.notifiedAt!=null->"Напоминание отправлено"
    task.nextAlarm()==null->"Срок напоминания прошёл"
    task.nextAlarm()!!<=System.currentTimeMillis()->"Напоминание ожидает отправки"
    else->"Напомним · "+dayText(task.nextAlarm()!!)+if(precise)"" else " · возможна задержка Android"
}
@Composable fun CategoryControl(value:String,onChange:(String)->Unit){
    var show by remember{mutableStateOf(false)};var custom by remember{mutableStateOf("")};var own by remember{mutableStateOf(false)}
    val options=listOf("Анализы","УЗИ","Заключение","Обследование","Выписка","Рецепт","Другое")
    OutlinedButton({show=true},Modifier.fillMaxWidth().heightIn(min=52.dp)){Text("Категория: ${value.ifBlank{"выбрать"}}")}
    if(show)AlertDialog(onDismissRequest={show=false},title={Text("Категория")},text={Column{
        (options+listOf(value).filter{it.isNotBlank() && it !in options}).forEach{v->TextButton({onChange(v);show=false}){Text(v)}}
        if(own)Field(custom,"Своя категория"){custom=it}else TextButton({own=true;custom=value}){Text("+ Своя категория")}
    }},confirmButton={if(own)TextButton({val cleaned=custom.trim().replace(Regex("\\s+")," ");onChange(options.firstOrNull{it.equals(cleaned,true)} ?: cleaned);show=false},enabled=custom.isNotBlank()){Text("Выбрать")}},dismissButton={TextButton({show=false}){Text("Отмена")}})
}
@Composable fun BackupPanel(onError:(String)->Unit){
    val c=LocalContext.current;val scope=rememberCoroutineScope()
    var busy by remember{mutableStateOf(false)};var note by remember{mutableStateOf("")};var pending by remember{mutableStateOf<PreparedBackup?>(null)}
    var last by remember{mutableStateOf(c.getSharedPreferences("aliva-backup",Context.MODE_PRIVATE).getLong("lastEncryptedExport",0))}
    var saveUri by remember{mutableStateOf<Uri?>(null)}
    var readUri by remember{mutableStateOf<Uri?>(null)}
    fun prepare(uri:Uri,password:String?=null){
        busy=true
        scope.launch{
            try{pending=Backups.prepare(c,uri,password);readUri=null}
            catch(e:BackupPasswordRequired){readUri=uri}
            catch(e:Exception){note="Копия не восстановлена. ${e.message.orEmpty()}"}
            finally{busy=false}
        }
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->saveUri=uri}
    val restore=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)prepare(uri)}
    DisposableEffect(pending){val captured=pending;onDispose{captured?.close()}}
    Panel{
        Eyebrow("Резервная копия")
        Caption("Копия .aliva защищена отдельным паролем. Внутри — документы, полные PDF, расшифровки, обследования и задачи. Настройки входа и код распознавания не переносятся.")
        if(last>0)Caption("Защищённая копия от ${dayText(last)}")else Caption("Защищённой копии пока нет")
        Primary(if(busy)"Обрабатываем копию…" else "Сохранить резервную копию",!busy){note="";export.launch("aliva-${LocalDate.now()}.aliva")}
        OutlinedButton({note="";restore.launch(arrayOf("*/*"))},Modifier.fillMaxWidth(),enabled=!busy){Text("Восстановить из копии")}
        Caption("Можно восстановить старую копию ZIP. Такие файлы не защищены паролем.")
        if(note.isNotBlank())Text(note)
    }
    val uri=saveUri ?: readUri
    if(uri!=null){
        val saving=saveUri!=null
        var password by remember{mutableStateOf("")}
        var confirm by remember{mutableStateOf("")}
        fun cancel(){if(!busy){saveUri=null;readUri=null;note=""}}
        AlertDialog(onDismissRequest=::cancel,
            title={Text(if(saving)"Защитите копию" else "Откройте копию")},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Caption(if(saving)"Задайте отдельный пароль от 12 символов и сохраните его в надёжном месте. Без него восстановить копию нельзя." else "Введите пароль, который вы задали при создании копии.")
                SecretField(password,"Пароль копии"){password=it}
                if(saving){
                    SecretField(confirm,"Повторите пароль"){confirm=it}
                    if(confirm.isNotEmpty() && password!=confirm)Caption("Пароли не совпадают")
                }
                if(note.isNotEmpty())Text(note,color=MaterialTheme.colorScheme.error)
            }},
            confirmButton={TextButton({
                val secret=password
                note=""
                if(saving){
                    busy=true
                    scope.launch{
                        try{
                            Backups.export(c,uri,secret);last=System.currentTimeMillis()
                            note="Защищённая копия сохранена и проверена";saveUri=null
                        }catch(e:Exception){note="Копия не завершена. Проверьте свободное место и доступ к файлу."}
                        finally{busy=false}
                    }
                }else prepare(uri,secret)
            },enabled=!busy && password.isNotBlank() && (!saving || password.length>=12 && password==confirm)){Text(if(busy)"Проверяем…" else if(saving)"Сохранить" else "Открыть")}},
            dismissButton={TextButton(::cancel,enabled=!busy){Text("Отмена")}})
    }
    pending?.let{backup->
        val counts=Backups.counts(c.app().store.state.value,backup.library)
        AlertDialog(onDismissRequest={if(!busy)pending=null},title={Text("Добавить данные из копии?")},text={Text("Новых документов: ${counts.documents}. Задач: ${counts.tasks}. Обследований: ${counts.groups}.\n\nСуществующие записи сохранятся без изменений. Прошедшие напоминания повторно не включаются. Код распознавания на другом телефоне нужно настроить отдельно.")},confirmButton={TextButton({scope.launch{busy=true;try{val result=Backups.restore(c,backup);note="Восстановлено документов: ${result.documents}, задач: ${result.tasks}";pending=null}catch(e:Exception){onError("Не удалось восстановить копию. ${e.message.orEmpty()}")}finally{busy=false}}},enabled=!busy){Text(if(busy)"Восстанавливаем…" else "Восстановить")}},dismissButton={TextButton({pending=null},enabled=!busy){Text("Отмена")}})
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun ResultTaskSheet(d:Document,tasks:List<Task>,onDismiss:()->Unit,onSave:(String?,Boolean)->Unit){
    var search by remember{mutableStateOf("")};var selected by remember{mutableStateOf(d.resultForTaskId)};var complete by remember{mutableStateOf(false)}
    ModalBottomSheet(onDismissRequest=onDismiss,containerColor=Paper,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.fillMaxWidth().fillMaxHeight(.9f).imePadding().padding(24.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Heading("Результат задачи","Выберите, какое обследование Вы прошли. Связь с исходным документом задачи сохранится.")
            Field(search,"Найти задачу"){search=it}
            TextButton({selected=null;complete=false}){Text("Без связи с задачей")}
            val available=tasks.filter{it.person==d.person && it.documentId!=d.id && it.title.contains(search,true)}.sortedWith(compareBy<Task>{it.done}.thenByDescending{it.due ?: 0})
            LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)){
                items(available,key={it.id}){task->OutlinedButton({selected=task.id;complete=false},Modifier.fillMaxWidth()){
                    Text((if(selected==task.id)"✓ " else "")+task.title+" · "+task.whenText()+(if(task.done)" · выполнено" else ""))
                }}
                if(available.isEmpty())item{Caption("Подходящих задач нет. Задачу можно создать на главной или в календаре.")}
            }
            if(selected!=null && tasks.firstOrNull{it.id==selected}?.done==false)Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){Checkbox(complete,{complete=it});Text("Также отметить задачу выполненной",Modifier.weight(1f))}
            Primary("Сохранить связь"){onSave(selected,complete)}
            TextButton(onDismiss,Modifier.fillMaxWidth()){Text("Отмена")}
        }
    }
}
