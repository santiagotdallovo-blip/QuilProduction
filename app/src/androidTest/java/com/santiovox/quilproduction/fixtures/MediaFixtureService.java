package com.santiovox.quilproduction.fixtures;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;

/**
 * "Outro app" tocando mídia: roda no processo do APK de teste (outro UID). Em Java de propósito: nesse processo não
 * existe a biblioteca padrão do Kotlin (ela fica só no APK do Quil). Uma MediaSession de verdade que muda de estado com
 * play/pause/próxima; o Quil a vê e controla pela central de controle.
 */
public class MediaFixtureService extends Service {
    private MediaSession session;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private static MediaMetadata meta(String title) {
        return new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Quil Teste")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 180_000)
                .build();
    }

    private static void state(MediaSession s, int st) {
        s.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT)
                .setState(st, 1_000, 1f)
                .build());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("teste", "Teste", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "teste")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Mídia de teste")
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(7, n);
        if (session == null) {
            final MediaSession s = new MediaSession(this, "QuilTeste");
            s.setCallback(new MediaSession.Callback() {
                @Override public void onPause() { state(s, PlaybackState.STATE_PAUSED); }
                @Override public void onPlay() { state(s, PlaybackState.STATE_PLAYING); }
                @Override public void onSkipToNext() { s.setMetadata(meta("Faixa 2")); }
            });
            s.setMetadata(meta("Faixa 1"));
            state(s, PlaybackState.STATE_PLAYING);
            s.setActive(true);
            session = s;
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (session != null) session.release();
        session = null;
        super.onDestroy();
    }
}
