package dev.aliva.app

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.*

internal fun ReadingFragment.crop(bitmap:Bitmap):Bitmap?{
    if(box.size!=4 || box.any{it !in 0..1000})return null
    val (left,top,right,bottom)=box
    if(right<=left || bottom<=top)return null
    val x=left*bitmap.width/1000
    val y=top*bitmap.height/1000
    return Bitmap.createBitmap(bitmap,x,y,(right*bitmap.width+999)/1000-x,(bottom*bitmap.height+999)/1000-y)
}

// Compare exact lines, including numbers and units. Do not equate similar medical terms.
internal fun differingLines(text:String,other:String):List<String>{
    // Keep order: values swapped between two rows must remain visible.
    val lines=other.lineSequence().map{it.trim()}.filter{it.isNotBlank()}.toList()
    return text.lineSequence().map{it.trim()}.filter{it.isNotBlank()}.filterIndexed{i,line->
        line!=lines.getOrNull(i)
    }.toList()
}

internal fun emphasizeChange(text:String,other:String)=buildAnnotatedString{
    if(other.isBlank() || text==other){append(text);return@buildAnnotatedString}
    val left=text.commonPrefixWith(other).length
    val right=text.length-text.commonSuffixWith(other).length
    val start=text.lastIndexOfAny(charArrayOf(' ','\n','\t'),left-1)+1
    val end=text.indexOfAny(charArrayOf(' ','\n','\t'),maxOf(left,right)).let{if(it<0)text.length else it}
    append(text.substring(0,start))
    withStyle(SpanStyle(color=Terra,background=Soft,fontWeight=FontWeight.Bold)){append(text.substring(start,end))}
    append(text.substring(end))
}

@Composable private fun Variants(a:String,b:String){
    val differs=a.isNotBlank() && b.isNotBlank() && a!=b
    if(differs)Text("Варианты различаются",color=Terra,style=MaterialTheme.typography.titleMedium)
    if(a.isNotBlank()){
        Caption("На всей странице")
        Text(emphasizeChange(a,b),style=MaterialTheme.typography.bodyMedium)
    }
    when{
        b.isBlank()->Caption("Повторное чтение недоступно. Проверьте снимок вручную.")
        a==b->Caption("Оба прочтения совпали. Проверьте их по снимку.")
        else->{
            Caption("На увеличенном фрагменте")
            Text(emphasizeChange(b,a),style=MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable fun ReadingChecks(d:Document,onTask:(Task)->Unit){
    val pages=remember(d){d.extraction?.pages.orEmpty().filter{it.review!=null}}
    if(pages.isEmpty() || d.stale() || d.ocrBusy())return
    var number by rememberSaveable(d.id,d.revision){mutableStateOf<Int?>(null)}
    Panel{
        Text(if(pages.all{it.compared})"Сверено с оригиналом" else "Сверьте с оригиналом",style=MaterialTheme.typography.titleMedium)
        Caption("Проверьте названия и цифры. После сверки задачу можно ввести вручную.")
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=206.dp)){
            items(pages,key={it.page}){p->
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text("Страница ${p.page}")
                        Caption(when{
                            p.compared->"Сверено вами"
                            p.review?.reason=="unavailable"->"Нет повторной проверки"
                            p.review?.reason=="handwriting"->"Рукописный текст"
                            else->"Нужно проверить"
                        })
                    }
                    TextButton({number=p.page}){Text(if(p.compared)"Открыть" else "Сверить")}
                }
            }
        }
    }
    pages.firstOrNull{it.page==number}?.let{page->
        key(page.page){ReadingDialog(d,page,{number=null},onTask)}
    }
}

