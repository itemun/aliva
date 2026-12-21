package dev.aliva.app

import android.Manifest
import android.content.*
import android.net.Uri
import android.os.*
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import kotlinx.serialization.encodeToString
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.*
import java.io.File
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

val Ru=Locale("ru")
fun dayText(value:Long)=Instant.ofEpochMilli(value).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM yyyy · HH:mm",Ru))
fun isoMillis(value:String):Long?=runCatching{LocalDate.parse(value).atTime(10,0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()}.getOrNull()
fun validDate(value:String)=value.isBlank() || runCatching{LocalDate.parse(value)}.isSuccess

// Retained only across configuration changes. A fresh process always requires the password.
class AlivaSession:ViewModel(){
    var unlocked by mutableStateOf(false)
    var backgroundAt:Long?=null
    fun resume(now:Long,minutes:Int){
        backgroundAt?.let{if(now-it>=minutes*60_000L)unlocked=false}
        backgroundAt=null
    }
}
private val taskSaver=Saver<Task?,String>(
    save={task->task?.let{json.encodeToString(it)}},restore={json.decodeFromString<Task>(it)}
)
class MainActivity:androidx.fragment.app.FragmentActivity(){
    private val session by lazy{ViewModelProvider(this)[AlivaSession::class.java]}
    override fun onStop(){
        app().visible=false
        if(!isChangingConfigurations && session.unlocked)session.backgroundAt=SystemClock.elapsedRealtime()
        super.onStop()
    }
    override fun onStart(){
        app().visible=true
        session.resume(SystemClock.elapsedRealtime(),LocalAccount(this).timeout)
        super.onStart()
    }
    private var requestedTask by mutableStateOf<String?>(null)
    private var requestedDocument by mutableStateOf<String?>(null)
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        if(Build.VERSION.SDK_INT>=33)setRecentsScreenshotEnabled(false)
        else window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        requestedTask=intent.getStringExtra("taskId")
        requestedDocument=intent.getStringExtra(OcrNotifications.EXTRA)
        setContent{AlivaTheme{AlivaRoot(requestedTask=requestedTask,requestedDocument=requestedDocument)}}
    }
    override fun onResume(){
        super.onResume()
        if(app().store.ready.value)app().scope.launch{Reminders.refresh(applicationContext)}
    }
    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent)
        requestedTask=intent.getStringExtra("taskId")
        requestedDocument=intent.getStringExtra(OcrNotifications.EXTRA)
    }
    fun consumeDocumentRequest(){
        requestedDocument=null
        intent.removeExtra(OcrNotifications.EXTRA)
    }
}

@Composable fun AlivaRoot(demo:Boolean=false,initial:String="home",requestedTask:String?=null,requestedDocument:String?=null){
    val c=LocalContext.current; val store=c.app().store;val account=remember{LocalAccount(c)}
    val session=remember{ViewModelProvider(c as ComponentActivity)[AlivaSession::class.java]}
    val holder=rememberSaveableStateHolder()
    val ready by store.ready.collectAsStateWithLifecycle();val failure by store.failure.collectAsStateWithLifecycle()
    Surface(Modifier.fillMaxSize(),color=Cream){
        when{
            failure!=null->Column(Modifier.padding(28.dp).safeDrawingPadding(),verticalArrangement=Arrangement.spacedBy(14.dp)){
                Text(failure!!)
                Text("Не удаляйте Aliva и не очищайте данные приложения. Если ошибка повторится, сохраните прежнюю резервную копию и обратитесь за помощью.")
                Primary("Повторить"){c.app().openArchive()}
            }
            !ready->Column(Modifier.fillMaxSize().padding(32.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                CircularProgressIndicator();Spacer(Modifier.height(20.dp))
                Text("Открываем защищённый архив")
                Caption("При первом запуске Aliva зашифрует и проверит данные. Это может занять несколько минут.")
            }
            !session.unlocked->AccountScreen(account){session.unlocked=true}
            else->holder.SaveableStateProvider("archive"){AppScreen(demo,initial,requestedTask,requestedDocument){session.unlocked=false}}
        }
    }
}

@Composable fun Brand(){Row(verticalAlignment=Alignment.CenterVertically){Image(painterResource(R.drawable.ic_aliva),null,Modifier.size(38.dp));Text("aliva",fontFamily=Manrope,fontSize=34.sp,color=Terra,fontWeight=FontWeight.Light,letterSpacing=(-1).sp)}}
@Composable fun Primary(text:String,enabled:Boolean=true,onClick:()->Unit){Button(onClick,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=54.dp),shape=RoundedCornerShape(28.dp)){Text(text,textAlign=TextAlign.Center)}}
@Composable fun Caption(text:String){Text(text,style=MaterialTheme.typography.bodyMedium,color=Muted)}
@Composable fun Eyebrow(text:String){Text(text.uppercase(Ru),style=MaterialTheme.typography.labelMedium,color=Terra,letterSpacing=1.5.sp)}
@Composable fun Heading(title:String,subtitle:String=""){Column(verticalArrangement=Arrangement.spacedBy(8.dp)){Text(title,style=MaterialTheme.typography.headlineLarge);if(subtitle.isNotBlank())Caption(subtitle)}}
@Composable fun Panel(modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit){Surface(modifier.fillMaxWidth(),color=Paper,shape=RoundedCornerShape(20.dp),border=BorderStroke(1.dp,Line)){Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp),content=content)}}
@Composable fun Field(value:String,label:String,multi:Boolean=false,onChange:(String)->Unit){OutlinedTextField(value,onChange,label={Text(label)},modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(14.dp),singleLine=!multi,minLines=if(multi)3 else 1)}

@Composable fun AccountScreen(account:LocalAccount,onUnlock:()->Unit){
    var name by rememberSaveable{mutableStateOf(account.username)};var password by remember{mutableStateOf("")};var error by remember{mutableStateOf("")};var busy by remember{mutableStateOf(false)};val scope=rememberCoroutineScope()
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(26.dp),verticalArrangement=Arrangement.spacedBy(24.dp)){
        Brand();Spacer(Modifier.height(30.dp));Heading(if(account.exists)"С возвращением" else "Ваше пространство","Документы, планы и следующий шаг — рядом.")
        var usePin by remember{mutableStateOf(account.hasPin)}
        if(account.exists && account.biometric)BiometricButton(onUnlock)
        if(usePin){
            var pin by remember{mutableStateOf("")}
            SecretField(pin,"PIN · 6 цифр",true){pin=it}
            Primary("Войти",pin.length==6 && !busy){scope.launch{
                busy=true
                try{
                    if(withContext(Dispatchers.IO){account.verifyPin(pin)})onUnlock()
                    else error=if(account.waitSeconds>0)"Повторите через ${account.waitSeconds} с или войдите по паролю" else "Неверный PIN"
                }catch(e:Exception){error="Войдите по паролю профиля"}finally{pin="";busy=false}
            }}
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
            TextButton({usePin=false;error=""},enabled=!busy){Text("Войти по паролю")}
            return@Column
        }
        Field(name,"Логин"){name=it}
        OutlinedTextField(password,{password=it},label={Text("Пароль · минимум 8 символов")},visualTransformation=PasswordVisualTransformation(),singleLine=true,modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(14.dp))
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        Primary(if(busy)"Открываем…" else if(account.exists)"Войти" else "Создать локальный профиль",!busy && name.trim().length>=2 && password.length>=8){scope.launch{
            busy=true
            try{val ok=withContext(Dispatchers.IO){if(account.exists)account.verify(name,password)else{account.create(name,password);true}};if(ok){password="";onUnlock()}else error="Логин или пароль не совпадают"}catch(e:Exception){error="Не удалось открыть профиль"}finally{busy=false}
        }}
        if(account.hasPin)TextButton({usePin=true;password="";error=""},enabled=!busy){Text("Войти по PIN")}
        Caption("Архив зашифрован на этом телефоне. Пароль открывает приложение. Для переноса понадобится резервная копия.")
        Caption("Восстановление пароля и синхронизация пока не подключены. При удалении приложения локальные данные удалятся.")
    }
}

