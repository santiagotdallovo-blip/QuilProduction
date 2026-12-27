package com.santiovox.quilproduction;

import android.app.Activity;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** "Outro app" para o teste de toques fora do Quil: roda no pacote e no processo do APK de teste. Java puro, porque esse APK não leva o Kotlin. */
public class AlvoActivity extends Activity {
    private int total;
    private MediaSession session;

    private void play(String title) {
        Bitmap art = Bitmap.createBitmap(800, 800, Bitmap.Config.ARGB_8888);
        art.eraseColor(0xffcc3300);
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).putString(MediaMetadata.METADATA_KEY_ARTIST, "Alvo").putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art).build());
        session.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY_PAUSE).setState(PlaybackState.STATE_PLAYING, 0, 1f).build());
    }

    @Override
    protected void onDestroy() {
        if (session != null) session.release();
        super.onDestroy();
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(android.view.Gravity.CENTER);
        final TextView label = new TextView(this);
        label.setText("Total: 0");
        Button add = new Button(this);
        add.setText("Somar um");
        add.setAllCaps(false);
        add.setOnClickListener(v -> { total++; label.setText("Total: " + total); });
        EditText name = new EditText(this);
        name.setContentDescription("Nome");
        name.setShowSoftInputOnFocus(false);
        EditText secret = new EditText(this);
        secret.setContentDescription("Segredo");
        secret.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        secret.setShowSoftInputOnFocus(false);
        root.addView(label); root.addView(add); root.addView(name); root.addView(secret);
        setContentView(root);
        // com o extra "midia", também é um "tocador" de verdade, com sessão de mídia e capa
        if (getIntent().getBooleanExtra("midia", false)) {
            session = new MediaSession(this, "alvo");
            play("Faixa um");
            session.setActive(true);
            add.setOnClickListener(v -> { play("Faixa dois"); label.setText("Faixa dois"); });
        }
    }
}
