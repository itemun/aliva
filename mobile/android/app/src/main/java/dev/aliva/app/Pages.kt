package dev.aliva.app

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import java.io.File

fun Document.pageDocument(page:DocumentPage)=copy(filename=page.filename,mime=page.mime,hash=page.hash,pages=emptyList())
fun Document.stale()=extraction!=null && revision!=recognizedRevision

@Composable fun PageEditor(d:Document,people:List<String>,busy:Boolean,onBack:()->Unit,onPhoto:(String?)->Unit,onFiles:()->Unit,onOpen:(Int)->Unit,onMove:(String,Int)->Unit,onRemove:(String)->Unit,onSave:(String,String,Boolean)->Unit,onDelete:()->Unit){
    val c=LocalContext.current
    var pages by remember(d.id,d.revision){mutableStateOf(d.pages)}
    val partCounts=remember(pages){pages.groupingBy{it.filename}.eachCount()}
    LaunchedEffect(d.id,d.revision){pages=withContext(Dispatchers.IO){runCatching{c.app().store.pages(d)}.getOrDefault(d.pages)}}
    var person by rememberSaveable(d.id){mutableStateOf(d.person)}
    var name by rememberSaveable(d.id){mutableStateOf(d.name)}
    var remove by remember{mutableStateOf<String?>(null)}
    var leaving by rememberSaveable(d.id){mutableStateOf(false)}
    val scope=rememberCoroutineScope();var savingDraft by remember{mutableStateOf(false)};var failure by remember{mutableStateOf<String?>(null)}
    fun proceed(action:suspend ()->Unit){if(!savingDraft && !busy)scope.launch{
        savingDraft=true
        try{if(d.draft)c.app().store.updateDraftMetadata(d.id,person,name);action()}catch(e:Exception){failure=e.message ?: "Не удалось сохранить черновик"}finally{savingDraft=false}
    }}
    fun leave(){
        if(busy || savingDraft)return
        if(!d.draft)onBack()
        else if(d.hasDraftContent(name,person))leaving=true
        else proceed{if(c.app().store.discardEmptyDraft(d.id))onBack()else leaving=true}
    }
    BackHandler{leave()}
    LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(14.dp)){
        item{BackLink{leave()}}
        if(d.pendingResult!=null)item{Caption(if(person.trim()==d.draftOwner)"После сохранения документ появится в выполненной задаче." else "Вы сменили владельца. Документ сохранится отдельно.")}
        if(failure!=null)item{Text(failure.orEmpty(),color=MaterialTheme.colorScheme.error)}
        item{Heading(if(d.draft)"Страницы документа" else "Изменить страницы","${pageCountLabel(pages.size)} · до 100 МБ на файл")}
        if(d.draft){
            item{Field(name,"Название документа"){name=it}}
            item{PersonControl(person,people){person=it}}
        }else item{Caption("Документ: ${d.displayName()} · ${d.person}")}
        if(pages.isEmpty())item{Caption("Сделайте снимок или выберите файлы. Поддерживаются PDF, DOCX, XLSX, JPEG, PNG, WebP и HEIC/HEIF.")}
        item{
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton({proceed{onPhoto(null)}},Modifier.weight(1f),enabled=!busy && !savingDraft){
                    Icon(Icons.Outlined.PhotoCamera,null);Spacer(Modifier.width(6.dp));Text("Фото")
                }
                OutlinedButton({proceed{onFiles()}},Modifier.weight(1f),enabled=!busy && !savingDraft){Text("Из файлов")}
            }
        }
        if(pages.any{it.mime.isOffice()})item{
            Caption("Word и Excel разбиты на части по тексту и листам. Проверьте их перед отправкой. Рисунки и оформление не переносятся. Для сканов используйте PDF.")
        }
        if(d.stale())item{Caption("Страницы изменились. Обновите распознавание. Созданные задачи сохранятся.")}
        if(pages.isNotEmpty())item{
            Primary(if(d.extraction==null)"Сохранить и распознать" else "Обновить распознавание",!busy && !savingDraft){onSave(person,name,true)}
            TextButton({onSave(person,name,false)},Modifier.fillMaxWidth(),enabled=!busy && !savingDraft){Text(if(d.draft)"Только сохранить" else "Готово")}
        }
        itemsIndexed(pages,key={_,p->p.id}){i,p->
            Panel{
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)){
                    DocumentPreview(d.pageDocument(p),Modifier.width(80.dp).height(112.dp),pageIndex=p.pdfIndex){onOpen(i)}
                    Column(Modifier.weight(1f)){
                        Text("Страница ${i+1}",style=MaterialTheme.typography.titleMedium)
                        p.officeText?.let{Caption(it.substringBefore('\n').take(50))}
                        TextButton({onOpen(i)}){Text("Посмотреть")}
                        TextButton({proceed{onPhoto(p.id)}},enabled=!busy && !savingDraft){Text("Переснять")}
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    IconButton({onMove(p.id,-1)},enabled=!busy && !savingDraft && i>0){Icon(Icons.Outlined.ArrowUpward,"Страницу ${i+1} выше")}
                    IconButton({onMove(p.id,1)},enabled=!busy && !savingDraft && i<pages.lastIndex){Icon(Icons.Outlined.ArrowDownward,"Страницу ${i+1} ниже")}
                    TextButton({remove=p.id},enabled=!busy && !savingDraft && (d.draft || pages.size>1)){Text(if((partCounts[p.filename] ?: 0)>1)"Исключить страницу" else "Удалить страницу")}
                }
            }
        }
        if(d.draft)item{
            Column{
                Caption("Страницы сохраняются на телефоне. При выходе можно оставить черновик или удалить его.")
                TextButton(onDelete,enabled=!busy && !savingDraft){Text("Удалить черновик")}
            }
        }
    }
    if(leaving)Dialog(onDismissRequest={if(!savingDraft)leaving=false}){
        Surface(color=Paper,shape=RoundedCornerShape(24.dp)){
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("Сохранить черновик?",style=MaterialTheme.typography.headlineSmall)
                Caption("Можно вернуться к документу позже или удалить черновик вместе с добавленными страницами.")
                Primary("Сохранить черновик",!savingDraft && !busy){proceed{onBack()}}
                OutlinedButton({if(!savingDraft && !busy)scope.launch{
                    savingDraft=true
                    try{c.app().store.deleteDocument(d);onBack()}catch(e:Exception){failure=e.message ?: "Не удалось удалить черновик";leaving=false}finally{savingDraft=false}
                }},Modifier.fillMaxWidth(),enabled=!savingDraft && !busy){Text("Удалить и выйти")}
                TextButton({leaving=false},Modifier.fillMaxWidth(),enabled=!savingDraft){Text("Продолжить редактирование",textAlign=androidx.compose.ui.text.style.TextAlign.Center)}
            }
        }
    }
    remove?.let{id->
        val exclude=pages.firstOrNull{it.id==id}?.let{(partCounts[it.filename] ?: 0)>1}==true
        AlertDialog(onDismissRequest={remove=null},
            title={Text(if(exclude)"Исключить страницу?" else "Удалить страницу?")},
            text={Text(if(exclude)"Страница исчезнет из просмотра в Aliva и не попадёт в следующее распознавание. В исходном файле и резервной копии она останется. Предыдущая расшифровка может содержать её текст." else "Остальные страницы и задачи сохранятся.")},
            confirmButton={TextButton({remove=null;onRemove(id)}){Text(if(exclude)"Исключить" else "Удалить")}},
            dismissButton={TextButton({remove=null}){Text("Отмена")}})
    }
}