@Composable fun AppScreen(demo:Boolean,initial:String,requestedTask:String?,requestedDocument:String?,onLock:()->Unit){
    val c=LocalContext.current;val scope=rememberCoroutineScope();val store=c.app().store
    val actual by store.state.collectAsStateWithLifecycle();var preview by remember{mutableStateOf(demoLibrary().let{if(initial=="saved")it.copy(documents=it.documents.map{d->d.copy(reviewed=true)})else it})};val library=if(demo)preview else actual
    var tab by rememberSaveable{mutableStateOf(if(initial in listOf("home","calendar","documents"))initial else "home")}
    var planAll by rememberSaveable{mutableStateOf(false)}
    var documentId by rememberSaveable{mutableStateOf(if(initial=="review" || initial=="review-tasks" || initial=="detail" || initial=="saved")"demo-doc" else null)}
    var review by rememberSaveable{mutableStateOf(initial=="review" || initial=="review-tasks")}
    var settings by rememberSaveable{mutableStateOf(false)};var taskEditor by rememberSaveable(stateSaver=taskSaver){mutableStateOf<Task?>(if(initial=="task")Task(title="Записаться на повторный приём",due=isoMillis("2026-12-18"),remind=true,documentId="demo-doc")else null)}
    var busy by remember{mutableStateOf(false)};var error by remember{mutableStateOf<String?>(null)}
    val recognizingId=library.documents.firstOrNull{it.ocrBusy()}?.id
    var person by rememberSaveable{mutableStateOf("Я")};var cloudConfirm by rememberSaveable{mutableStateOf<String?>(null)}
    var remove by remember{mutableStateOf<Document?>(null)}
    var grouping by remember{mutableStateOf(false)};var resultLink by remember{mutableStateOf(false)};var notice by remember{mutableStateOf<String?>(null)}
    var editingPages by rememberSaveable{mutableStateOf(false)}
    var capturing by rememberSaveable{mutableStateOf(false)}
    var replacement by rememberSaveable{mutableStateOf<String?>(null)}
    var pickerTarget by rememberSaveable{mutableStateOf<String?>(null)}
    var resultId by rememberSaveable{mutableStateOf<String?>(null)}
    var attention by rememberSaveable{mutableStateOf(false)}
    var needSettings by rememberSaveable{mutableStateOf(false)}
    LaunchedEffect(notice){
        notice?.let{android.widget.Toast.makeText(c,it,android.widget.Toast.LENGTH_SHORT).show();notice=null}
    }
    var addMenu by rememberSaveable{mutableStateOf<String?>(null)}
    val tabs=rememberSaveableStateHolder()
    var duplicate by remember{mutableStateOf<DuplicateQuestion?>(null)}
    var blockedReminder by rememberSaveable{mutableStateOf(false)}
    var viewer by rememberSaveable{mutableStateOf<Int?>(null)}
    val notifications=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){
        blockedReminder=!it || !Reminders.allowed(c)
    }
    fun checkReminders(tasks:List<Task>){
        if(tasks.none{it.remind && !it.done} || Reminders.allowed(c))return
        if(Build.VERSION.SDK_INT>=33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        else blockedReminder=true
    }
    fun runAction(block:suspend ()->Unit){scope.launch{busy=true;try{block()}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message ?: "Не удалось выполнить действие"}finally{busy=false}}}
    fun closeIfEmptyDraft(id:String){
        val d=store.state.value.documents.firstOrNull{it.id==id} ?: return
        if(d.draft && !d.hasDraftContent())runAction{
            if(store.discardEmptyDraft(id) && documentId==id){editingPages=false;documentId=null}
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        val target=pickerTarget
        pickerTarget=null
        if(target!=null && uris.isEmpty())closeIfEmptyDraft(target)
        if(target!=null && uris.isNotEmpty())runAction{
            var failures=0;var reason=""
            for(uri in uris)try{
                try{store.addPages(target,uri)}catch(match:DuplicateOriginal){
                    val answer=CompletableDeferred<DuplicateChoice>()
                    duplicate=DuplicateQuestion(match.existing,answer,uris.size==1)
                    val action=try{answer.await()}finally{duplicate=null}
                    when(action){
                        DuplicateChoice.ADD->store.addPages(target,uri,approvedDuplicate=match.digest)
                        DuplicateChoice.OPEN->{
                            store.discardEmptyDraft(target)
                            documentId=match.existing.id;editingPages=match.existing.draft;tab="documents"
                        }
                        DuplicateChoice.SKIP->Unit
                    }
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){failures++;reason=e.message.orEmpty()}
            if(documentId==target && store.discardEmptyDraft(target)){
                editingPages=false;documentId=null
            }
            if(failures>0)error="Не добавлено файлов: $failures. $reason."+
                if(store.state.value.documents.any{it.id==target && it.pages.isNotEmpty()})" Остальные страницы сохранены." else ""
        }
    }
    fun chooseFiles(id:String){
        pickerTarget=id
        try{picker.launch(arrayOf("application/pdf","image/jpeg","image/png","image/webp"))}
        catch(e:ActivityNotFoundException){
            pickerTarget=null;closeIfEmptyDraft(id)
            error="Не удалось открыть файлы. Попробуйте сделать фото."
        }
    }
    fun beginDocument(photo:Boolean,owner:String="Я",resultFor:String?=null){
        addMenu=null;notice=null
        if(demo){documentId="demo-doc";editingPages=true;return}
        runAction{val d=store.createDraft(owner,resultFor);documentId=d.id;review=false;editingPages=true;if(photo){replacement=null;capturing=true}else chooseFiles(d.id)}
    }
    var handledTask by rememberSaveable{mutableStateOf<String?>(null)}
    LaunchedEffect(requestedTask){if(requestedTask!=null && requestedTask!=handledTask){
        taskEditor=library.tasks.firstOrNull{it.id==requestedTask};handledTask=requestedTask
    }}
    LaunchedEffect(requestedDocument){
        if(requestedDocument!=null && !demo){
            (c as? MainActivity)?.consumeDocumentRequest()
            when{
                library.documents.none{it.id==requestedDocument}->notice="Документ уже удалён."
                editingPages || capturing || review || taskEditor!=null || busy || viewer!=null || cloudConfirm!=null || settings ->
                    notice="Распознавание завершено. Результат доступен в документах."
                else->{tab="documents";attention=false;documentId=requestedDocument}
            }
        }
    }
    val current=library.documents.firstOrNull{it.id==documentId}
    if(capturing && current!=null){CapturePages(current,replacement,onFiles={capturing=false;replacement=null;chooseFiles(current.id)},onDone={capturing=false;replacement=null;closeIfEmptyDraft(current.id)},onSaved={},onError={error=it;android.widget.Toast.makeText(c,it,android.widget.Toast.LENGTH_LONG).show()});return}
    BackHandler(enabled=taskEditor==null && !editingPages && (settings || current!=null || attention)){when{
        settings->settings=false
        review->review=false
        current!=null->documentId=null
        else->{attention=false;tab="home"}
    }}
    val pageScroll=rememberScrollState()
    LaunchedEffect(tab,documentId,settings,review,editingPages,current?.ocrJobId){pageScroll.scrollTo(0)}
    Scaffold(containerColor=Cream,topBar={
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal=20.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
            Brand()
            if(demo)Text("МАКЕТ",style=MaterialTheme.typography.labelMedium,color=Muted)
            if(!review && !editingPages)IconButton(onClick={settings=!settings}){Icon(Icons.Outlined.PersonOutline,"Профиль и настройки",tint=Terra)}
        }
    },bottomBar={if(!settings && !review && !editingPages && taskEditor==null){NavigationBar(containerColor=Paper,tonalElevation=0.dp){
        listOf(Triple("calendar","Календарь",Icons.Outlined.CalendarMonth),Triple("home","Главная",Icons.Outlined.AddCircleOutline),Triple("documents","Документы",Icons.Outlined.FolderOpen)).forEach{(key,title,icon)->
            val active=if(current!=null)key=="documents" else tab==key
            NavigationBarItem(selected=active,onClick={if(key=="calendar" && tab!=key)planAll=false;tab=key;attention=false;documentId=null;review=false;notice=null;editingPages=false},icon={
                if(key=="home")Image(painterResource(R.drawable.ic_sprout),"Главная",Modifier.size(44.dp)) else Icon(icon,title)
            },label=if(key=="home")null else ({Text(title)}),colors=NavigationBarItemDefaults.colors(indicatorColor=Soft,selectedIconColor=Terra,selectedTextColor=Terra))
        }
    }}}){padding->
        val libraryVisible=!settings && current==null && tab=="documents"
        Column(Modifier.padding(padding).fillMaxSize().imePadding().then(if(libraryVisible || (!settings && current==null && tab=="calendar") || (editingPages && current!=null && !settings))Modifier else Modifier.verticalScroll(pageScroll)).padding(horizontal=24.dp).padding(bottom=24.dp),verticalArrangement=Arrangement.spacedBy(22.dp)){
            if(busy && recognizingId==null)Caption("Сохраняем изменения…")
            when{
                settings->SettingsScreen(onBack={settings=false},onLock=onLock,onError={error=it})
                current!=null && editingPages->PageEditor(current,library.documents.map{it.person}+library.tasks.map{it.person},busy,onBack={editingPages=false;documentId=null},onPhoto={id->replacement=id;capturing=true},onFiles={chooseFiles(current.id)},onOpen={viewer=it},onMove={id,delta->runAction{store.movePage(current.id,id,delta)}},onRemove={id->runAction{store.removePage(current.id,id)}},onSave={owner,name,recognize->runAction{
                    store.finishDraft(current.id,owner,name);editingPages=false;tab="documents";val saved=store.state.value.documents.first{it.id==current.id};if(recognize)cloudConfirm=saved.id
                    notice=when{
                        current.pendingResult!=null && saved.resultForTaskId!=null->"Результат сохранён в задаче"
                        current.pendingResult!=null->"Документ сохранён отдельно. Проверьте владельца и задачу."
                        else->"Документ сохранён"
                    }
                }},onDelete={remove=current})
                current!=null && review->ReviewScreen(current,links=library.ownerLinks(current),people=library.documents.map{it.person}+library.tasks.map{it.person},showTasksInitially=initial=="review-tasks",saving=busy,onBack={review=false},onOriginal={viewer=0},onConfirm={title,date,p,category,tasks,choice,links->
                    if(demo){preview=preview.copy(documents=preview.documents.map{if(it.id==current.id)it.copy(name=title,date=date,person=p,category=category,reviewed=true)else it},tasks=preview.tasks+tasks);review=false;notice="Документ сохранён"}
                    else runAction{val count=store.confirm(current.id,title,date,p,category,tasks,choice,links)
                        review=false;checkReminders(tasks)
                        notice=if(count<tasks.size)"Добавлено задач: $count. Уже в плане: "+(tasks.size-count) else if(current.reviewed)"Изменения сохранены" else if(count==0)"Документ сохранён. Рекомендации можно добавить в план позже." else "Документ сохранён. Добавлено задач: $count"}
                })
                current!=null->key(current.id){DocumentScreen(current,library,editable=!demo,onMore={addMenu=current.person},onSettings={settings=true},recognizing=current.ocrBusy(),onCancelRecognition={runAction{RecognitionWork.cancel(c,current)}},onResult={resultLink=true},onBack={documentId=null},onOpen={viewer=0},onPages={editingPages=true},onSourcePage={viewer=it-1},onRecognize={if(demo){review=true}else cloudConfirm=current.id},onReview={review=true},onTask={taskEditor=it},onSuggestion={s->taskEditor=library.taskForSuggestion(current.id,s) ?: Task(title=s.title,person=current.person,documentId=current.id,due=isoMillis(s.date.orEmpty()),dateOnly=true,evidence=s.evidence,suggestionId=s.key())},onGroup={grouping=true},onSibling={documentId=it.id;editingPages=it.draft;notice=null},onDelete={remove=current})}
                tab=="home"->HomeScreen(library,onAttention={attention=true;tab="documents"},onPhoto={beginDocument(true)},onFile={beginDocument(false)},onTask={taskEditor=Task(title="",person="Я",dateOnly=true)},onNext={taskEditor=it},onPlan={planAll=true;tab="calendar"},onOpen={documentId=it.id;tab="documents";editingPages=it.draft;review=false;notice=null})
                tab=="documents"->tabs.SaveableStateProvider(if(attention)"attention" else "documents"){
                    DocumentsScreen(library.documents,groups=library.groups,attention=attention,onBack={attention=false;tab="home"},onAdd={addMenu=it},onOpen={documentId=it.id;review=false;editingPages=it.draft;notice=null})
                }
                else->CalendarScreen(library.tasks,planAll,{planAll=it},onAdd={day->taskEditor=Task(title="",person=person,due=day?.let{isoMillis(it.toString())},dateOnly=true)},onEdit={taskEditor=it},onResult={resultId=it.id},onToggle={t->
                    if(!busy)runAction{
                        if(demo)preview=preview.toggleCompletion(t.id,!t.done,System.currentTimeMillis())
                        else store.setCompleted(t.id,!t.done)
                        if(!t.done && library.documents.none{it.resultForTaskId==t.id})resultId=t.id
                    }
                })
            }
        }
    }
    if(taskEditor!=null)TaskSheet(taskEditor!!,library.documents,onResultOpen={doc->taskEditor=null;documentId=doc.id;tab="documents";review=false;editingPages=false},existing=library.tasks.any{it.id==taskEditor!!.id},people=library.documents.map{it.person}+library.tasks.map{it.person},onDismiss={taskEditor=null},onSave={task->
        if(demo){preview=preview.copy(tasks=preview.tasks.filterNot{it.id==task.id}+task);taskEditor=null;if(documentId==null)tab="calendar"}else runAction{store.saveTask(task);taskEditor=null;review=false;if(documentId==null){planAll=true;tab="calendar"};checkReminders(listOf(task))}
    },onDelete={task->if(demo){preview=preview.copy(tasks=preview.tasks.filterNot{it.id==task.id});taskEditor=null}else runAction{store.deleteTask(task);taskEditor=null}})
    if(grouping && current!=null)DocumentGroupDialog(current,library,onDismiss={grouping=false},onSave={id,name,date,ids->
        if(demo){val group=ExamGroup(id=id ?: java.util.UUID.randomUUID().toString(),name=name,person=current.person,date=date);preview=preview.copy(groups=preview.groups.filterNot{it.id==group.id}+group,documents=preview.documents.map{if(it.id in ids)it.copy(groupId=group.id)else if(it.groupId==group.id)it.copy(groupId=null)else it});grouping=false}
        else runAction{store.saveGroup(id,name,current.person,date,ids);grouping=false}
    },onRemove={if(demo){preview=preview.copy(documents=preview.documents.map{if(it.id==current.id)it.copy(groupId=null)else it});grouping=false}else runAction{store.ungroup(current.id);grouping=false}})
    duplicate?.let{DuplicateDialog(it)}
    if(blockedReminder)NotificationWarning{blockedReminder=false}
    addMenu?.let{owner->AlertDialog(onDismissRequest={addMenu=null},title={Text("Добавить документ")},text={Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
        Primary("Сделать фото"){beginDocument(true,owner)}
        Caption("Добавьте страницы одного документа. Самостоятельные заключения сохраняйте отдельно; затем их можно объединить в обследование.")
        OutlinedButton({beginDocument(false,owner)},Modifier.fillMaxWidth()){Text("Выбрать страницы: фото или PDF")}
    }},confirmButton={TextButton({addMenu=null}){Text("Отмена")}})}
    library.tasks.firstOrNull{it.id==resultId && it.done}?.let{task->
        ResultPrompt(task,library.documents,later={resultId=null},
            create={photo->resultId=null;beginDocument(photo,task.person,task.id)},
            open={doc->resultId=null;tab="documents";attention=false;documentId=doc.id},
            link={doc->
                resultId=null
                if(demo)preview=preview.copy(documents=preview.documents.map{if(it.id==doc.id)it.copy(resultForTaskId=task.id)else it})
                else runAction{store.linkResult(doc.id,task.id,false,onlyFree=true);notice="Результат добавлен"}
            })
    }
    if(needSettings)AlertDialog(onDismissRequest={needSettings=false},title={Text("Подключите распознавание")},
        text={Text("Документ сохранён. Укажите код доступа в профиле и вернитесь к документу.")},
        confirmButton={TextButton({needSettings=false;settings=true}){Text("Открыть настройки")}},
        dismissButton={TextButton({needSettings=false}){Text("Позже")}})
    if(viewer!=null && current!=null)PagesViewer(current,viewer!!){viewer=null}
    current?.takeIf{it.id==cloudConfirm && !it.ocrBusy()}?.let{doc->
        RecognitionSelection(doc,onClose={cloudConfirm=null}){selection->
            cloudConfirm=null
            if(selection.isNotEmpty() && !Recognition(c).configured)needSettings=true
            else runAction{RecognitionWork.enqueue(c,doc,selection)}
        }
    }
    remove?.let{doc->AlertDialog(onDismissRequest={remove=null},title={Text("Удалить документ?")},text={Text("Оригинал и распознанные данные будут удалены с телефона. Связанные задачи останутся без вложения.")},confirmButton={TextButton({remove=null;if(demo)documentId=null else runAction{RecognitionWork.cancel(c,doc);store.deleteDocument(doc);documentId=null;editingPages=false}}){Text("Удалить")}},dismissButton={TextButton({remove=null}){Text("Отмена")}})}
    if(resultLink && current!=null)ResultTaskSheet(current,library.tasks,onDismiss={resultLink=false},onSave={id,complete->
        if(demo){preview=preview.copy(documents=preview.documents.map{if(it.id==current.id)it.copy(resultForTaskId=id)else it},tasks=preview.tasks.map{if(it.id==id && complete)it.copy(done=true)else it});resultLink=false}
        else runAction{store.linkResult(current.id,id,complete);resultLink=false;notice="Связь с задачей сохранена"}
    })
    error?.let{message->AlertDialog(onDismissRequest={error=null},title={Text("Не удалось выполнить действие")},text={Text(message)},confirmButton={TextButton({error=null}){Text("Понятно")}})}

}