@Composable private fun ReadingDialog(d:Document,page:PageText,close:()->Unit,onTask:(Task)->Unit){
    val c=LocalContext.current
    val store=c.app().store
    val review=checkNotNull(page.review)
    val transcript=remember(d,page){d.transcript().first{it.number==page.page}}
    // Keep unsaved medical text in memory only, even when the device rotates.
    val editor=remember(c,d.id){ViewModelProvider(c as ComponentActivity)["compare-"+d.id,TranscriptEditor::class.java]}
    if(editor.page!=transcript)editor.start(transcript)
    var photo by remember{mutableStateOf<Bitmap?>(null)}
    var viewer by rememberSaveable{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    var discard by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(d.id,d.revision,page.page){
        try{photo=withContext(Dispatchers.IO){store.renderOriginal(store.pages(d)[page.page-1])}}
        catch(e:CancellationException){throw e}
        catch(_:Exception){error="Не удалось открыть оригинал. Сверка недоступна."}
    }
    fun leave(){editor.start(null);close()}
    fun back(){if(!busy){if(editor.draft!=transcript.text)discard=true else leave()}}
    fun confirm(manual:Boolean){
        if(busy || photo==null)return
        busy=true
        scope.launch{
            try{
                store.compareReading(d,page,editor.draft)
                leave()
                if(manual)onTask(Task(title="",person=d.person,documentId=d.id,dateOnly=true))
            }catch(e:CancellationException){throw e}
            catch(_:Exception){error="Не удалось сохранить сверку. Откройте страницу заново."}
            finally{busy=false}
        }
    }
    Dialog(onDismissRequest={back()},properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)){
        Surface(Modifier.fillMaxSize(),color=Cream){
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal=16.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("Сверка · стр. ${page.page}",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                    IconButton({back()}){Icon(Icons.Outlined.Close,"Закрыть сверку")}
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical=10.dp),
                    verticalArrangement=Arrangement.spacedBy(14.dp)){
                    Caption("Сверьте каждую строку. Если запись не удаётся прочесть, уточните её у врача.")
                    OutlinedButton({viewer=true},Modifier.fillMaxWidth(),enabled=photo!=null){Text("Увеличить оригинал")}
                    val bitmap=photo
                    if(bitmap==null && error==null)CircularProgressIndicator()
                    if(bitmap!=null){
                        if(review.fragments.isEmpty())Image(bitmap.asImageBitmap(),"Оригинал",
                            Modifier.fillMaxWidth().heightIn(max=300.dp).clickable{viewer=true})
                        review.fragments.take(2).forEachIndexed{i,f->
                            Panel{
                                Text("Фрагмент ${i+1}",style=MaterialTheme.typography.titleMedium)
                                val crop=remember(bitmap,f){f.crop(bitmap)}
                                if(crop!=null)Image(crop.asImageBitmap(),"Фрагмент оригинала ${i+1}",
                                    Modifier.fillMaxWidth().heightIn(max=260.dp).clickable{viewer=true})
                                else Caption("Откройте оригинал для сверки.")
                                Variants(f.quote,f.alternative)
                            }
                        }
                    }
                    if(review.firstText.isNotBlank() && review.firstText!=page.text){
                        val first=remember(page){differingLines(review.firstText,page.text)}
                        val second=remember(page){differingLines(page.text,review.firstText)}
                        if(first.isNotEmpty() || second.isNotEmpty())Panel{
                            Text("Расхождения на странице",style=MaterialTheme.typography.titleMedium,color=Terra)
                            listOf("Первое чтение" to first,"Повторное чтение" to second).forEach{(label,lines)->
                                if(lines.isNotEmpty()){
                                    Caption(label)
                                    Column(Modifier.heightIn(max=170.dp).verticalScroll(rememberScrollState())){
                                        lines.joinToString("\n").chunked(3000).forEach{Text(it,color=Terra,style=MaterialTheme.typography.bodyMedium)}
                                    }
                                }
                            }
                        }
                    }
                    Text("Текст страницы",style=MaterialTheme.typography.titleMedium)
                    Caption("Исправьте ошибки перед подтверждением. Варианты распознавания сохранятся отдельно.")
                    OutlinedTextField(editor.draft,{editor.draft=it},Modifier.fillMaxWidth(),enabled=!busy,
                        minLines=4,maxLines=10,label={Text("Ваша расшифровка")})
                    error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
                    val enabled=photo!=null && !busy && editor.draft.isNotBlank() && editor.draft.length<=100000
                    Primary("Сверено с оригиналом",enabled){confirm(false)}
                    OutlinedButton({confirm(true)},Modifier.fillMaxWidth(),enabled=enabled){Text("Подтвердить и ввести задачу")}
                    Caption("Откроется пустая задача, связанная с документом.")
                    Spacer(Modifier.height(36.dp))
                }
            }
        }
        if(viewer)PagesViewer(d,page.page-1){viewer=false}
        if(discard)AlertDialog(onDismissRequest={discard=false},title={Text("Отменить исправления?")},
            confirmButton={TextButton({leave()}){Text("Отменить исправления")}},
            dismissButton={TextButton({discard=false}){Text("Вернуться")}})
    }
}