internal fun DocumentPage.sharesPdf(pages:List<DocumentPage>)=
    mime=="application/pdf" && pages.any{it.id!=id && it.filename==filename}

@Composable fun CapturePages(d:Document,replaceId:String?,onFiles:()->Unit,onDone:()->Unit,onSaved:()->Unit,onError:(String)->Unit){
    val c=LocalContext.current;val lifecycle=LocalLifecycleOwner.current;val scope=rememberCoroutineScope()
    var permitted by remember{mutableStateOf(ContextCompat.checkSelfPermission(c,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)}
    var asked by rememberSaveable{mutableStateOf(false)}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){permitted=it;asked=true}
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_RESUME)
                permitted=ContextCompat.checkSelfPermission(c,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose{lifecycle.lifecycle.removeObserver(observer)}
    }
    var saving by remember{mutableStateOf(false)};var cameraReady by remember{mutableStateOf(false)};var failure by remember{mutableStateOf<String?>(null)}
    val capture=remember{ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()}
    val preview=remember{PreviewView(c).apply{implementationMode=PreviewView.ImplementationMode.COMPATIBLE;scaleType=PreviewView.ScaleType.FILL_CENTER}}
    BackHandler{if(!saving)onDone()}
    LaunchedEffect(Unit){if(!permitted && !asked)permission.launch(Manifest.permission.CAMERA)}
    DisposableEffect(permitted){
        cameraReady=false
        var provider:ProcessCameraProvider?=null;var disposed=false
        if(permitted){
            val future=ProcessCameraProvider.getInstance(c)
            future.addListener({
                if(!disposed)preview.doOnLayout {
                    if(disposed)return@doOnLayout
                    try{
                        provider=future.get()
                        val live=Preview.Builder().build().also{it.setSurfaceProvider(preview.surfaceProvider)}
                        // Match the saved JPEG to the visible viewfinder.
                        val group=UseCaseGroup.Builder().addUseCase(live).addUseCase(capture)
                            .setViewPort(requireNotNull(preview.viewPort)).build()
                        val camera=provider!!.bindToLifecycle(lifecycle,CameraSelector.DEFAULT_BACK_CAMERA,group)
                        preview.setOnTouchListener{_,event->
                            if(event.action==android.view.MotionEvent.ACTION_UP){
                                val point=preview.meteringPointFactory.createPoint(event.x,event.y)
                                camera.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
                                preview.performClick()
                            }
                            true
                        }
                        cameraReady=true
                    }catch(e:Exception){failure="Камера недоступна. Можно добавить фото из файлов."}
                }
            },ContextCompat.getMainExecutor(c))
        }
        onDispose{disposed=true;provider?.unbindAll()}
    }
    Surface(Modifier.fillMaxSize(),color=Cream){Column(Modifier.fillMaxSize().safeDrawingPadding()){
        if(permitted && failure==null){
            AndroidView(factory={preview},modifier=Modifier.fillMaxWidth().weight(1f))
            if(replaceId!=null)Box(Modifier.align(Alignment.CenterHorizontally).padding(top=6.dp)){
                Caption(if(saving)"Сохраняем страницу…" else "Переснять страницу")
            }
        }else Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.Center){
            val settings=asked && !ActivityCompat.shouldShowRequestPermissionRationale(c as android.app.Activity,Manifest.permission.CAMERA)
            Text(failure ?: if(settings)"Откройте настройки Aliva и разрешите доступ к камере." else "Разрешите камеру для съёмки страниц.")
            if(!permitted)TextButton({
                if(settings)c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.fromParts("package",c.packageName,null)))
                else permission.launch(Manifest.permission.CAMERA)
            }){Text(if(settings)"Открыть настройки" else "Разрешить камеру")}
            if(replaceId==null)TextButton(onFiles){Text("Добавить из файлов")}
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
            Box(Modifier.weight(1f),contentAlignment=Alignment.Center){
                (d.pages.firstOrNull{it.id==replaceId} ?: d.pages.lastOrNull())?.let{p->
                    DocumentPreview(d.pageDocument(p),Modifier.size(56.dp,72.dp),pageIndex=p.pdfIndex){if(!saving)onDone()}
                }
            }
            if(permitted && failure==null)Button(onClick={
                saving=true;capture.targetRotation=preview.display?.rotation ?: 0
                val file=File(c.cacheDir,"camera/${java.util.UUID.randomUUID()}.jpg").apply{parentFile!!.mkdirs()}
                capture.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(),ContextCompat.getMainExecutor(c),object:ImageCapture.OnImageSavedCallback{
                    override fun onImageSaved(result:ImageCapture.OutputFileResults){scope.launch{
                        try{c.app().store.addPages(d.id,FileProvider.getUriForFile(c,"${c.packageName}.files",file),replaceId);onSaved();if(replaceId!=null)onDone()}
                        catch(e:Exception){onError(e.message ?: "Не удалось сохранить снимок")}
                        finally{file.delete();saving=false}
                    }}
                    override fun onError(e:ImageCaptureException){file.delete();saving=false;failure="Не удалось сделать снимок. Попробуйте открыть камеру снова."}
                })
            },enabled=cameraReady && !saving,shape=CircleShape,modifier=Modifier.size(88.dp)){Icon(Icons.Outlined.PhotoCamera,"Сфотографировать страницу",Modifier.size(32.dp))}
            else Spacer(Modifier.size(88.dp))
            Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally){
                Text("Страниц: ${d.pages.size}",style=MaterialTheme.typography.bodyMedium,color=Muted,
                    textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                TextButton(onDone,enabled=!saving,contentPadding=PaddingValues(horizontal=6.dp)){
                    Text("Готово",style=MaterialTheme.typography.titleMedium)
                }
            }
        }
    }}
}