@Composable fun HomeScreen(library:Library,onAttention:()->Unit,onPhoto:()->Unit,onFile:()->Unit,onTask:()->Unit,onNext:(Task)->Unit,onPlan:()->Unit,onOpen:(Document)->Unit){
    Column(verticalArrangement=Arrangement.spacedBy(2.dp)){
        Text("Забота о себе",style=MaterialTheme.typography.headlineMedium)
        Text("шаг за шагом",fontFamily=Editorial,fontStyle=FontStyle.Italic,fontSize=34.sp,lineHeight=36.sp,color=Terra)
    }
    val open=library.tasks.filter{!it.done}
    val now=System.currentTimeMillis();val today=LocalDate.now()
    fun overdue(t:Task)=t.due?.let{if(t.dateOnly)Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate()<today else it<now} ?: false
    val late=open.filter{overdue(it)}.minByOrNull{it.due!!}
    val next=open.filter{it.due!=null && !overdue(it)}.minByOrNull{it.due!!}
    val unplanned=open.firstOrNull{it.due==null}
    val hint=when{
        library.documents.any{it.ocrBusy()}->"Распознаём документы. Можно продолжать работу."
        library.documents.any{it.status().attention}->"Есть документы для проверки."
        late!=null->"Проверьте задачи, у которых прошёл срок."
        next!=null->"Ближайшая задача · "+next.whenText()
        unplanned!=null->"Есть задачи без даты. Выберите удобный день."
        library.documents.isEmpty()->"Сделайте фото или выберите документ из файлов."
        else->"Все документы сохранены. Открытых задач нет."
    }
    Text(hint,Modifier.heightIn(min=46.dp),style=MaterialTheme.typography.bodyMedium,color=Muted)
    Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center){
        Box(Modifier.size(168.dp).border(1.dp,Line,CircleShape),contentAlignment=Alignment.Center){
            Box(Modifier.size(152.dp).border(1.dp,Line,CircleShape),contentAlignment=Alignment.Center){
                Button(onPhoto,modifier=Modifier.size(136.dp),shape=CircleShape,contentPadding=PaddingValues(0.dp)){
                    Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(8.dp)){Icon(Icons.Outlined.PhotoCamera,null,Modifier.size(32.dp));Text("Фото")}
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val stack=maxWidth.value < 282*androidx.compose.ui.platform.LocalDensity.current.fontScale
        @Composable fun actions(modifier:Modifier){
            OutlinedButton(onFile,modifier.heightIn(min=48.dp)){Icon(Icons.Outlined.UploadFile,null,Modifier.size(18.dp));Spacer(Modifier.width(6.dp));Text("Из файлов")}
            OutlinedButton(onTask,modifier.heightIn(min=48.dp)){Icon(Icons.Outlined.Add,null,Modifier.size(18.dp));Spacer(Modifier.width(6.dp));Text("Задача")}
        }
        if(stack)Column(verticalArrangement=Arrangement.spacedBy(8.dp)){actions(Modifier.fillMaxWidth())}
        else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)){actions(Modifier.weight(1f))}
    }
    HomeDocuments(library.documents,onOpen,onAttention)
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){Icon(Icons.Outlined.PhoneAndroid,null,Modifier.size(16.dp),tint=Muted);Text("Документы хранятся на этом телефоне",style=MaterialTheme.typography.bodySmall,color=Muted)}
    val permissions=reminderPermissions()
    val context=LocalContext.current
    if(!permissions.first && open.any{it.nextAlarm()!=null})Panel{
        Text("Напоминания не сработают. Уведомления отключены.")
        TextButton({context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,context.packageName))}){Text("Открыть настройки")}
    }
    if(open.isNotEmpty())Panel{
        listOf("Просрочено" to late,"Ближайшее" to next,"Нужно запланировать" to unplanned).forEach{(label,task)->if(task!=null){
            Column(Modifier.fillMaxWidth().clickable{onNext(task)}.padding(vertical=8.dp)){
                Eyebrow(label);Text(task.title,style=MaterialTheme.typography.titleMedium,maxLines=2,overflow=TextOverflow.Ellipsis);Caption("${task.person} · ${task.whenText()}")
            }
        }}
        TextButton(onPlan){Text("Все задачи · ${open.size}")}
    }
}

