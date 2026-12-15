package pt.ipleiria.museuvirtual.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Mantém a app viva enquanto o Chrome descarrega a página de RA e as fotografias ([ArWeb]). Sem isto, com o Chrome à
 * frente, o Android congela o processo da app (freezer / Samsung "Freecess") e o servidor responde aos solavancos:
 * as fotografias demoravam muito a carregar. "shortService": no máximo ~3 min, que chega (a página guarda tudo).
 */
class ArWebService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Realidade aumentada", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("A enviar as fotografias para a RA")
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        } else {
            startForeground(ID, notification)
        }
        return START_NOT_STICKY
    }

    // O sistema avisa quando o shortService chega ao limite; tem de parar logo.
    override fun onTimeout(startId: Int) = stopSelf()
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    private companion object {
        const val CHANNEL = "ra"
        const val ID = 47123
    }
}
