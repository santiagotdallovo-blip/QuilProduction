package com.santiovox.quilproduction.fixtures;

import android.app.Activity;
import android.os.Bundle;
import android.webkit.WebView;

/**
 * Tela de COMPARAÇÃO para os testes de acessibilidade: um WebView puro, sem Compose, com botões comuns.
 * Serve para separar o que é do WebView/TalkBack do que é do host do Quil (Compose + AndroidView).
 */
public class PlainWebViewActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        WebView w = new WebView(this);
        w.getSettings().setJavaScriptEnabled(true);
        setContentView(w);
        String html = "<!doctype html><meta name='viewport' content='width=device-width, initial-scale=1'><title>Pagina pura</title>"
            + "<body style='margin:0;font:20px sans-serif'><h1>Pagina pura</h1>"
            + "<button id='um' style='min-height:96px;font-size:24px;display:block;margin:16px'>Um</button>"
            + "<button id='dois' style='min-height:96px;font-size:24px;display:block;margin:16px'>Dois</button></body>";
        w.loadDataWithBaseURL("https://plain.invalid/", html, "text/html", "utf-8", null);
    }
}
