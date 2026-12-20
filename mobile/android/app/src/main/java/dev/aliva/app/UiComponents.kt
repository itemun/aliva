package dev.aliva.app

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import java.time.*
import java.time.format.DateTimeFormatter

fun Document.displayName():String {
    if(!reviewed && !metadataConfirmed && !extraction?.title.isNullOrBlank())return extraction!!.title
    if(name=="Новое исследование" && !metadataConfirmed && !reviewed){
        val source=if(mime=="application/pdf")"PDF" else "Фото"
        return "$source · "+Instant.ofEpochMilli(created).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM, HH:mm",Ru))
    }
    val raw=name.removeSuffix(".jpg").removeSuffix(".jpeg").removeSuffix(".png").removeSuffix(".pdf")
    return if(raw.matches(Regex("[0-9a-fA-F-]{32,}")) || name.isBlank()) {
        if(mime=="application/pdf")"PDF-документ" else "Фото документа"
    } else name
}
fun Document.displayDate():String=if(reviewed || metadataConfirmed)date else extraction?.date?.takeIf{it.isNotBlank()} ?: date
fun readableDate(value:String)=runCatching{LocalDate.parse(value).format(DateTimeFormatter.ofPattern("d MMM yyyy",Ru))}.getOrDefault(value)
fun Document.dateLabel():String=displayDate().takeIf{it.isNotBlank()}?.let{readableDate(it)}
    ?: "Добавлен ${Instant.ofEpochMilli(created).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM",Ru))}"
fun Task.whenText():String=due?.let{if(dateOnly)Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM yyyy · 'без времени'",Ru)) else dayText(it)} ?: "Без даты"

@Composable fun DateControl(value:String,label:String="Дата",onChange:(String)->Unit){
    var show by rememberSaveable{mutableStateOf(false)}
    Column {
        OutlinedButton({show=true},Modifier.fillMaxWidth().heightIn(min=52.dp),shape=RoundedCornerShape(14.dp)){
            Icon(Icons.Outlined.CalendarMonth,null,Modifier.size(20.dp));Spacer(Modifier.width(10.dp))
            Text("$label: ${if(value.isBlank())"выбрать" else readableDate(value)}",Modifier.weight(1f),textAlign=TextAlign.Start)
        }
        if(value.isNotBlank())TextButton({onChange("")}){Text("Оставить без даты")}
    }
    if(show)AlivaDateDialog(value,onDismiss={show=false},onSelect={onChange(it);show=false})
}

@Composable fun AlivaDateDialog(value:String,onDismiss:()->Unit,onSelect:(String)->Unit){
    val initial=runCatching{LocalDate.parse(value)}.getOrDefault(LocalDate.now())
    var day by rememberSaveable{mutableStateOf(initial)}
    AlertDialog(onDismissRequest=onDismiss,containerColor=Paper,title={Text("Выберите дату",style=MaterialTheme.typography.titleLarge)},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            CalendarPicker(day){day=it}
            Text(readableDate(day.toString()),color=Terra,style=MaterialTheme.typography.bodyMedium)
        }
    },confirmButton={TextButton({onSelect(day.toString())}){Text("Выбрать")}},dismissButton={TextButton(onDismiss){Text("Отмена")}})
}

@Composable fun PersonControl(value:String,people:List<String>,onChange:(String)->Unit){
    var show by remember{mutableStateOf(false)}
    OutlinedButton({show=true},Modifier.fillMaxWidth().heightIn(min=52.dp),shape=RoundedCornerShape(14.dp)){
        Text("Для кого",color=Muted);Spacer(Modifier.width(12.dp));Text(value,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis,textAlign=TextAlign.Start);Icon(Icons.Outlined.ExpandMore,null)
    }
    if(show)PersonDialog(value,people,onDismiss={show=false}){onChange(it);show=false}
}

@Composable fun PersonDialog(value:String,people:List<String>,onDismiss:()->Unit,onChange:(String)->Unit){
    var adding by remember{mutableStateOf(false)};var draft by remember{mutableStateOf("")}
    AlertDialog(onDismissRequest=onDismiss,title={Text("Для кого?")},text={Column(Modifier.verticalScroll(rememberScrollState())){
        (listOf("Я",value)+people).distinct().forEach{p->TextButton({onChange(p)}){Text(p)}}
        if(adding)Field(draft,"Имя"){draft=it} else TextButton({adding=true}){Text("+ Другой человек")}
    }},confirmButton={if(adding)TextButton({if(draft.isNotBlank())onChange(draft.trim())},enabled=draft.isNotBlank()){Text("Выбрать")}},dismissButton={TextButton(onDismiss){Text("Отмена")}})
}

