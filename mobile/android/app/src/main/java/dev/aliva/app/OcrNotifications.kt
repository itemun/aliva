package dev.aliva.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat

internal object OcrNotifications {
    private const val CHANNEL="aliva-ocr"
    const val EXTRA="ocrDocument"
    fun enabled(c:Context):Boolean{
        val manager=c.getSystemService(NotificationManager::class.java)
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL)?.importance!=NotificationManager.IMPORTANCE_NONE
    }

    // Best effort after the encrypted result was committed. Never expose a name or OCR text.
    fun completed(c:Context,id:String){
        if(c.app().visible)return
        runCatching{
            val manager=c.getSystemService(NotificationManager::class.java)
            if(!enabled(c))return
            if(Build.VERSION.SDK_INT>=33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return
            manager.createNotificationChannel(NotificationChannel(CHANNEL,"Распознавание",NotificationManager.IMPORTANCE_LOW))
            val intent=Intent(c,MainActivity::class.java).setData(Uri.parse("aliva://ready/${Uri.encode(id)}")).putExtra(EXTRA,id)
            val open=PendingIntent.getActivity(c,0,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val result=NotificationCompat.Builder(c,CHANNEL).setSmallIcon(R.drawable.ic_aliva)
                .setContentTitle("Распознавание завершено").setContentText("Откройте Aliva, чтобы проверить результат.")
                .setVisibility(NotificationCompat.VISIBILITY_SECRET).setContentIntent(open).setAutoCancel(true).build()
            manager.notify(id,2,result)
        }
    }
}