internal fun Store.renderOriginal(p:DocumentPage):Bitmap{
    if(p.mime!="application/pdf")return decodePageBitmap(p.filename,2200)
    return descriptor(p.filename).use{fd->PdfRenderer(fd).use{pdf->pdf.openPage(p.pdfIndex).use{page->
        val scale=2200f/maxOf(page.width,page.height)
        Bitmap.createBitmap((page.width*scale).toInt().coerceAtLeast(1),(page.height*scale).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888).also{
            it.eraseColor(android.graphics.Color.WHITE)
            page.render(it,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
    }}}
}

@Composable fun PagesViewer(d:Document,start:Int,onClose:()->Unit){
    val c=LocalContext.current
    var pages by remember(d.id,d.revision){mutableStateOf(d.pages)}
    var index by rememberSaveable(d.id){mutableStateOf(start)}
    var bitmap by remember{mutableStateOf<Bitmap?>(null)};var failure by remember{mutableStateOf<String?>(null)}
    var zoom by remember(index){mutableStateOf(1f)};var x by remember(index){mutableStateOf(0f)};var y by remember(index){mutableStateOf(0f)}
    var confirmPdf by remember{mutableStateOf<DocumentPage?>(null)}
    fun open(page:DocumentPage)=openOriginal(c,d.pageDocument(page),false){
        android.widget.Toast.makeText(c,it,android.widget.Toast.LENGTH_LONG).show()
    }
    LaunchedEffect(d.id,d.revision){try{pages=withContext(Dispatchers.IO){c.app().store.pages(d)}}catch(e:Exception){failure="Не удалось открыть оригинал"}}
    LaunchedEffect(pages,index){if(pages.isEmpty())return@LaunchedEffect;bitmap=null;failure=null;pages.getOrNull(index)?.let{p->
        if(p.mime.isOffice())return@LaunchedEffect
        bitmap=withContext(Dispatchers.IO){runCatching{
            c.app().store.renderOriginal(p)
        }.getOrNull()}
        if(bitmap==null)failure="Не удалось прочитать страницу ${index+1}"
    }}
    Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)){
        confirmPdf?.let{page->
            AlertDialog(onDismissRequest={confirmPdf=null},title={Text("Открыть исходный файл?")},
                text={Text("Другое приложение получит весь файл, включая скрытые данные и страницы, которые вы исключили в Aliva.")},
                confirmButton={TextButton({confirmPdf=null;open(page)}){Text("Открыть файл")}},
                dismissButton={TextButton({confirmPdf=null}){Text("Отмена")}})
        }
        Surface(Modifier.fillMaxSize(),color=Cream){Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp).padding(bottom=48.dp)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){Text("Страница ${index+1} из ${pages.size}",Modifier.weight(1f));IconButton({pages.getOrNull(index)?.let{p->if(p.mime=="application/pdf" || p.mime.isOffice())confirmPdf=p else open(p)}}){Icon(Icons.Outlined.OpenInNew,"Открыть исходный файл")};IconButton(onClose){Icon(Icons.Outlined.Close,"Закрыть просмотр")}}
            val part=pages.getOrNull(index)
            if(part?.mime?.isOffice()==true){
                Column(Modifier.weight(1f).fillMaxWidth()){
                    Caption("${part.mime.sourceKind()} · Текст без рисунков и оформления")
                    key(index){androidx.compose.foundation.text.selection.SelectionContainer(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical=12.dp)){
                        Text(part.officeText ?: "Не удалось открыть текст. Откройте исходный файл.")
                    }}
                }
            }else Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().pointerInput(index){detectTransformGestures{_,pan,scale,_->zoom=(zoom*scale).coerceIn(1f,5f);x=if(zoom==1f)0f else (x+pan.x).coerceIn(-size.width*zoom,size.width*zoom);y=if(zoom==1f)0f else (y+pan.y).coerceIn(-size.height*zoom,size.height*zoom)}},contentAlignment=Alignment.Center){
                bitmap?.let{Image(it.asImageBitmap(),"Страница ${index+1}",Modifier.fillMaxSize().graphicsLayer(scaleX=zoom,scaleY=zoom,translationX=x,translationY=y))}
                if(failure!=null)Text(failure!!)else if(bitmap==null)CircularProgressIndicator()
            }
            if(part?.mime?.isOffice()!=true)Caption("Разведите пальцы, чтобы увеличить")
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                IconButton({index--},enabled=index>0){Icon(Icons.Outlined.ChevronLeft,"Предыдущая страница")}
                if(part?.mime?.isOffice()!=true)TextButton({zoom=1f;x=0f;y=0f}){Text("Сбросить масштаб")}
                IconButton({index++},enabled=index<pages.lastIndex){Icon(Icons.Outlined.ChevronRight,"Следующая страница")}
            }
        }}
    }
}