@Composable fun Tag(text:String){Surface(color=Soft,shape=RoundedCornerShape(7.dp)){Text(text,Modifier.padding(horizontal=9.dp,vertical=5.dp),style=MaterialTheme.typography.bodySmall,color=Terra)}}
@Composable fun BackLink(onBack:()->Unit){TextButton(onBack,contentPadding=PaddingValues(0.dp)){Icon(Icons.Outlined.ArrowBack,null,Modifier.size(18.dp));Spacer(Modifier.width(8.dp));Text("Назад")}}
@Composable fun DocumentScreen(d:Document,library:Library,editable:Boolean,onMore:()->Unit,onSettings:()->Unit,recognizing:Boolean=false,onBack:()->Unit,onOpen:()->Unit,onPages:()->Unit,onSourcePage:(Int)->Unit,onRecognize:()->Unit,onCancelRecognition:()->Unit,onResult:()->Unit,onReview:()->Unit,onTask:(Task)->Unit,onSuggestion:(SuggestedTask)->Unit,onGroup:()->Unit,onSibling:(Document)->Unit,onDelete:()->Unit){
    var menu by remember{mutableStateOf(false)}
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
        BackLink(onBack)
        Box{IconButton({menu=true}){Icon(Icons.Outlined.MoreVert,"Действия с документом",tint=Terra)}
            DropdownMenu(menu,{menu=false}){
                DropdownMenuItem(text={Text("Документы обследования")},onClick={menu=false;onGroup()},enabled=d.groupId!=null || library.documents.count{it.person==d.person && !it.draft}>1)
                DropdownMenuItem(text={Text("Удалить документ")},onClick={menu=false;onDelete()},leadingIcon={Icon(Icons.Outlined.DeleteOutline,null)})
            }
        }
    }
    val metadata:@Composable ()->Unit={
        if(d.reviewed || d.metadataConfirmed){Tag(d.category)}
        TextButton(onReview){Icon(Icons.Outlined.Edit,null,Modifier.size(18.dp));Spacer(Modifier.width(6.dp));Text("Редактировать документ")}
        if(!d.reviewed && !d.metadataConfirmed && d.extraction!=null)Tag("Название и дата ещё не подтверждены")
    }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text(d.displayName(),style=MaterialTheme.typography.headlineMedium)
        Caption("${d.person} · ${d.dateLabel()}")
        if(!recognizing)metadata()
    }
    if(!recognizing){
        OriginalCard(d,onOpen)
        TextButton(onPages){Text("Изменить страницы")}
    }
    if(recognizing || d.ocrState=="failed")Panel{
        val progress=d.ocr
        ProgressLine(d,detail=true)
        if(d.ocrError.isNotBlank()){
            Text(d.ocrError)
            if(!recognizing && (d.ocrError.contains("сним") || d.ocrError.contains("оригинал")))
                TextButton(onPages){Text("Проверить и переснять страницы")}
        }
        if(progress!=null){
            if(progress.done.isNotEmpty()){
                var show by remember(d.id){mutableStateOf(false)}
                TextButton({show=!show}){Text(if(show)"Скрыть текст" else "Текст готовых страниц")}
                if(show)RecognitionText(progress.upgraded().done.map{it.pages.single()},"")
            }
        }
        if(recognizing){
            if(OcrNotifications.enabled(LocalContext.current))Caption("Можно свернуть Aliva. Когда всё будет готово, придёт уведомление.")
            else Caption("Можно закрыть экран. Прогресс сохраняется на телефоне.")
            TextButton(onCancelRecognition){Text("Остановить распознавание")}
        }else{
            if(d.ocrError.contains("код доступа") || d.ocrError.contains("настройках"))
                TextButton(onSettings){Text("Настроить распознавание")}
            if(progress!=null && progress.pending.isNotEmpty())
                Caption("Осталось страниц: "+progress.pending.size+". Готовые повторно отправлять не нужно.")
            TextButton(onRecognize){Text(if(progress==null)"Повторить распознавание" else "Продолжить распознавание")}
        }
        if(d.extraction!=null)Caption("Ниже — результат предыдущего распознавания.")
    }
    if(recognizing){
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){metadata()}
        OriginalCard(d,onOpen)
    }
    when{
        recognizing || d.ocrState=="failed"->{}
        d.stale()->{Caption("Страницы изменились. Ниже — прежний результат распознавания. Созданные задачи сохранены.");Primary("Обновить распознавание",onClick=onRecognize)}
        d.extraction==null->{Primary("Распознать документ",onClick=onRecognize);Caption("Aliva предложит название, дату и задачи из рекомендаций в документе.")}
        else->{
            if(editable)ReadingChecks(d,onTask)
            Eyebrow(if(d.reviewed)"Реквизиты подтверждены" else "Проверьте распознанные данные")
            if(d.extraction.summary.isNotBlank()){
                val summary=d.extraction.summary
                var expanded by remember(summary){mutableStateOf(false)}
                if(summary.length<=3000)Text(summary,style=MaterialTheme.typography.bodyMedium)
                else{
                    if(expanded)RecognitionText(emptyList(),summary)
                    else Text(summary.take(450).trimEnd()+"…",style=MaterialTheme.typography.bodyMedium)
                    TextButton({expanded=!expanded}){Text(if(expanded)"Свернуть сводку" else "Показать всю сводку")}
                }
            }
            val count=documentPageCount(d)
            if(count!=null && d.extraction.pages.size in 1 until count)
                Caption("Распознано страниц: ${d.extraction.pages.size} из $count")
            if(d.extraction.pages.none{d.needsReview(it)})
                TextButton(onRecognize){Text("Выбрать страницы для распознавания")}
            if(!d.reviewed)Primary("Проверить данные",onClick=onReview)
        }
    }
    d.extraction?.let{e->
        if(!recognizing && d.ocrState!="failed" && e.pages.any{d.needsReview(it)})Panel{
            if(e.pages.any{it.review==null && d.needsReview(it)}){
                Text("Распознано не полностью",color=Terra)
                Caption("Проверьте страницы: "+e.pages.filter{it.review==null && d.needsReview(it)}.joinToString{it.page.toString()})
            }
            TextButton(onPages){Text("Проверить или переснять страницы")}
            TextButton(onRecognize,enabled=!recognizing){Text("Выбрать страницы для распознавания")}
        }
        TranscriptPanel(d,editable)
        if(d.reviewed && !d.stale() && !recognizing){
            Eyebrow("Рекомендации из документа")
            val allowed=e.allowedSuggestions()
            if(allowed.isEmpty())Caption(if(e.pages.any{it.review!=null})"На страницах для сверки задачи вводятся вручную." else "Явных рекомендаций с задачами не найдено.")
            allowed.separateVisits().distinctBy{it.key()}.forEach{s->
                val linked=library.taskForSuggestion(d.id,s)
                Panel{
                    Text(s.title,style=MaterialTheme.typography.titleMedium)
                    s.date?.let{Caption(readableDate(it))}
                    Caption("Из документа: «${s.evidence}»")
                    s.sourcePage?.let{page->TextButton({onSourcePage(page)}){Text("Страница $page")}}
                    if(linked!=null){Tag(if(linked.done)"Выполнено" else "Добавлено в план");TextButton({onTask(linked)}){Text("Открыть задачу")}}
                    else OutlinedButton({onSuggestion(s)},Modifier.fillMaxWidth()){Text("Добавить в план")}
                }
            }
        }
    }
    OutlinedButton(onMore,Modifier.fillMaxWidth()){Icon(Icons.Outlined.Add,null);Text("Добавить следующий документ")}
    Panel{
        Eyebrow("Результат задачи")
        val resultTask=library.tasks.firstOrNull{it.id==d.resultForTaskId}
        if(resultTask!=null){Text(resultTask.title);TextButton({onTask(resultTask)}){Text("Открыть задачу")};TextButton(onResult){Text("Изменить связь")}}
        else{Caption("Если это результат запланированного обследования, свяжите его с задачей.");TextButton(onResult){Text("Связать с задачей")}}
    }
    val group=library.groups.firstOrNull{it.id==d.groupId}
    Panel{
        Eyebrow("Документы обследования")
        if(group==null){
            Caption("Здесь можно связать отдельные документы: например, заключение и анализы.")
            if(library.documents.count{it.person==d.person && !it.draft}>1)OutlinedButton(onGroup,Modifier.fillMaxWidth()){Text("Объединить в обследование")}
            else Caption("Для группы добавьте ещё один документ. Листы этого документа доступны в «Изменить страницы».")
        }
        else{
            Text(group.name,style=MaterialTheme.typography.titleMedium)
            if(group.date.isNotBlank())Caption(readableDate(group.date))
            library.documents.filter{it.groupId==group.id}.forEach{doc->
                if(doc.id==d.id)Caption("${doc.displayName()} · открыт") else TextButton({onSibling(doc)}){Icon(Icons.Outlined.Description,null,Modifier.size(18.dp));Spacer(Modifier.width(6.dp));Text(doc.displayName())}
            }
            TextButton(onGroup){Text("Изменить состав")}
        }
    }
}

