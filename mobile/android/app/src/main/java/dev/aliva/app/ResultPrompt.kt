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

fun Task.canUseResult(d:Document)=done && !d.draft && d.id!=documentId && d.resultForTaskId==null && d.person==person

@Composable fun ResultPrompt(task:Task,docs:List<Document>,later:()->Unit,
                            create:(Boolean)->Unit,link:(Document)->Unit,open:(Document)->Unit){
    var choosing by rememberSaveable(task.id){mutableStateOf(false)}
    var search by rememberSaveable(task.id){mutableStateOf("")}
    val linked=docs.filter{it.resultForTaskId==task.id}
    val available=remember(task,docs,search){docs.filter{task.canUseResult(it) && it.displayName().contains(search.trim(),true)}.sortedByDescending{it.archiveDay()}}
    AlertDialog(onDismissRequest=later,title={Text(if(choosing)"Выберите документ" else "Результат задачи")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text(task.title,maxLines=2,overflow=TextOverflow.Ellipsis)
            Caption("Для кого · "+task.person)
            if(choosing){
                Field(search,"Найти документ"){search=it}
                if(available.isEmpty())Caption("Нет подходящих документов этого человека. Основание задачи и уже связанные результаты исключены.")
                LazyColumn(Modifier.heightIn(max=300.dp)){
                    items(available,key={it.id}){doc->
                        Column(Modifier.fillMaxWidth().clickable{link(doc)}.padding(vertical=10.dp)){
                            Text(doc.displayName());Caption(doc.dateLabel())
                        }
                    }
                }
            }else Column(Modifier.verticalScroll(rememberScrollState())){
                linked.forEach{doc->TextButton({open(doc)}){Text(doc.displayName()+" · "+doc.dateLabel())}}
                Primary("Сфотографировать"){create(true)}
                TextButton({create(false)}){Text("Из файлов")}
                TextButton({choosing=true}){Text("Связать с документом")}
            }
        }
    },confirmButton={TextButton({if(choosing)choosing=false else later()}){Text(if(choosing)"Назад" else if(linked.isEmpty())"Позже" else "Закрыть")}})
}
