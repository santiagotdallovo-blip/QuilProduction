package com.santiovox.quilproduction.fixtures;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.MagnificationConfig;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

/**
 * Serviço de acessibilidade SÓ dos testes: dá ao teste o controle da lupa do Android (ampliação de tela) sem depender do gesto de
 * triplo toque, que o emulador não entregou ao despachante da lupa. Não lê nem altera nada do app testado.
 *
 * Roda no processo do APK de teste, que NÃO é o processo do app (a instrumentação roda dentro do app): por isso o teste o comanda por
 * transmissão (broadcast) e confere o efeito pelo `dumpsys accessibility`, não por uma referência estática.
 */
public class MagnifierService extends AccessibilityService {
    public static final String ACTION_MAGNIFY = "com.santiovox.quilproduction.test.MAGNIFY";
    public static final String ACTION_RESET = "com.santiovox.quilproduction.test.RESET_MAGNIFIER";

    private BroadcastReceiver receiver;

    @Override
    protected void onServiceConnected() {
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (ACTION_RESET.equals(intent.getAction())) {
                    getMagnificationController().reset(false);
                    Log.i("QuilTeste", "lupa de teste: desligada");
                    return;
                }
                MagnificationConfig cfg = new MagnificationConfig.Builder()
                        .setMode(MagnificationConfig.MAGNIFICATION_MODE_FULLSCREEN)
                        .setScale(intent.getFloatExtra("scale", 2f))
                        .setCenterX(intent.getFloatExtra("cx", 540f))
                        .setCenterY(intent.getFloatExtra("cy", 1200f))
                        .build();
                boolean ok = getMagnificationController().setMagnificationConfig(cfg, false);
                Log.i("QuilTeste", "lupa de teste: setMagnificationConfig devolveu " + ok);
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_MAGNIFY);
        filter.addAction(ACTION_RESET);
        registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
    }

    @Override
    public boolean onUnbind(Intent intent) {
        if (receiver != null) {
            try { unregisterReceiver(receiver); } catch (RuntimeException ignored) { }
            receiver = null;
        }
        return super.onUnbind(intent);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override
    public void onInterrupt() { }
}