@Composable fun ReviewScreen(d:Document,links:OwnerLinks,people:List<String> = emptyList(),showTasksInitially:Boolean=false,saving:Boolean=false,onBack:()->Unit,onOriginal:()->Unit,onConfirm:(String,String,String,String,List<Task>,OwnerChoice?,OwnerLinks?)->Unit){
    val extracted=remember(d.extraction,d.revision,d.ocrState){d.extraction?.let{
        it.copy(tasks=if(d.stale() || d.ocrBusy())emptyList() else it.allowedSuggestions().separateVisits())
    } ?: Extraction()}
    var title by rememberSaveable(d.id){mutableStateOf(if(d.reviewed || d.metadataConfirmed || d.extraction==null)d.name else extracted.title.ifBlank{d.name})}
    var date by rememberSaveable(d.id){mutableStateOf(if(d.reviewed || d.metadataConfirmed || d.extraction==null)d.date else extracted.date ?: d.date)}
    var person by rememberSaveable(d.id){mutableStateOf(d.person)}
    var category by rememberSaveable(d.id){mutableStateOf(if(d.reviewed || d.metadataConfirmed || d.extraction==null)d.category else extracted.category)}
    var pending by remember(d.id){mutableStateOf<List<Task>?>(null)}
    fun save(items:List<Task>,choice:OwnerChoice?=null){
        if(person.trim()!=d.person && links.connected && choice==null){pending=items;return}
        pending=null
        onConfirm(title.trim(),date.trim(),person.trim(),category.trim(),items,choice,links)
    }
    pending?.let{items->OwnerDialog(d.person,person,links,{pending=null}){save(items,it)}}
    var step by rememberSaveable(d.id){mutableStateOf(if(showTasksInitially && !d.reviewed)1 else 0)}
    var text by rememberSaveable(d.id){mutableStateOf(false)}
    val selected=rememberSaveable(d.id,saver=selectionSaver<Boolean>()){mutableStateMapOf<Int,Boolean>()}
    val titles=rememberSaveable(d.id,saver=selectionSaver<String>()){mutableStateMapOf<Int,String>()}
    val schedules=rememberSaveable(d.id,saver=selectionSaver<String>()){mutableStateMapOf<Int,String>()}
    var editing by rememberSaveable(d.id){mutableStateOf<Int?>(null)}
    var expandedEvidence by rememberSaveable(d.id){mutableStateOf<Int?>(null)}
    val initialTitle=if(d.reviewed || d.metadataConfirmed || d.extraction==null)d.name else extracted.title.ifBlank{d.name}
    val initialDate=if(d.reviewed || d.metadataConfirmed || d.extraction==null)d.date else extracted.date ?: d.date
    val initialCategory=if(d.reviewed || d.metadataConfirmed || d.extraction==null)d.category else extracted.category
    var discard by remember{mutableStateOf(false)}
    val dirty=title!=initialTitle || date!=initialDate || person!=d.person || category!=initialCategory || selected.values.any{it} || titles.isNotEmpty() || schedules.isNotEmpty()
    fun leave(){if(step==1)step=0 else if(dirty)discard=true else onBack()}
    BackHandler{leave()}
    BackLink{leave()}
    if(discard)AlertDialog(onDismissRequest={discard=false},title={Text("Не сохранять изменения?")},text={Text("Правки документа и выбор задач ещё не сохранены.")},confirmButton={TextButton(onBack){Text("Не сохранять")}},dismissButton={TextButton({discard=false}){Text("Продолжить редактирование")}})
    if(!d.reviewed && d.extraction!=null)Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
        FilterChip(step==0,{step=0},label={Text("1. Данные")})
        FilterChip(step==1,{if(validDate(date) && title.isNotBlank())step=1},label={Text("2. Задачи")})
    }
    if(step==0){
        Heading(if(d.reviewed || d.extraction==null)"Редактировать документ" else "Всё верно?",if(d.reviewed || d.extraction==null)"Измените название, дату или владельца документа." else "Сверьте распознанные данные с оригиналом.")
        OutlinedButton(onOriginal,Modifier.fillMaxWidth()){Icon(Icons.Outlined.Description,null,Modifier.size(18.dp));Spacer(Modifier.width(8.dp));Text("Открыть оригинал")}
        Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
            Field(title,"Название документа"){title=it}
            DateControl(date,"Дата исследования"){date=it}
            PersonControl(person,people){person=it}
            CategoryControl(category){category=it}
        }
        if(d.metadataConfirmed && !d.reviewed && d.extraction!=null && (extracted.title!=title || extracted.date.orEmpty()!=date || extracted.category!=category))Panel{
            Text("Новые предложения распознавания")
            Caption("${extracted.title} · ${extracted.date?.let{readableDate(it)} ?: "дата не найдена"} · ${extracted.category}")
            Caption("Ваши реквизиты сохранены. Применяйте предложения только после проверки.")
            TextButton({title=extracted.title.ifBlank{title};date=extracted.date ?: date;category=extracted.category}){Text("Применить предложенные реквизиты")}
        }
        if(!validDate(date))Text("Проверьте дату: нужен формат ГГГГ-ММ-ДД",color=MaterialTheme.colorScheme.error)
        if(d.extraction!=null)TextButton({text=!text}){Text(if(text)"Скрыть распознанный текст" else "Посмотреть распознанный текст")}
        if(text)RecognitionText(d.transcript().map{PageText(it.number,it.text)},extracted.text)
        Primary(if(d.reviewed || d.extraction==null)"Сохранить изменения" else "Дальше: рекомендации →",!saving && title.isNotBlank() && person.isNotBlank() && validDate(date)){if(d.reviewed || d.extraction==null)save(emptyList())else step=1}
        Caption("Оригинал уже сохранён на телефоне.")
    }else{
        Heading("Что добавим в план?","Выберите задачи, которые хотите добавить. Дату можно указать позже.")
        if(extracted.pages.any{it.review!=null})Panel{
            Text("Страницы для сверки",style=MaterialTheme.typography.titleMedium)
            Caption("По сомнительным или рукописным записям задач нет. Сохраните документ и сверьте эти страницы с оригиналом в его карточке.")
        }else if(extracted.tasks.isEmpty())Panel{Text("Явных рекомендаций с задачами не найдено");Caption("Позже Вы сможете добавить задачу вручную.")}
        val plans=extracted.tasks.mapIndexed{i,t->
            schedules[i]?.let{json.decodeFromString<Task>(it)}
                ?: Task(id="suggestion-$i",title="",due=isoMillis(t.date.orEmpty()),dateOnly=true)
        }
        extracted.tasks.forEachIndexed{i,t->Panel{
            val plan=plans[i]
            Row(verticalAlignment=Alignment.Top){
                Checkbox(selected[i]==true,{selected[i]=it},enabled=!d.reviewed)
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)){
                    Text(titles[i] ?: t.title,style=MaterialTheme.typography.titleMedium)
                    Caption(plan.whenText())
                    if(plan.remind)Caption(plan.leads.joinToString{leadLabel(it)})
                    if(plan.repeatUnit!=RepeatUnit.NONE)Caption(plan.repeatLabel())
                }
                if(!d.reviewed)IconButton({editing=if(editing==i)null else i}){Icon(Icons.Outlined.Edit,"Изменить задачу",tint=Terra)}
            }
            Text("Из документа: «${t.evidence}»",modifier=Modifier.clickable{expandedEvidence=if(expandedEvidence==i)null else i},style=MaterialTheme.typography.bodySmall,color=Muted,maxLines=if(expandedEvidence==i)Int.MAX_VALUE else 2,overflow=TextOverflow.Ellipsis)
            if(editing==i){
                Field(titles[i] ?: t.title,"Название задачи"){titles[i]=it}
                ScheduleControls(plan){schedules[i]=json.encodeToString(it);selected[i]=true}
                TextButton({editing=null}){Text("Готово")}
            }else if(!d.reviewed)TextButton({editing=i;selected[i]=true}){Text("Срок и напоминания")}
        }}
        if(extracted.summary.isNotBlank()){
            Eyebrow("Кратко из документа")
            Text(extracted.summary,style=MaterialTheme.typography.bodyMedium)
        }
        val chosen=extracted.tasks.indices.filter{selected[it]==true && !d.reviewed}
        val problem=chosen.firstNotNullOfOrNull{i->
            if((titles[i] ?: extracted.tasks[i].title).isBlank())"Укажите название задачи"
            else runCatching{plans[i].validatePlan(System.currentTimeMillis())}.exceptionOrNull()?.let{
                extracted.tasks[i].title+" · "+it.message
            }
        }
        if(problem!=null)Text(problem,color=MaterialTheme.colorScheme.error)
        val count=chosen.size
        Primary(if(count==0)"Сохранить документ" else "Сохранить и добавить выбранные — $count",problem==null && !saving){
            save(chosen.map{i->
                val t=extracted.tasks[i]
                plans[i].copy(id=java.util.UUID.randomUUID().toString(),title=(titles[i] ?: t.title).trim(),
                    person=person.trim(),documentId=d.id,evidence=t.evidence,suggestionId=t.key())
            })
        }
    }
}

