package com.frostalgia.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.view.Gravity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;

/**
 * Полноэкранный плеер одного ТВ-канала: открывает страницу канала в WebView
 * и оставляет на экране только видео.
 */
public class MainActivity extends Activity {

    // Какую страницу открывать при запуске. Чтобы поменять канал/страницу, правится только эта строка.
    private static final String START_URL = "https://live.vkvideo.ru/frostalgia";

    // Подпись браузера всегда с НАСТОЯЩЕЙ версией движка WebView: если выдавать старый движок
    // за новый Chrome, сайт присылает код, который он плохо тянет.
    // Мобильная версия обычно легче для слабых приставок, десктопная даёт полноценную страницу.
    private static String buildUserAgent(String defaultUa, boolean mobile) {
        String ver = "113";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("Chrome/(\\d+)").matcher(defaultUa);
        if (m.find()) {
            ver = m.group(1);
        }
        if (mobile) {
            return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/" + ver + ".0.0.0 Mobile Safari/537.36";
        }
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
                + "Chrome/" + ver + ".0.0.0 Safari/537.36";
    }

    private static final String[] QUALITY_VALUES = {"auto", "720", "480", "360", "240"};
    private static final String[] QUALITY_LABELS = {"Авто", "720p", "480p", "360p", "240p"};

    // Скрипт изоляции плеера лежит в app/src/main/assets/isolate.js

    private static final long RELOAD_DELAY_MS = 5000;

    // Через сколько убрать заставку, даже если видео так и не найдено (чтобы не висеть вечно).
    private static final long SPLASH_TIMEOUT_MS = 25000;

    // Не грузить картинки и шрифты: для видео они не нужны, а страницу VK это сильно ускоряет.
    // Если вдруг что-то перестанет работать, поставьте false.
    private static final boolean BLOCK_IMAGES_AND_FONTS = true;

    // Счётчики и аналитика, которые тоже тормозят запуск.
    private static final String[] BLOCKED_HOSTS = {
            "mc.yandex.ru", "mc.yandex.com", "top-fwz1.mail.ru", "counter.yadro.ru",
            "www.googletagmanager.com", "www.google-analytics.com"
    };

    private SharedPreferences prefs;
    private String defaultUa = "";
    private boolean longPressHandled = false;
    private boolean qualityApplied = false;
    private FrameLayout root;
    private TextView splash;
    private int lastInjectBucket = -1;
    private WebView webView;
    private String isolateJs = "";
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUi();
        isolateJs = readAsset("isolate.js");
        prefs = getSharedPreferences("settings", MODE_PRIVATE);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        setContentView(root);

        splash = new TextView(this);
        splash.setText("Frostalgia ТВ\nЗагрузка…");
        splash.setTextColor(Color.WHITE);
        splash.setTextSize(26);
        splash.setGravity(Gravity.CENTER);
        splash.setBackgroundColor(Color.BLACK);

        createWebView();
        root.addView(splash, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        handler.postDelayed(hideSplashRunnable, SPLASH_TIMEOUT_MS);
        if (savedInstanceState == null) {
            webView.loadUrl(START_URL);
        } else {
            webView.restoreState(savedInstanceState);
        }
    }

