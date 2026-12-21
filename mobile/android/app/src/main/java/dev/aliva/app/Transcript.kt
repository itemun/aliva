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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.activity.ComponentActivity
import kotlinx.serialization.Serializable

@Serializable data class TextCorrection(val text:String,val original:String)
const val LEGACY_TEXT="document-text"

data class TranscriptPage(val key:String,val number:Int,val machine:String,val correction:TextCorrection?){
    val text get()=correction?.text ?: machine
    val label get()=if(number==0)"Текст документа" else "Страница $number"
}

private fun Document.pageKey(n:Int)=pages.getOrNull(n-1)?.id ?: "$id-page-${n-1}"
fun Document.needsReview(p:PageText)=if(p.review!=null) stale() || !p.compared
    else p.status!="ok" && (stale() || pageKey(p.page) !in corrections)

// Bind edits to originals, never to the position of a page in the OCR selection.
fun Document.transcript():List<TranscriptPage>{
    val e=extraction ?: return emptyList()
    val edits=if(stale())emptyMap() else corrections
    if(e.pages.isEmpty())return listOf(TranscriptPage(LEGACY_TEXT,0,e.text,edits[LEGACY_TEXT]))
    val result=e.pages.map{p->
        val key=pageKey(p.page)
        TranscriptPage(key,p.page,p.text,edits[key])
    }
    if(edits.isEmpty())return result
    // A repeat may intentionally cover only a subset after pages were moved.
    val seen=result.map{it.key}.toSet()
    val remaining=pages.mapIndexedNotNull{i,p->
        edits[p.id]?.takeUnless{p.id in seen}?.let{TranscriptPage(p.id,i+1,it.original,it)}
    }
    val legacy=edits[LEGACY_TEXT]?.let{TranscriptPage(LEGACY_TEXT,0,it.original,it)}
    return (result+remaining+listOfNotNull(legacy)).sortedBy{it.number}
}

fun Document.visibleText()=transcript().joinToString("\n\n"){
    if(it.number==0)it.text else "${it.label}\n${it.text}"
}

// Keep the editor across rotation without putting long medical text in saved instance state.
class TranscriptEditor:ViewModel(){
    var page by mutableStateOf<TranscriptPage?>(null)
    var draft by mutableStateOf("")
    fun start(p:TranscriptPage?){page=p;draft=p?.text.orEmpty()}
}

@Composable fun TranscriptPanel(d:Document,editable:Boolean){
    var expanded by rememberSaveable(d.id){mutableStateOf(false)}
    val pages=remember(d){d.transcript()}
    val clipboard=LocalClipboardManager.current
    val context=LocalContext.current
    val editor=remember(context,d.id){ViewModelProvider(context as ComponentActivity)["transcript-"+d.id,TranscriptEditor::class.java]}
    var editing by rememberSaveable(d.id){mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    Panel{
        Row(Modifier.fillMaxWidth().clickable{expanded=!expanded}.heightIn(min=44.dp),verticalAlignment=Alignment.CenterVertically){
            Text("Распознанный текст",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            Icon(if(expanded)Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,if(expanded)"Свернуть текст" else "Развернуть текст",tint=Terra)
        }
        if(pages.any{it.correction!=null})Caption("Исправлено вами · сводка и рекомендации остаются исходными")
        if(expanded){
            Caption("Сверьте неразборчивые места с оригиналом.")
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=420.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                items(pages,key={it.key}){p->
                    var raw by remember(p){mutableStateOf(false)}
                    Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                        Text(p.label,style=MaterialTheme.typography.titleMedium)
                        if(p.correction!=null){
                            Tag(if(raw)"Ответ модели" else "Исправлено вами")
                            TextButton({raw=!raw}){Text(if(raw)"Вернуться к исправлениям" else "Показать распознанный вариант")}
                        }
                        if(editable && !d.stale() && !d.ocrBusy() && !raw)TextButton({
                            editor.start(p);editing=true
                        }){Icon(Icons.Outlined.Edit,null,Modifier.size(18.dp));Text(" Исправить текст")}
                        val output=if(raw)p.machine else p.text
                        if(output.isBlank())Caption("Нет текста. Проверьте оригинал.")
                        else androidx.compose.foundation.text.selection.SelectionContainer{
                            Column{output.chunked(4000).forEach{Text(it,style=MaterialTheme.typography.bodyMedium)}}
                        }
                        if(raw && p.correction!=null && p.correction.original!=p.machine){
                            Caption("До первого исправления")
                            p.correction.original.chunked(4000).forEach{Text(it,style=MaterialTheme.typography.bodyMedium)}
                        }
                        HorizontalDivider(color=Line)
                    }
                }
            }
            if(pages.sumOf{it.text.length+40}<=200_000)TextButton({
                clipboard.setText(AnnotatedString(d.visibleText()))
                android.widget.Toast.makeText(context,"Текст скопирован",android.widget.Toast.LENGTH_SHORT).show()
            }){Icon(Icons.Outlined.ContentCopy,null,Modifier.size(18.dp));Text(" Скопировать текст")}
            else Caption("Выделите фрагмент для копирования.")
        }
    }
    val page=editor.page
    if(editing && page!=null && editable){
        var error by remember{mutableStateOf<String?>(null)}
        var busy by remember{mutableStateOf(false)}
        var restore by remember{mutableStateOf(false)}
        fun close(){editing=false;editor.start(null)}
        fun save(value:String?){
            if(busy)return
            busy=true
            scope.launch{
                try{context.app().store.correctText(d.id,d.revision,page.key,page.text,value);close()}
                catch(e:Exception){error=e.message ?: "Не удалось сохранить текст"}
                finally{busy=false}
            }
        }
        AlertDialog(onDismissRequest={if(!busy)close()},title={Text(page.label)},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Caption("Исправления сохранятся на телефоне. Сводка и задачи не изменятся.")
                OutlinedTextField(editor.draft,{editor.draft=it},label={Text("Текст страницы")},maxLines=10,minLines=3)
                if(page.correction!=null)TextButton({restore=true},enabled=!busy){Text("Вернуть ответ модели")}
                error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            }
        },confirmButton={TextButton({save(editor.draft)},enabled=!busy && editor.draft.isNotBlank() && editor.draft!=page.text){Text("Сохранить")}},
            dismissButton={TextButton({close()},enabled=!busy){Text("Отмена")}})
        if(restore)AlertDialog(onDismissRequest={restore=false},title={Text("Убрать исправления на странице?")},
            text={Text("Останется последний вариант распознавания.")},
            confirmButton={TextButton({restore=false;save(null)}){Text("Вернуть")}},
            dismissButton={TextButton({restore=false}){Text("Отмена")}})
    }
}
