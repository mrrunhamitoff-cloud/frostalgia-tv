package com.frostalgia.tv;

import android.app.Activity;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * Полноэкранный плеер одного ТВ-канала: открывает страницу канала в WebView
 * и оставляет на экране только видео.
 */
public class MainActivity extends Activity {

    // Какую страницу открывать при запуске. Чтобы поменять канал/страницу, правится только эта строка.
    private static final String START_URL = "https://live.vkvideo.ru/frostalgia";

    // Десктопный Chrome: на ТВ нужна полная версия плеера, а не мобильная вёрстка.
    private static final String USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/134.0.0.0 Safari/537.36";

    // Скрипт, который находит <video>, растягивает его на весь экран и прячет всё остальное.
    // Запускается раз в секунду, потому что страница может перерисоваться сама.
    private static final String ISOLATE_JS =
            "(function(){"
                    + "if(window.__frostInstalled)return;window.__frostInstalled=true;"
                    + "function imp(el,css){for(var k in css){el.style.setProperty(k,css[k],'important');}}"
                    + "function run(){"
                    + "var v=document.querySelector('video');"
                    + "if(!v)return;"
                    + "var el=v;"
                    + "while(el&&el!==document.body&&el.parentElement){"
                    + "var p=el.parentElement;"
                    + "for(var i=0;i<p.children.length;i++){"
                    + "var s=p.children[i];"
                    + "if(s!==el&&s.tagName!=='SCRIPT'&&s.tagName!=='STYLE'&&s.tagName!=='LINK'){"
                    + "s.style.setProperty('display','none','important');}}"
                    + "if(el!==v){imp(el,{'transform':'none','filter':'none','contain':'none',"
                    + "'overflow':'visible','margin':'0','padding':'0','border':'0','max-width':'none',"
                    + "'max-height':'none'});}"
                    + "el=p;}"
                    + "imp(document.documentElement,{'background':'#000','overflow':'hidden'});"
                    + "imp(document.body,{'background':'#000','overflow':'hidden','margin':'0','padding':'0'});"
                    + "imp(v,{'position':'fixed','top':'0','left':'0','width':'100vw','height':'100vh',"
                    + "'z-index':'2147483647','background':'#000','object-fit':'contain','display':'block'});"
                    + "v.removeAttribute('controls');"
                    + "if(v.muted){v.muted=false;}"
                    + "if(v.volume===0){v.volume=1;}"
                    + "if(v.paused&&!window.__frostUserPaused){var r=v.play();if(r&&r.catch){r.catch(function(){});}}"
                    + "}"
                    + "run();setInterval(run,1000);"
                    + "})();";

    // Пауза / продолжить по кнопке ОК или Play/Pause на пульте.
    private static final String TOGGLE_JS =
            "(function(){var v=document.querySelector('video');if(!v)return;"
                    + "if(v.paused){window.__frostUserPaused=false;var r=v.play();if(r&&r.catch){r.catch(function(){});}}"
                    + "else{window.__frostUserPaused=true;v.pause();}})();";

    private static final long RELOAD_DELAY_MS = 5000;

    private WebView webView;
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUi();
        createWebView();
        if (savedInstanceState == null) {
            webView.loadUrl(START_URL);
        } else {
            webView.restoreState(savedInstanceState);
        }
    }

    private void createWebView() {
        webView = new WebView(this);
        webView.setBackgroundColor(Color.BLACK);
        webView.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        webView.setFocusable(false);
        webView.setFocusableInTouchMode(false);
        setContentView(webView);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setUserAgentString(USER_AGENT);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setBuiltInZoomControls(false);
        s.setSupportZoom(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(webView, true);

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String scheme = request.getUrl().getScheme();
                // Любые не-http ссылки (intent:, приложения VK и т.п.) блокируем.
                return scheme == null || !(scheme.equals("http") || scheme.equals("https"));
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(ISOLATE_JS, null);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) {
                    scheduleReload();
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // Движок WebView упал (бывает на слабых приставках): пересоздаём и грузим заново.
                recreateWebView();
                return true;
            }
        });
    }

    private void recreateWebView() {
        if (webView != null) {
            ViewGroup parent = (ViewGroup) webView.getParent();
            if (parent != null) {
                parent.removeView(webView);
            }
            webView.destroy();
        }
        createWebView();
        webView.loadUrl(START_URL);
    }

    private void scheduleReload() {
        handler.removeCallbacksAndMessages(null);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (webView != null) {
                    webView.loadUrl(START_URL);
                }
            }
        }, RELOAD_DELAY_MS);
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (event.getRepeatCount() == 0) {
                    webView.evaluateJavascript(TOGGLE_JS, null);
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                finish();
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemUi();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (webView != null) {
            webView.saveState(outState);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
        }
    }

    @Override
    protected void onPause() {
        // Звук не должен продолжать играть, когда приложение свернули.
        if (webView != null) {
            webView.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
