package com.santiovox.quilproduction.fixtures;

import android.app.Activity;
import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;

/** Outro app, com «Exibir sobre outros apps»: cobre a tela de magenta e deixa o toque passar. Em Java: este processo não tem as classes do Kotlin. */
public class VeuActivity extends Activity {
    private static View veil;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Context app = getApplicationContext();
        WindowManager wm = app.getSystemService(WindowManager.class);
        if (veil != null) { wm.removeViewImmediate(veil); veil = null; }
        if (getIntent().getBooleanExtra("ligar", false)) {
            veil = new View(app);
            veil.setBackgroundColor(0xFFFF00FF);
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT);
            p.alpha = 0.78f;
            wm.addView(veil, p);
        }
        finish();
    }
}
