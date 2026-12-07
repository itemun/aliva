package dev.aliva.app

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class CalendarTaskSections(val dated:List<Task>,val undated:List<Task>)

fun calendarTaskSections(tasks:List<Task>,selected:LocalDate?,zone:ZoneId=ZoneId.systemDefault()):CalendarTaskSections{
    val dated=tasks.filter{task->task.due?.let{selected==null || Instant.ofEpochMilli(it).atZone(zone).toLocalDate()==selected} ?: false}
        .sortedWith(compareBy<Task>{it.done}.thenBy{it.due})
    return CalendarTaskSections(dated,tasks.filter{it.due==null}.sortedBy{it.done})
}
