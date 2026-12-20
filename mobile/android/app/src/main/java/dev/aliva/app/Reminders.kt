package dev.aliva.app

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import androidx.work.*

object Reminders {
    const val CHANNEL="aliva-tasks"
    fun channel(c:Context){c.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL,"Задачи Aliva",NotificationManager.IMPORTANCE_DEFAULT))}
    private fun intent(c:Context,id:String)=PendingIntent.getBroadcast(c,0,Intent(c,ReminderReceiver::class.java).setData(Uri.parse("aliva://reminder/$id")).putExtra("id",id),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    fun cancel(c:Context,id:String){c.getSystemService(AlarmManager::class.java).cancel(intent(c,id));NotificationManagerCompat.from(c).cancel(id,1)}
    fun precise(c:Context)=Build.VERSION.SDK_INT<31 || c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    fun allowed(c:Context)=NotificationManagerCompat.from(c).areNotificationsEnabled() && c.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL)?.importance!=NotificationManager.IMPORTANCE_NONE
    suspend fun refresh(c:Context){
        c.app().store.snapshot{lib->
            lib.tasks.filter{it.remind && !it.done && it.due!=null}.forEach{schedule(c,it)}
        }
    }
    fun schedule(c:Context,t:Task){
        c.getSystemService(AlarmManager::class.java).cancel(intent(c,t.id))
        if(!t.remind || t.done || t.due==null){NotificationManagerCompat.from(c).cancel(t.id,1);return}
        val target=t.nextAlarm() ?: return
        val manager=c.getSystemService(AlarmManager::class.java)
        // Catch-up once after reboot; completion and delivery are checked against persisted state.
        val at=maxOf(target,System.currentTimeMillis()+1500)
        try{if(precise(c))manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,intent(c,t.id)) else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,intent(c,t.id))}
        catch(e:SecurityException){manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,intent(c,t.id))}
    }
}
class ReminderReceiver:BroadcastReceiver(){
    override fun onReceive(c:Context,intent:Intent){
        val id=intent.getStringExtra("id") ?: return
        val pending=goAsync()
        c.app().scope.launch { try {
            c.app().store.load()
            val t=c.app().store.state.value.tasks.firstOrNull{it.id==id} ?: return@launch
            val target=t.nextAlarm() ?: return@launch
            if(target>System.currentTimeMillis()+1000){Reminders.schedule(c,t);return@launch}
            if(!Reminders.allowed(c))return@launch
            val open=PendingIntent.getActivity(c,0,Intent(c,MainActivity::class.java).setData(Uri.parse("aliva://task/$id")).putExtra("taskId",id),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val n=NotificationCompat.Builder(c,Reminders.CHANNEL).setSmallIcon(R.drawable.ic_aliva).setContentTitle("Aliva · напоминание").setContentText("У Вас есть запланированная задача").setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true).build()
            if(Build.VERSION.SDK_INT<33 || ContextCompat.checkSelfPermission(c,Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED){
                NotificationManagerCompat.from(c).notify(id,1,n)
                c.app().store.change{it.copy(tasks=it.tasks.map{x->if(x.id==id && x.due==t.due && x.leads==t.leads)x.markDelivered(System.currentTimeMillis())else x})}
                c.app().store.state.value.tasks.firstOrNull{it.id==id}?.let{Reminders.schedule(c,it)}
            }
        }finally{pending.finish()} }
    }
}
class RestoreReminders:BroadcastReceiver(){
    override fun onReceive(c:Context,intent:Intent){
        if(intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_MY_PACKAGE_REPLACED,Intent.ACTION_TIME_CHANGED,Intent.ACTION_TIMEZONE_CHANGED,AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED))return
        // The first upgrade may have many MiB to encrypt. Never wait for it in a broadcast.
        val pending=goAsync()
        c.app().scope.launch{
            try{
                WorkManager.getInstance(c).enqueueUniqueWork("restore-alarms",ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<RestoreScheduleWorker>().build()).result.get()
            }finally{pending.finish()}
        }
    }
}

class RestoreScheduleWorker(c:Context,params:WorkerParameters):CoroutineWorker(c,params){
    override suspend fun doWork():Result{
        val store=applicationContext.app().store
        store.load()
        if(!store.ready.value)return Result.failure()
        Reminders.refresh(applicationContext)
        return Result.success()
    }
}
