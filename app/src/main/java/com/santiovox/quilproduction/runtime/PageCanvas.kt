package com.santiovox.quilproduction.runtime

import android.graphics.Color
import android.webkit.WebView
import com.santiovox.quilproduction.R

/**
 * A cor que aparece atrás da página. O padrão do Quil é escuro (não pisca branco ao abrir um app escuro), mas uma página que não declara
 * cor de fundo conta com o branco do navegador: texto preto sobre o fundo do Quil ficava ilegível (medido em 22/12/2026 com um HTML sem
 * estilos). Depois de carregar, olha-se o texto que está direto sobre essa cor: se é escuro, o fundo vira branco; se é claro, fica escuro;
 * se a página pinta tudo, nada muda. A cor é do WebView, não do CSS: nenhuma regra da página é tocada.
 */
internal object PageCanvas {
    private class State(var color: Int, val fixed: Boolean) { var hidden = false }

    private fun state(view: WebView) = view.getTag(R.id.quil_page_canvas) as? State

    fun attach(view: WebView, transparent: Boolean, legacy: Boolean) {
        // site antigo: o fundo dos navegadores sempre foi branco
        val color = if (transparent) Color.TRANSPARENT else if (legacy) Color.WHITE else WebViewFactory.BG
        view.setTag(R.id.quil_page_canvas, State(color, fixed = transparent || legacy))
        view.setBackgroundColor(color)
    }

    /** A câmera (RA) aparece atrás da página enquanto durar a sessão. */
    fun hide(view: WebView) { state(view)?.hidden = true; view.setBackgroundColor(Color.TRANSPARENT) }

    fun show(view: WebView) { state(view)?.hidden = false; view.setBackgroundColor(state(view)?.color ?: WebViewFactory.BG) }

    /** Chamado quando a página aparece e termina de carregar; repete uma vez para telas montadas por script. */
    fun loaded(view: WebView) {
        if (state(view)?.fixed != false) return
        inspect(view)
        view.postDelayed({ inspect(view) }, 1_500)
    }

    private fun inspect(view: WebView) {
        runCatching {
            view.evaluateJavascript(LOOK) { r ->
                val s = state(view) ?: return@evaluateJavascript
                val wanted = when (r) { "1" -> Color.WHITE; "-1" -> WebViewFactory.BG; else -> return@evaluateJavascript }
                if (wanted == s.color) return@evaluateJavascript
                s.color = wanted
                if (!s.hidden) view.setBackgroundColor(wanted)
            }
        }
    }

    /** 1 = o texto sem nada pintado atrás é escuro; -1 = é claro; 0 = não há texto direto sobre o fundo. No máximo 300 trechos. */
    private const val LOOK = "(function(){try{var C={},dark=0,light=0,n=0,t," +
        "w=document.createTreeWalker(document.body||document.documentElement,4);" +
        "function rgb(c){var m=/^rgba?\\(([\\d.]+)[, ]+([\\d.]+)[, ]+([\\d.]+)(?:[,/ ]+([\\d.]+))?/.exec(c);return m?[+m[1],+m[2],+m[3],m[4]===undefined?1:+m[4]]:null}" +
        "function painted(e){if(/^(IMG|CANVAS|VIDEO|IFRAME|svg|OBJECT|EMBED)$/.test(e.tagName))return true;var s=getComputedStyle(e),b=rgb(s.backgroundColor);return !b||b[3]>.2||s.backgroundImage!=='none'}" +
        "while((t=w.nextNode())&&n<300){var v=t.nodeValue.trim(),e=t.parentElement;if(!v||!e||/^(SCRIPT|STYLE|NOSCRIPT|TEMPLATE|TITLE|OPTION)$/.test(e.tagName))continue;" +
        "var r=e.getBoundingClientRect();if(!r.width||!r.height)continue;var s=getComputedStyle(e);if(s.visibility!=='visible'||+s.opacity===0)continue;n++;" +
        "var hit=false,p;for(p=e;p&&!hit;p=p.parentElement)hit=painted(p);" +
        "if(!hit&&r.top<innerHeight&&r.bottom>0){var l=document.elementsFromPoint(Math.min(innerWidth-1,Math.max(0,r.left+r.width/2)),Math.min(innerHeight-1,Math.max(0,r.top+r.height/2)));for(var i=0;i<l.length&&!hit;i++)hit=painted(l[i])}" +
        "if(hit)continue;var c=rgb(s.color);if(!c||c[3]<.3)continue;var y=(.2126*c[0]+.7152*c[1]+.0722*c[2])/255;if(y<.35)dark+=v.length;else if(y>.55)light+=v.length}" +
        "return dark>light?1:light>0?-1:0}catch(x){return 0}})()"

    /**
     * O mesmo no GeckoView, que pinta de branco o fundo que a página não declarou e não deixa trocar essa cor por fora. A regra entra numa camada CSS, a mais
     * fraca de todas, só enquanto a raiz e o corpo da página não têm fundo próprio; se o app mudar de tema depois, ela sai na hora.
     */
    val GECKO = "(function(){try{var d=document,r=d.documentElement,s=d.__quilFundo;if(!d.body)return 0;" +
        "function own(e){var c=getComputedStyle(e);return c.backgroundImage!=='none'||!/^(transparent|rgba\\(.*, 0\\))$/.test(c.backgroundColor)}" +
        "function put(on){var l=[].slice.call(d.adoptedStyleSheets),i=l.indexOf(s);if(on===(i>=0))return;if(on)l.push(s);else l.splice(i,1);d.adoptedStyleSheets=l}" +
        "if(!s){s=new CSSStyleSheet();s.replaceSync('@layer{:root{background-color:#0c0e13}}');Object.defineProperty(d,'__quilFundo',{value:s});" +
        "var o=new MutationObserver(function(){if(d.adoptedStyleSheets.indexOf(s)<0)return;put(false);if(!own(r)&&!own(d.body))put(true)});o.observe(r,{attributes:true});o.observe(d.body,{attributes:true})}" +
        "put(false);if(own(r)||own(d.body))return 0;if($LOOK!==1)put(true);return 1}catch(x){return 0}})()"
}
