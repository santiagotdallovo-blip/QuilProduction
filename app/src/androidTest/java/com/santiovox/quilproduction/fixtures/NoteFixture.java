package com.santiovox.quilproduction.fixtures;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Outro app, parado em segundo plano, que mostra um aviso; tocar nele abre uma tela deste app. Em Java: este processo não tem as classes do Kotlin. */
public class NoteFixture extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent intent) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (intent.getBooleanExtra("tirar", false)) { nm.cancelAll(); return; }
        nm.createNotificationChannel(new NotificationChannel("teste", "Teste", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(c, 1, new Intent(c, PlainWebViewActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        nm.notify(7, new Notification.Builder(c, "teste").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Encomenda a caminho").setContentText("Chega hoje").setContentIntent(open).build());
    }
}