@Composable fun CalendarScreen(tasks:List<Task>,allDates:Boolean,setAllDates:(Boolean)->Unit,onAdd:(LocalDate?)->Unit,onEdit:(Task)->Unit,onResult:(Task)->Unit,onToggle:(Task)->Unit){
    var month by rememberSaveable{mutableStateOf(YearMonth.now())}
    var selected by rememberSaveable{mutableStateOf<LocalDate?>(null)}
    val permissions=reminderPermissions()
    val dayFilter=if(allDates)null else selected
    val sections=remember(tasks,dayFilter,month,allDates){
        calendarTaskSections(tasks,dayFilter,month=if(allDates)null else month)
    }
    val dated=sections.dated.filterNot{it.done}
    val undated=sections.undated.filterNot{it.done}
    val completed=(sections.dated+sections.undated).filter{it.done}.sortedByDescending{it.completedAt ?: it.due ?: Long.MIN_VALUE}
    var history by rememberSaveable{mutableStateOf(false)}
    var undatedOpen by rememberSaveable{mutableStateOf(true)}
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
        FilterChip(!allDates,{setAllDates(false)},label={Text("Календарь")})
        FilterChip(allDates,{setAllDates(true)},label={Text("Список")})
        Spacer(Modifier.weight(1f))
        FilledIconButton({onAdd(dayFilter)}){Icon(Icons.Outlined.Add,"Добавить задачу")}
    }
    val scroll=androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(allDates){scroll.scrollToItem(0)}
    LazyColumn(Modifier.fillMaxSize(),state=scroll,verticalArrangement=Arrangement.spacedBy(10.dp)){
    if(!allDates)item{
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){Text(month.format(DateTimeFormatter.ofPattern("LLLL yyyy",Ru)).replaceFirstChar{it.uppercase()},modifier=Modifier.weight(1f),style=MaterialTheme.typography.titleMedium);Row{IconButton({month=month.minusMonths(1);selected=null;setAllDates(false)}){Icon(Icons.Outlined.ChevronLeft,"Предыдущий месяц")};IconButton({month=month.plusMonths(1);selected=null;setAllDates(false)}){Icon(Icons.Outlined.ChevronRight,"Следующий месяц")}}}
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
        Row{listOf("Пн","Вт","Ср","Чт","Пт","Сб","Вс").forEach{Text(it,Modifier.weight(1f),textAlign=TextAlign.Center,style=MaterialTheme.typography.bodySmall,color=Muted)}}
        val offset=month.atDay(1).dayOfWeek.value-1;val count=((offset+month.lengthOfMonth()+6)/7)*7
        (0 until count step 7).forEach{start->Row{(start until start+7).forEach{cell->val n=cell-offset+1;val day=if(n in 1..month.lengthOfMonth())month.atDay(n)else null
            Box(Modifier.weight(1f).height(48.dp).clip(CircleShape).clickable(enabled=day!=null){selected=if(selected==day)null else day;setAllDates(false)},contentAlignment=Alignment.Center){if(day!=null){
                val active=selected==day;val today=day==LocalDate.now()
                Column(Modifier.size(44.dp).then(if(today)Modifier.border(1.5.dp,Terra,CircleShape)else Modifier).padding(3.dp).clip(CircleShape).background(if(active)Terra else Cream),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                    Text(n.toString(),color=if(active)Paper else Ink,maxLines=1,
                        fontSize=16.sp,lineHeight=18.sp)
                    val has=tasks.any{!it.done && it.due!=null && Instant.ofEpochMilli(it.due).atZone(ZoneId.systemDefault()).toLocalDate()==day}
                    if(has)Box(Modifier.size(4.dp).background(if(active)Paper else Terra,CircleShape))
                }
            }}
        }}}
    }
    HorizontalDivider(color=Line)
    }
    item{
        Eyebrow(dayFilter?.format(DateTimeFormatter.ofPattern("d MMMM yyyy",Ru)) ?: if(allDates)"Все даты" else "Задачи за месяц")
        if(dated.isEmpty())Caption(when{
            dayFilter!=null -> "На этот день активных задач нет."
            allDates -> "Активных задач с датой пока нет."
            else -> "В этом месяце активных задач нет."
        })
    }
    items(dated,key={it.id}){CalendarTaskRow(it,permissions,onEdit,onResult,onToggle)}
    if(undated.isNotEmpty()){
        item{SectionToggle("Без даты · ${undated.size}",undatedOpen){undatedOpen=!undatedOpen}}
        if(undatedOpen)items(undated,key={it.id}){CalendarTaskRow(it,permissions,onEdit,onResult,onToggle)}
    }
    if(completed.isNotEmpty()){
        item{SectionToggle("Выполненные · ${completed.size}",history){history=!history}}
        if(history)items(completed,key={it.id}){CalendarTaskRow(it,permissions,onEdit,onResult,onToggle)}
    }
    }
}