    private void createWebView() {
        webView = new WebView(this);
        webView.setBackgroundColor(Color.BLACK);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        webView.setFocusable(false);
        webView.setFocusableInTouchMode(false);
        // Заставка (если она уже есть) остаётся поверх WebView.
        root.addView(webView, 0);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        defaultUa = WebSettings.getDefaultUserAgent(this);
        s.setUserAgentString(buildUserAgent(defaultUa, isMobile()));
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setBuiltInZoomControls(false);
        s.setSupportZoom(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(webView, true);

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                // Скрипт идемпотентный: пробуем несколько раз по ходу загрузки,
                // чтобы спрятать лишнее как только появится плеер.
                int bucket = newProgress / 15;
                if (bucket != lastInjectBucket && newProgress > 0) {
                    lastInjectBucket = bucket;
                    view.evaluateJavascript(isolateJs, null);
                }
            }
        });
        webView.addJavascriptInterface(new Bridge(), "FrostBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String scheme = request.getUrl().getScheme();
                // Любые не-http ссылки (intent:, приложения VK и т.п.) блокируем.
                return scheme == null || !(scheme.equals("http") || scheme.equals("https"));
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                lastInjectBucket = -1;
                qualityApplied = false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(isolateJs, null);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (shouldBlock(request)) {
                    return new WebResourceResponse("text/plain", "UTF-8", 204, "No Content",
                            new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
                }
                return null;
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

    private final Runnable reloadRunnable = new Runnable() {
        @Override
        public void run() {
            if (webView != null) {
                webView.loadUrl(START_URL);
            }
        }
    };

    private final Runnable hideSplashRunnable = new Runnable() {
        @Override
        public void run() {
            if (splash != null && splash.getParent() != null) {
                root.removeView(splash);
            }
        }
    };

    private void scheduleReload() {
        handler.removeCallbacks(reloadRunnable);
        handler.postDelayed(reloadRunnable, RELOAD_DELAY_MS);
    }

    private boolean shouldBlock(WebResourceRequest request) {
        Uri uri = request.getUrl();
        String host = uri.getHost();
        if (host != null) {
            for (String h : BLOCKED_HOSTS) {
                if (host.equals(h)) {
                    return true;
                }
            }
        }
        if (BLOCK_IMAGES_AND_FONTS && !request.isForMainFrame()) {
            String path = uri.getPath();
            if (path != null) {
                String p = path.toLowerCase();
                return p.endsWith(".png") || p.endsWith(".jpg") || p.endsWith(".jpeg")
                        || p.endsWith(".gif") || p.endsWith(".webp") || p.endsWith(".avif")
                        || p.endsWith(".svg") || p.endsWith(".ico") || p.endsWith(".woff")
                        || p.endsWith(".woff2") || p.endsWith(".ttf") || p.endsWith(".otf");
            }
        }
        return false;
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
                // Короткое нажатие ОК: пауза (в onKeyUp), долгое: настройки.
                if (event.getRepeatCount() == 0) {
                    longPressHandled = false;
                    event.startTracking();
                }
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (event.getRepeatCount() == 0) {
                    togglePause();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_MENU:
                showSettings();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_INFO:
                showStats();
                return true;
            case KeyEvent.KEYCODE_BACK:
                finish();
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    @Override
    public boolean onKeyLongPress(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            longPressHandled = true;
            showSettings();
            return true;
        }
        return super.onKeyLongPress(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (!longPressHandled) {
                togglePause();
            }
            longPressHandled = false;
            return true;
        }
        return super.onKeyUp(keyCode, event);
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

    private boolean isMobile() {
        return prefs == null || !"desktop".equals(prefs.getString("ua", "mobile"));
    }

    private String quality() {
        return prefs == null ? "auto" : prefs.getString("quality", "auto");
    }

    private String qualityLabel() {
        String q = quality();
        for (int i = 0; i < QUALITY_VALUES.length; i++) {
            if (QUALITY_VALUES[i].equals(q)) {
                return QUALITY_LABELS[i];
            }
        }
        return QUALITY_LABELS[0];
    }

    private void togglePause() {
        webView.evaluateJavascript("window.__frostToggle ? window.__frostToggle() : ''",
                new android.webkit.ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        if (value != null && value.length() > 2) {
                            Toast.makeText(MainActivity.this, value.replace("\"", ""),
                                    Toast.LENGTH_SHORT).show();
                        }
                    }
                });
    }

    private void showSettings() {
        String[] items = {
                "Версия сайта: " + (isMobile() ? "мобильная" : "десктопная"),
                "Качество видео: " + qualityLabel(),
                "Статистика воспроизведения",
                "Закрыть"
        };
        new AlertDialog.Builder(this)
                .setTitle("Настройки")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) {
                            chooseSiteVersion();
                        } else if (which == 1) {
                            chooseQuality();
                        } else if (which == 2) {
                            showStats();
                        }
                    }
                })
                .show();
    }

    private void chooseSiteVersion() {
        String[] items = {"Мобильная (легче для слабых ТВ)", "Десктопная"};
        new AlertDialog.Builder(this)
                .setTitle("Версия сайта")
                .setSingleChoiceItems(items, isMobile() ? 0 : 1, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        boolean mobile = which == 0;
                        if (mobile != isMobile()) {
                            prefs.edit().putString("ua", mobile ? "mobile" : "desktop").apply();
                            webView.getSettings().setUserAgentString(buildUserAgent(defaultUa, mobile));
                            showSplash();
                            webView.loadUrl(START_URL);
                        }
                    }
                })
                .show();
    }

    private void chooseQuality() {
        int checked = 0;
        for (int i = 0; i < QUALITY_VALUES.length; i++) {
            if (QUALITY_VALUES[i].equals(quality())) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("Качество видео")
                .setSingleChoiceItems(QUALITY_LABELS, checked, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        prefs.edit().putString("quality", QUALITY_VALUES[which]).apply();
                        applyQuality(true);
                    }
                })
                .show();
    }

    /** Просит скрипт выбрать качество в меню плеера VK. manual: показывать сообщение и об успехе. */
    private void applyQuality(boolean manual) {
        if (webView == null) {
            return;
        }
        webView.evaluateJavascript("window.__frostSetQuality && window.__frostSetQuality('"
                + quality() + "'," + manual + ")", null);
    }

    private void showSplash() {
        if (splash != null && splash.getParent() == null) {
            root.addView(splash, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        handler.removeCallbacks(hideSplashRunnable);
        handler.postDelayed(hideSplashRunnable, SPLASH_TIMEOUT_MS);
    }

    /** Показывает версию движка и статистику воспроизведения (кнопка «вверх» на пульте). */
    private void showStats() {
        final String engine = webView.getSettings().getUserAgentString();
        webView.evaluateJavascript("window.__frostStats ? window.__frostStats() : 'нет данных'",
                new android.webkit.ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        String v = value == null ? "" : value.replace("\"", "");
                        Toast.makeText(MainActivity.this, v + "\n" + engine, Toast.LENGTH_LONG).show();
                    }
                });
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    /** Мост для сообщений от скрипта (показываются на экране, если плеер не найден). */
    private class Bridge {
        /** Видео найдено и растянуто на весь экран: убираем заставку. */
        @JavascriptInterface
        public void ready() {
            runOnUiThread(hideSplashRunnable);
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (!qualityApplied && !"auto".equals(quality())) {
                        qualityApplied = true;
                        // Даём плееру пару секунд, чтобы отрисовать своё меню.
                        handler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                applyQuality(false);
                            }
                        }, 3000);
                    }
                }
            });
        }

        @JavascriptInterface
        public void report(final String message) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                }
            });
        }
    }
}
