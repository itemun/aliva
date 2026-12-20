package dev.aliva.app

import java.time.*
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
enum class RepeatUnit(val label:String) {
    NONE("Без повторения"), DAY("Дни"), WEEK("Недели"), MONTH("Месяцы"), YEAR("Годы")
}

fun Task.repeatLabel()=when(repeatUnit){
    RepeatUnit.NONE -> "Без повторения"
    RepeatUnit.DAY -> if(repeatEvery==1)"Каждый день" else "Раз в $repeatEvery дн."
    RepeatUnit.WEEK -> if(repeatEvery==1)"Каждую неделю" else "Раз в $repeatEvery нед."
    RepeatUnit.MONTH -> if(repeatEvery==1)"Каждый месяц" else "Раз в $repeatEvery мес."
    RepeatUnit.YEAR -> if(repeatEvery==1)"Каждый год" else "Раз в $repeatEvery г."
}

const val MAX_LEAD = 525600
fun leadLabel(minutes:Int):String=when(minutes){
    0 -> "В момент события"
    15 -> "За 15 минут"
    60 -> "За час"
    1440 -> "За день"
    10080 -> "За неделю"
    else -> when {
        minutes%1440==0 -> "За ${minutes/1440} дн."
        minutes%60==0 -> "За ${minutes/60} ч."
        else -> "За $minutes мин."
    }
}

// One alarm per task. Previously delivered offsets survive edits, restarts and legacy backups.
fun Task.pendingLeads():List<Int> =
    if(done || !remind || due==null || notifiedAt!=null) emptyList()
    else leads.distinct().filter{it in 0..MAX_LEAD && it !in delivered}.sortedDescending()

fun Task.alarmAt(lead:Int)=requireNotNull(due)-lead.toLong()*60_000
fun Task.nextAlarm()=pendingLeads().firstOrNull()?.let{alarmAt(it)}
fun Task.markDelivered(at:Long):Task{
    val past=pendingLeads().filter{alarmAt(it)<=at+1000}
    if(past.isEmpty())return this
    val sent=copy(delivered=(delivered+past).distinct())
    return if(sent.pendingLeads().isEmpty())sent.copy(notifiedAt=at) else sent
}
fun Task.validatePlan(now:Long,previous:Task?=null){
    require(repeatEvery in 1..365 && (repeatUnit==RepeatUnit.NONE || due!=null)){"Укажите дату и интервал повторения"}
    if(!remind || done)return
    require(due!=null && !dateOnly && leads.isNotEmpty() && leads.all{it in 0..MAX_LEAD}){"Выберите дату, время и напоминание"}
    val retained=if(previous?.remind==true && previous.due==due)previous.leads else emptyList()
    require(leads.all{it in retained || alarmAt(it)>now}){"Время напоминания уже прошло. Выберите более позднее время или меньший интервал."}
}

// Keep the original day of the month (31 January -> 28 February -> 31 March).
// Skip missed occurrences without creating a backlog of overdue tasks.
internal fun Task.nextOccurrence(now:Long,zone:ZoneId=ZoneId.systemDefault()):Task? {
    if(repeatUnit==RepeatUnit.NONE || due==null)return null
    require(repeatEvery in 1..365)
    val current=Instant.ofEpochMilli(due).atZone(zone).toLocalDateTime()
    val anchor=repeatAnchor?.let{LocalDateTime.parse(it)} ?: current
    val threshold=maxOf(current,Instant.ofEpochMilli(now).atZone(zone).toLocalDateTime())
    val unit=when(repeatUnit){
        RepeatUnit.DAY -> ChronoUnit.DAYS
        RepeatUnit.WEEK -> ChronoUnit.WEEKS
        RepeatUnit.MONTH -> ChronoUnit.MONTHS
        RepeatUnit.YEAR -> ChronoUnit.YEARS
        else -> return null
    }
    var n=maxOf(1L,unit.between(anchor,threshold)/repeatEvery)
    var next=anchor.plus(n*repeatEvery,unit)
    while(next<=threshold || dateOnly && next.toLocalDate().isBefore(threshold.toLocalDate())){
        n++
        next=anchor.plus(n*repeatEvery,unit)
    }
    val occurrence=copy(id=UUID.randomUUID().toString(),due=next.atZone(zone).toInstant().toEpochMilli(),
        done=false,completedAt=null,repeatAnchor=anchor.toString(),suggestionId=null,
        delivered=emptyList(),notifiedAt=null)
    // An early alert may already have passed when this occurrence was created.
    val missed=leads.filter{occurrence.alarmAt(it)<=now}
    // If all requested offsets have elapsed, the normal catch-up path sends one
    // notification now. Never insert an extra offset into the recurring schedule.
    return if(missed.size==leads.size)occurrence else occurrence.copy(delivered=missed)
}

internal fun Library.toggleCompletion(id:String,done:Boolean,now:Long):Library{
    val task=tasks.firstOrNull{it.id==id} ?: error("Задача больше недоступна")
    if(task.done==done)return this
    val next=if(done)task.nextOccurrence(now) else null
    val changed=if(done)task.copy(done=true,completedAt=now,repeatUnit=RepeatUnit.NONE,repeatEvery=1,repeatAnchor=null)
        else task.copy(done=false,completedAt=null)
    return copy(tasks=tasks.map{if(it.id==id)changed else it}+listOfNotNull(next))
}