@Composable fun DocumentPreview(d:Document,modifier:Modifier=Modifier,pageIndex:Int=0,onOpen:()->Unit){
    val c=LocalContext.current
    var preview by remember(d.filename,pageIndex){mutableStateOf<Bitmap?>(null)}
    LaunchedEffect(d.filename,pageIndex){
        preview=withContext(Dispatchers.IO){runCatching{
            val file=c.app().store.original(d)
            if(!file.exists())null
            else if(d.mime=="application/pdf")ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY).use{fd->PdfRenderer(fd).use{pdf->pdf.openPage(pageIndex).use{page->
                val scale=640f/maxOf(page.width,page.height)
                Bitmap.createBitmap((page.width*scale).toInt().coerceAtLeast(1),(page.height*scale).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888).also{it.eraseColor(android.graphics.Color.WHITE);page.render(it,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)}
            }}}
            else if(android.os.Build.VERSION.SDK_INT>=28)ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)){decoder,info,_->
                val scale=minOf(1f,640f/maxOf(info.size.width,info.size.height));decoder.setTargetSize((info.size.width*scale).toInt().coerceAtLeast(1),(info.size.height*scale).toInt().coerceAtLeast(1));decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
            } else {
                val bounds=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true};android.graphics.BitmapFactory.decodeFile(file.path,bounds)
                var sample=1;while(maxOf(bounds.outWidth,bounds.outHeight)/sample>640)sample*=2
                android.graphics.BitmapFactory.decodeFile(file.path,android.graphics.BitmapFactory.Options().apply{inSampleSize=sample})
            }
        }.getOrNull()}
    }
    Surface(modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick=onOpen),color=Soft){
        Box(contentAlignment=Alignment.Center){
            val bitmap=preview
            if(bitmap!=null)Image(bitmap.asImageBitmap(),"Открыть оригинал документа",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
            else Column(horizontalAlignment=Alignment.CenterHorizontally){Icon(Icons.Outlined.Description,"Открыть оригинал документа",Modifier.size(32.dp),tint=Terra);Text(if(d.mime=="application/pdf")"PDF" else "Фото",color=Terra,style=MaterialTheme.typography.bodySmall)}
        }
    }
}

@Composable fun CalendarPicker(day:LocalDate,onChange:(LocalDate)->Unit){
    var month by rememberSaveable{mutableStateOf(YearMonth.from(day))}
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                IconButton({month=month.minusYears(1)}){Icon(Icons.Outlined.KeyboardDoubleArrowLeft,"Предыдущий год")}
                Text(month.year.toString(),style=MaterialTheme.typography.titleMedium,color=Terra)
                IconButton({month=month.plusYears(1)}){Icon(Icons.Outlined.KeyboardDoubleArrowRight,"Следующий год")}
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                IconButton({month=month.minusMonths(1)}){Icon(Icons.Outlined.ChevronLeft,"Предыдущий месяц")}
                Text(month.format(DateTimeFormatter.ofPattern("LLLL",Ru)).replaceFirstChar{it.uppercase()},style=MaterialTheme.typography.titleMedium)
                IconButton({month=month.plusMonths(1)}){Icon(Icons.Outlined.ChevronRight,"Следующий месяц")}
            }
            Row{listOf("Пн","Вт","Ср","Чт","Пт","Сб","Вс").forEach{Text(it,Modifier.weight(1f),textAlign=TextAlign.Center,style=MaterialTheme.typography.bodySmall,color=Muted)}}
            val offset=month.atDay(1).dayOfWeek.value-1
            val cells=((offset+month.lengthOfMonth()+6)/7)*7
            (0 until cells step 7).forEach{start->Row{(start until start+7).forEach{index->
                val n=index-offset+1;val date=if(n in 1..month.lengthOfMonth())month.atDay(n) else null
                Box(Modifier.weight(1f).heightIn(min=44.dp).clip(CircleShape).background(if(date==day)Terra else Paper).clickable(enabled=date!=null){onChange(date!!)},contentAlignment=Alignment.Center){
                    if(date!=null)Text(n.toString(),color=if(date==day)Paper else Ink,style=MaterialTheme.typography.bodyMedium)
                }
            }}}
    }
}