@Composable private fun SectionToggle(label:String,open:Boolean,toggle:()->Unit){
    HorizontalDivider(color=Line)
    TextButton(toggle,modifier=Modifier.fillMaxWidth()){
        Text(label,Modifier.weight(1f),textAlign=TextAlign.Start)
        Icon(if(open)Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,if(open)"Свернуть" else "Развернуть")
    }
}

@Composable private fun CalendarTaskRow(t:Task,permissions:Pair<Boolean,Boolean>,onEdit:(Task)->Unit,onResult:(Task)->Unit,onToggle:(Task)->Unit){
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top){
        Checkbox(t.done,{onToggle(t)})
        Column(Modifier.weight(1f).clickable{onEdit(t)}.padding(top=8.dp,bottom=12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text(t.title,style=MaterialTheme.typography.titleMedium,color=if(t.done)Muted else Ink)
            Caption("${t.person} · ${t.whenText()}")
            if(t.repeatUnit!=RepeatUnit.NONE)Caption(t.repeatLabel())
            if(t.done)TextButton({onResult(t)}){Text("Результат задачи")}
            if(t.remind && !t.done)Text(reminderLabel(t,permissions.first,permissions.second),style=MaterialTheme.typography.bodySmall,color=Terra)
        }
        IconButton({onEdit(t)}){Icon(Icons.Outlined.ChevronRight,"Открыть задачу",tint=Muted)}
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun TaskSheet(task:Task,docs:List<Document>,existing:Boolean=true,people:List<String> = emptyList(),onDismiss:()->Unit,onSave:(Task)->Unit,onDelete:(Task)->Unit,onResultOpen:(Document)->Unit){
    val c=LocalContext.current
    var title by rememberSaveable(task.id){mutableStateOf(task.title)};var person by rememberSaveable(task.id){mutableStateOf(task.person)}
    var timing by rememberSaveable(task.id){mutableStateOf(json.encodeToString(task.copy(title="",evidence="")))}
    val plan=remember(timing){json.decodeFromString<Task>(timing)}
    val remind=plan.remind && !plan.done
    var discard by remember{mutableStateOf(false)};var deleting by remember{mutableStateOf(false)}
    var pendingResult by remember{mutableStateOf<Document?>(null)}
    var base by rememberSaveable(task.id){mutableStateOf(task.documentId)}
    var evidence by rememberSaveable(task.id){mutableStateOf(task.evidence)}
    var suggestionId by rememberSaveable(task.id){mutableStateOf(task.suggestionId)}
    fun changeBase(id:String?){if(id!=base){base=id;evidence="";suggestionId=null}}
    val dirty=base!=task.documentId || evidence!=task.evidence || title!=task.title || person!=task.person || plan!=task.copy(title="",evidence="")
    val dismiss={if(dirty)discard=true else onDismiss()}
    val dirtyNow by rememberUpdatedState(dirty)
    val scope=rememberCoroutineScope()
    val sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true,confirmValueChange={if(it==SheetValue.Hidden && dirtyNow){discard=true;false}else true})
    fun resumeEditing(){discard=false;pendingResult=null;scope.launch{sheetState.show()}}
    BackHandler{dismiss()}
    val permissions=reminderPermissions()
    ModalBottomSheet(onDismissRequest=dismiss,containerColor=Paper,sheetState=sheetState){
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal=24.dp).padding(bottom=32.dp),verticalArrangement=Arrangement.spacedBy(16.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text(if(!existing)"Новая задача" else "Следующий шаг",Modifier.weight(1f),style=MaterialTheme.typography.headlineMedium);IconButton(dismiss){Icon(Icons.Outlined.Close,"Закрыть")}}
            Field(title,"Что нужно сделать"){title=it}
            PersonControl(person,people){person=it;if(docs.firstOrNull{d->d.id==base}?.person!=person)changeBase(null)}
            DocumentBinding(base,person,docs){changeBase(it)}
            val results=docs.filter{it.resultForTaskId==task.id}
            if(results.isNotEmpty())Column{
                Eyebrow("Результаты задачи")
                results.forEach{doc->TextButton({if(dirty){pendingResult=doc;discard=true}else onResultOpen(doc)}){Text(doc.displayName())}}
            }
            if(evidence.isNotBlank())Caption("Рекомендация: «$evidence»")
            ScheduleControls(plan){timing=json.encodeToString(it)}
            if(remind && !permissions.first){
                Caption("Уведомления отключены. Без разрешения напоминание не сработает.")
                TextButton({c.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,c.packageName))}){Text("Настроить уведомления")}
            }
            if(remind && !permissions.second)Column{
                Caption("Для напоминания точно в выбранное время нужно разрешение Android.")
                TextButton({if(Build.VERSION.SDK_INT>=31)c.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,Uri.parse("package:${c.packageName}")))}){Text("Настроить точные напоминания")}
            }
            val problem=runCatching{plan.validatePlan(System.currentTimeMillis(),task)}.exceptionOrNull()
            if(remind && plan.due==task.due && task.remind && plan.leads==task.leads && task.notifiedAt!=null)
                Caption("Напоминание уже отправлено. Правки названия не отправят его повторно.")
            if(problem!=null)Text(problem.message.orEmpty(),color=MaterialTheme.colorScheme.error)
            Primary("Сохранить задачу",title.isNotBlank() && person.isNotBlank() && problem==null){
                onSave(plan.copy(title=title.trim(),person=person.trim(),documentId=base,evidence=evidence,suggestionId=suggestionId))
            }
            if(existing)TextButton({deleting=true}){Text("Удалить задачу",color=Muted)}
        }
    }
    if(discard)AlertDialog(onDismissRequest={resumeEditing()},title={Text("Не сохранять изменения?")},text={Text("Вы можете вернуться к редактированию задачи.")},confirmButton={TextButton({val target=pendingResult;if(target!=null)onResultOpen(target)else onDismiss()}){Text("Не сохранять")}},dismissButton={TextButton({resumeEditing()}){Text("Продолжить")}})
    if(deleting)AlertDialog(onDismissRequest={deleting=false},title={Text("Удалить задачу?")},confirmButton={TextButton({onDelete(task)}){Text("Удалить")}},dismissButton={TextButton({deleting=false}){Text("Отмена")}})
}

