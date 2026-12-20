package dev.aliva.app

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.YearMonth

data class CalendarTaskSections(val dated:List<Task>,val undated:List<Task>)

fun calendarTaskSections(tasks:List<Task>,selected:LocalDate?,zone:ZoneId=ZoneId.systemDefault(),month:YearMonth?=null):CalendarTaskSections{
    val dated=tasks.filter{task->task.due?.let{
        val day=Instant.ofEpochMilli(it).atZone(zone).toLocalDate()
        if(selected!=null)day==selected else month==null || YearMonth.from(day)==month
    } ?: false}
        .sortedWith(compareBy<Task>{it.done}.thenBy{it.due})
    return CalendarTaskSections(dated,tasks.filter{it.due==null}.sortedBy{it.done})
}