internal fun defaultSelection(count:Int,progress:OcrProgress?,previous:Extraction?):Set<Int>{
    if(progress!=null)return progress.upgraded().pending.toSet()
    val all=(1..count).toSet()
    val ready=previous?.pages.orEmpty().filter{it.status=="ok"}.map{it.page}.toSet()
    return (all-ready).ifEmpty{all}
}

@Composable fun RecognitionSelection(d:Document,onClose:()->Unit,onStart:(Set<Int>)->Unit){
    val store=LocalContext.current.app().store
    var pages by remember(d.id,d.revision){mutableStateOf(d.pages)}
    var error by remember{mutableStateOf(false)}
    LaunchedEffect(d.id,d.revision){
        if(pages.isEmpty())try{pages=withContext(Dispatchers.IO){store.pages(d)};error=pages.isEmpty()}
        catch(e:Exception){error=true}
    }
    val progress=remember(d.ocr){d.ocr?.upgraded()}
    val ready=remember(progress){progress?.done.orEmpty().map{it.pages.single().page}.toSet()}
    val previous=d.extraction?.takeUnless{d.stale()}
    val known=remember(previous){previous?.pages.orEmpty().associateBy{it.page}}
    var viewer by rememberSaveable{mutableStateOf<Int?>(null)}
    Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)){
        Surface(Modifier.safeDrawingPadding().padding(start=12.dp,end=12.dp,top=12.dp,bottom=48.dp).widthIn(max=520.dp).fillMaxWidth().heightIn(max=720.dp),color=Paper,shape=RoundedCornerShape(24.dp)){
            Column(Modifier.padding(horizontal=18.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("Выбор страниц",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                    IconButton(onClose){Icon(Icons.Outlined.Close,"Отмена")}
                }
                if(error)Text("Не удалось открыть оригинал. Проверьте файл.")
                else if(pages.isEmpty())CircularProgressIndicator()
                else{
                    val available=remember(pages,ready){(1..pages.size).toSet()-ready}
                    var numbers by rememberSaveable(d.id,d.revision,pages.size){
                        mutableStateOf(defaultSelection(pages.size,progress,previous).toIntArray())
                    }
                    val chosen=remember(numbers){numbers.toSet()}
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text("Выбрано: ${chosen.size} из ${pages.size}",Modifier.weight(1f))
                        if(available.isNotEmpty())TextButton({
                            numbers=if(chosen==available)intArrayOf() else available.toIntArray()
                        }){Text(if(chosen==available)"Снять все" else "Выбрать все")}
                    }
                    LazyColumn(Modifier.weight(1f,fill=false).fillMaxWidth()){
                        item{
                            Caption("В облако отправим текст или изображение выбранных страниц. Оригинал останется на телефоне.")
                            if(ready.isNotEmpty())Caption("Уже готово: ${ready.size}. Эти страницы повторно не отправим.")
                            if(known.isNotEmpty())Caption("Повторное распознавание обновит ответ модели. Ваши исправления сохранятся.")
                            if(pages.any{it.mime.isOffice()})Caption("Из DOCX и XLSX отправим показанный текст и значения ячеек. Рисунки останутся в оригинале.")
                            if(chosen.any{pages.getOrNull(it-1)?.mime?.isOffice()==false})Caption("На изображениях Aliva сама определит почерк и повторно прочитает сложные фрагменты.")
                            if(chosen.size>15)Caption("После 60 запросов за час возможна пауза. Aliva продолжит автоматически.")
                        }
                        itemsIndexed(pages,key={_,page->page.id}){index,page->
                            val n=index+1
                            val done=n in ready
                            val checked=n in chosen
                            Row(Modifier.fillMaxWidth().toggleable(checked,enabled=!done,role=Role.Checkbox){
                                numbers=(if(it)chosen+n else chosen-n).toIntArray()
                            }.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                                DocumentPreview(d.pageDocument(page),Modifier.width(48.dp).height(64.dp),page.pdfIndex){viewer=index}
                                Column(Modifier.weight(1f)){
                                    Text("Страница $n",style=MaterialTheme.typography.titleMedium)
                                    page.officeText?.let{Caption(it.substringBefore('\n').take(50))}
                                    when{
                                        done->Caption("Готово · сохранено")
                                        known[n]?.status=="ok"->Caption("Уже распознана")
                                        n in known->Caption("Нужно проверить")
                                    }
                                }
                                if(done)Icon(Icons.Outlined.Check,"Готово",tint=Terra)
                                else Checkbox(checked,onCheckedChange=null)
                            }
                            HorizontalDivider(color=Line)
                        }
                    }
                    Primary(when{
                        chosen.isEmpty() && ready.isNotEmpty()->"Сохранить готовые страницы"
                        progress!=null->"Продолжить"
                        else->"Распознать"
                    },chosen.isNotEmpty() || ready.isNotEmpty()){onStart(chosen)}
                }
            }
        }
    }
    viewer?.let{PagesViewer(d,it){viewer=null}}
}