@Composable fun SettingsScreen(onBack:()->Unit,onLock:()->Unit,onError:(String)->Unit){
    val c=LocalContext.current;val recognition=remember{Recognition(c)};var url by remember{mutableStateOf(recognition.url)};var token by remember{mutableStateOf(recognition.token)};var saved by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope();var checking by remember{mutableStateOf(false)};var connection by remember{mutableStateOf("")}
    BackLink(onBack);Heading("Ваше пространство")
    SecurityPanel(onLock)
    BackupPanel(onError)
    Eyebrow("Распознавание");Caption("Подключение отдельного сервера Aliva. Ключ нейросети хранится на сервере и не входит в приложение.")
    Field(url,"HTTPS-адрес сервера"){url=it;saved=false;connection=""}
    OutlinedTextField(token,{token=it;saved=false;connection=""},label={Text("Код доступа к серверу")},visualTransformation=PasswordVisualTransformation(),singleLine=true,modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(14.dp))
    fun verify(save:Boolean){
        if(checking)return
        val candidate=url.trim()
        val code=token.trim()
        checking=true
        connection=""
        scope.launch{
            try{
                recognition.checkConnection(candidate,code)
                if(candidate==url.trim() && code==token.trim()){
                    if(save){recognition.configure(candidate,code);saved=true}
                    connection=if(saved)"Подключено. Можно распознавать документы." else "Подключение работает. Чтобы использовать его, сохраните настройки."
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(candidate==url.trim() && code==token.trim())
                    connection=((if(e is IllegalStateException)e.message else null) ?: "Не удалось подключиться. Проверьте адрес и сеть.")+" Настройки не изменены."
            }finally{checking=false}
        }
    }
    Primary(if(saved)"Сохранено" else "Сохранить подключение",!checking && url.isNotBlank() && token.isNotBlank()){verify(true)}
    OutlinedButton(onClick={verify(false)},enabled=!checking && url.isNotBlank() && token.isNotBlank(),modifier=Modifier.fillMaxWidth()){Text(if(checking)"Проверяем…" else "Проверить подключение")}
    if(connection.isNotBlank())Caption(connection)
    val (allowed,precise)=reminderPermissions()
    Eyebrow("Напоминания")
    Caption(when{
        !allowed -> "Уведомления отключены. Напоминания не сработают."
        !precise -> "Уведомления включены. Android может задерживать напоминания."
        else -> "Уведомления и точные напоминания разрешены."
    })
    OutlinedButton({c.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,c.packageName))},Modifier.fillMaxWidth()){Text("Уведомления")}
    if(Build.VERSION.SDK_INT>=31)OutlinedButton({try{c.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,Uri.parse("package:${c.packageName}")))}catch(e:Exception){onError("Откройте разрешение на напоминания в настройках Android")}},Modifier.fillMaxWidth()){Text("Точные напоминания")}

    Caption("Aliva ${BuildConfig.VERSION_NAME} · личный MVP")
}

fun openOriginal(c:Context,d:Document,demo:Boolean,onError:(String)->Unit){
    if(demo){onError("Это пример документа для демонстрации дизайна");return}
    try{val uri=OriginalProvider.share(c,d);c.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri,d.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),"Открыть оригинал"))}catch(e:Exception){onError("На телефоне нет приложения для просмотра этого формата")}
}
fun demoLibrary():Library {
    val e=Extraction(title="Консультация терапевта",date="2026-12-04",category="Заключение",summary="В документе рекомендован повторный приём через две недели. Возьмите с собой результаты предыдущих обследований.",text="Демонстрационные данные. Рекомендовано: повторный приём через 2 недели, с результатами предыдущих обследований.",tasks=listOf(SuggestedTask("Записаться на повторный приём","2026-12-18","Повторный приём через 2 недели")))
    return Library(listOf(Document(id="demo-doc",name=e.title,filename="demo.pdf",mime="application/pdf",hash="demo",date=e.date!!,category=e.category,extraction=e),Document(id="demo-second",name="Общий анализ крови",filename="demo2.pdf",mime="application/pdf",hash="demo2",person="Я",date="2026-11-28",category="Анализы",reviewed=true)),listOf(Task(title="Подготовить вопросы к приёму",due=isoMillis("2026-12-07"),remind=true),Task(title="Записаться на повторный приём",due=isoMillis("2026-12-18"),documentId="demo-doc",evidence="Повторный приём через 2 недели",dateOnly=true)))
}

@Composable private fun RecognitionText(pages:List<PageText>,fallback:String){
    // Avoid measuring an entire large report in a single Android text layout.
    val content=remember(pages,fallback){
        pages.ifEmpty{listOf(PageText(0,fallback))}.flatMap{p->
            val heading=if(p.page==0)"" else "Страница ${p.page}\n"
            (heading+p.text).chunked(4000)
        }
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max=420.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        items(content){block->
            androidx.compose.foundation.text.selection.SelectionContainer{Text(block,style=MaterialTheme.typography.bodyMedium)}
        }
    }
}
