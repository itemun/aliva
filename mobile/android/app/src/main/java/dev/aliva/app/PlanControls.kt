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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType

@OptIn(ExperimentalLayoutApi::class)
@Composable fun ScheduleControls(task:Task,change:(Task)->Unit){
    var dateDialog by rememberSaveable{mutableStateOf(false)}
    var needTime by rememberSaveable{mutableStateOf(false)}
    var intervalDialog by rememberSaveable{mutableStateOf(false)}
    var custom by rememberSaveable{mutableStateOf(false)}
    OutlinedButton({needTime=false;dateDialog=true},Modifier.fillMaxWidth().heightIn(min=52.dp)){
        Icon(Icons.Outlined.CalendarMonth,null,Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(if(task.due==null)"Выбрать дату и время" else task.whenText())
    }
    if(dateDialog)TaskDateTimeDialog(task.due,task.dateOnly || task.due==null,requireTime=needTime,
        onDismiss={dateDialog=false},onSelect={due,dateOnly->
            dateDialog=false
            change(task.copy(due=due,dateOnly=dateOnly,remind=due!=null && !dateOnly && (needTime || task.remind),
                repeatUnit=if(due==null)RepeatUnit.NONE else task.repeatUnit))
        })
    if(task.done)return
    if(task.due!=null){
        TextButton({intervalDialog=true}){
            Icon(Icons.Outlined.Repeat,null,Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp));Text(task.repeatLabel())
        }
        if(task.repeatUnit!=RepeatUnit.NONE)Caption("Следующий срок появится после выполнения. Прошедшие даты пропустим.")
    }
    if(intervalDialog){
        var unit by rememberSaveable{mutableStateOf(task.repeatUnit)}
        var number by rememberSaveable{mutableStateOf(task.repeatEvery.toString())}
        AlertDialog(onDismissRequest={intervalDialog=false},title={Text("Повторять задачу")},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    RepeatUnit.entries.forEach{item->
                        FilterChip(unit==item,{unit=item},label={Text(item.label)})
                    }
                }
                if(unit!=RepeatUnit.NONE){
                    NumberInput(number,"Интервал от 1 до 365"){number=it.take(3)}
                    if(number.toIntOrNull() in 1..365)Caption(task.copy(repeatUnit=unit,repeatEvery=number.toInt()).repeatLabel())
                }
            }
        },confirmButton={TextButton({
            change(task.copy(repeatUnit=unit,repeatEvery=if(unit==RepeatUnit.NONE)1 else number.toInt()))
            intervalDialog=false
        },enabled=unit==RepeatUnit.NONE || number.toIntOrNull() in 1..365){Text("Готово")}},
            dismissButton={TextButton({intervalDialog=false}){Text("Отмена")}})
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
        Text("Напомнить мне",Modifier.weight(1f))
        Switch(task.remind,{enabled->
            if(enabled && (task.due==null || task.dateOnly)){needTime=true;dateDialog=true}
            else change(task.copy(remind=enabled))
        })
    }
    if(!task.remind)return
    fun select(leads:List<Int>){
        change(task.copy(leads=leads.distinct().sorted()))
    }
    Column{
        Caption("Можно выбрать несколько напоминаний")
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            (listOf(0,15,60,1440,10080)+task.leads).distinct().sorted().forEach{m->
                FilterChip(m in task.leads,{select(if(m in task.leads)task.leads-m else task.leads+m)},label={Text(leadLabel(m))})
            }
            TextButton({custom=true}){Text("+ Свой интервал")}
        }
        task.leads.sortedDescending().forEach{lead->
            if(task.due!=null)Caption(leadLabel(lead)+" · "+dayText(task.alarmAt(lead)))
        }
    }
    if(custom){
        var minutes by rememberSaveable{mutableStateOf("")}
        AlertDialog(onDismissRequest={custom=false},title={Text("Напомнить заранее")},text={
            Column{
                NumberInput(minutes,"За сколько минут"){minutes=it.take(6)}
                Caption("От 1 минуты до 525 600 минут (365 дней)")
            }
        },confirmButton={TextButton({select(task.leads+minutes.toInt());custom=false},enabled=minutes.toIntOrNull() in 1..MAX_LEAD){Text("Добавить")}},
            dismissButton={TextButton({custom=false}){Text("Отмена")}})
    }
}

@Composable private fun NumberInput(value:String,label:String,onChange:(String)->Unit){
    OutlinedTextField(value,{onChange(it.filter{c->c in '0'..'9'})},label={Text(label)},singleLine=true,
        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),modifier=Modifier.fillMaxWidth())
}
