package dev.aliva.app

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred

internal fun <T> selectionSaver()=Saver<SnapshotStateMap<Int,T>,HashMap<Int,T>>(
    save={HashMap(it)},restore={it.toList().toMutableStateMap()}
)
internal enum class DuplicateChoice { ADD, OPEN, SKIP }
internal data class DuplicateQuestion(
    val document:Document,val answer:CompletableDeferred<DuplicateChoice>,val canOpen:Boolean
)
@Composable internal fun DuplicateDialog(question:DuplicateQuestion){
    val d=question.document
    val skip:()->Unit={question.answer.complete(DuplicateChoice.SKIP)}
    AlertDialog(
        onDismissRequest=skip,containerColor=Paper,title={Text("Файл уже есть в архиве")},
        text={Column(Modifier.verticalScroll(rememberScrollState())){
            Text(d.displayName())
            Caption(d.person+" · "+d.dateLabel())
            Text("Если продолжить, на телефоне появится ещё одна копия файла.")
            if(question.canOpen)TextButton({question.answer.complete(DuplicateChoice.OPEN)}){Text("Открыть имеющийся документ")}
        }},
        confirmButton={TextButton(skip){Text("Пропустить")}},
        dismissButton={TextButton({question.answer.complete(DuplicateChoice.ADD)}){Text("Всё равно добавить")}}
    )
}

@Composable internal fun OwnerDialog(from:String,to:String,links:OwnerLinks,cancel:()->Unit,submit:(OwnerChoice)->Unit){
    var transfer by remember(links){mutableStateOf(false)}
    AlertDialog(onDismissRequest=cancel,containerColor=Paper,title={Text("Сменить владельца?")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Документ перейдёт из профиля «$from» в профиль «$to».")
            if(links.groupId!=null)Text("Документ выйдет из прежнего обследования.")
            if(links.resultFor!=null)Text("Документ перестанет быть результатом исходной задачи.")
            if(links.tasks.isNotEmpty()){
                Text("Связанных задач: "+links.tasks.size+". Учитываются и выполненные задачи.")
                Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                    Checkbox(transfer,{transfer=it})
                    Text("Перенести задачи и напоминания в профиль «$to»")
                }
                if(!transfer)Text("Задачи останутся у «$from». Связь с этим документом и цитаты из него будут удалены.")
                else if(links.results.isNotEmpty())Text("Задачи потеряют связь с результатами в прежнем профиле. Таких документов: "+links.results.size+".")
            }
        }},
        confirmButton={TextButton({submit(if(transfer)OwnerChoice.TRANSFER_TASKS else OwnerChoice.KEEP_TASKS)}){Text("Сохранить")}},
        dismissButton={TextButton(cancel){Text("Отмена")}}
    )
}

@Composable internal fun NotificationWarning(dismiss:()->Unit){
    val context=LocalContext.current
    AlertDialog(onDismissRequest=dismiss,containerColor=Paper,title={Text("Уведомления отключены")},
        text={Text("Задача сохранена. Напоминание не сработает, пока вы не разрешите уведомления Aliva на телефоне.")},
        confirmButton={TextButton({
            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,context.packageName))
            dismiss()
        }){Text("Открыть настройки")}},
        dismissButton={TextButton(dismiss){Text("Позже")}}
    )
}
