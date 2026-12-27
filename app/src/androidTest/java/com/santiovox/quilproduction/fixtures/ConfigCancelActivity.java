package com.santiovox.quilproduction.fixtures;

import android.app.Activity;
import android.os.Bundle;

/** Tela de configuração de widget que o usuário fecha sem confirmar. */
public class ConfigCancelActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setResult(RESULT_CANCELED);
        finish();
    }
}
