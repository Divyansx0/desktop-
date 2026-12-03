package com.example.deskbrowser;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.print.PrintAttributes;
import android.print.PrintManager;
import android.provider.MediaStore;
import android.text.Html;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.webkit.*;
import android.widget.*;

import androidx.webkit.ProfileStore;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final String START = "https://start.invalid/";
    private static final int FILE_REQUEST = 1;
    private static final String[] AD_HOSTS = {
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
        "google-analytics.com", "adnxs.com", "taboola.com", "outbrain.com", "criteo.com",
        "amazon-adsystem.com", "pubmatic.com", "rubiconproject.com", "scorecardresearch.com",
        "popads.net", "adsterra.com", "propellerads.com"
    };

    /** WebView that exposes its full content size, for full-page screenshots. */
    static class Page extends WebView {
        boolean isPrivate;
        Page(Context c) { super(c); }
        int fullWidth() { return computeHorizontalScrollRange(); }
        int fullHeight() { return computeVerticalScrollRange(); }
    }

    private final List<Page> tabs = new ArrayList<>();
    private Page web;
    private SharedPreferences prefs;
    private LinearLayout root, toolbar, keys, findBar;
    private FrameLayout stage, pages;
    private View trackpad, fullVideo;
    private TextView cursor, tabButton;
    private EditText address;
    private ProgressBar progress;
    private ValueCallback<Uri[]> fileCallback;
    private WebChromeClient.CustomViewCallback videoCallback;
    private String mobileAgent, privateProfile;
    private volatile boolean adBlock;
    private boolean fullScreen, hoverMode, ctrl, alt, shift;
    private float cursorX = 200, cursorY = 200;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        WebView.enableSlowWholeDocumentDraw(); // must run before any WebView exists
        prefs = getSharedPreferences("browser", MODE_PRIVATE);
        adBlock = prefs.getBoolean("ads", true);
        mobileAgent = WebSettings.getDefaultUserAgent(this);
        deleteOldPrivateProfiles();
        privateProfile = "private-" + System.currentTimeMillis();
        buildUi();
        Uri link = getIntent().getData();
        newTab(link != null ? link.toString() : START, false);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getData() != null) newTab(intent.getData().toString(), false);
    }

    // ---------- UI ----------

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView button(String label, View.OnClickListener action) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextSize(18);
        b.setGravity(Gravity.CENTER);
        b.setMinWidth(dp(42));
        b.setMinHeight(dp(44));
        b.setPadding(dp(6), 0, dp(6), 0);
        b.setFocusable(false);
        b.setOnClickListener(action);
        return b;
    }

    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets i = android.os.Build.VERSION.SDK_INT >= 30
                    ? insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime())
                    : insets.getSystemWindowInsets();
            v.setPadding(i.left, i.top, i.right, i.bottom);
            return insets;
        });

        toolbar = new LinearLayout(this);
        toolbar.addView(button("‹", v -> { if (web.canGoBack()) web.goBack(); }));
        toolbar.addView(button("›", v -> { if (web.canGoForward()) web.goForward(); }));
        toolbar.addView(button("⌂", v -> go(web, START)));
        address = new EditText(this);
        address.setSingleLine(true);
        address.setHint("Search or type address");
        address.setTextSize(15);
        address.setSelectAllOnFocus(true);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        address.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        address.setOnEditorActionListener((v, id, e) -> {
            open(address.getText().toString());
            return true;
        });
        toolbar.addView(address, new LinearLayout.LayoutParams(0, -2, 1));
        toolbar.addView(button("⟳", v -> reload()));
        tabButton = button("[1]", v -> showTabs());
        toolbar.addView(tabButton);
        toolbar.addView(button("⋮", v -> showMenu()));
        root.addView(toolbar);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        root.addView(progress, new LinearLayout.LayoutParams(-1, dp(3)));

        findBar = new LinearLayout(this);
        findBar.setVisibility(View.GONE);
        EditText query = new EditText(this);
        query.setSingleLine(true);
        query.setHint("Find in page");
        query.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) { web.findAllAsync(s.toString()); }
            public void afterTextChanged(android.text.Editable s) {}
        });
        findBar.addView(query, new LinearLayout.LayoutParams(0, -2, 1));
        findBar.addView(button("↑", v -> web.findNext(false)));
        findBar.addView(button("↓", v -> web.findNext(true)));
        findBar.addView(button("✕", v -> { web.clearMatches(); findBar.setVisibility(View.GONE); }));
        root.addView(findBar);

        stage = new FrameLayout(this);
        pages = new FrameLayout(this);
        stage.addView(pages, new FrameLayout.LayoutParams(-1, -1));
        cursor = new TextView(this);
        cursor.setText("➤");
        cursor.setRotation(-135);
        cursor.setTextSize(20);
        cursor.setTextColor(Color.RED);
        cursor.setVisibility(View.GONE);
        stage.addView(cursor, new FrameLayout.LayoutParams(-2, -2));
        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));

        trackpad = buildTrackpad();
        trackpad.setVisibility(View.GONE);
        root.addView(trackpad, new LinearLayout.LayoutParams(-1, dp(180)));
        keys = buildKeyboard();
        keys.setVisibility(View.GONE);
        root.addView(keys);
        setContentView(root);
    }

    // ---------- Tabs ----------

    private Page newTab(String url, boolean isPrivate) {
        if (isPrivate && !WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            toast("Update Android System WebView to use private tabs");
            return null;
        }
        Page p = new Page(this);
        p.isPrivate = isPrivate;
        // The profile has to be chosen before the WebView is used.
        if (isPrivate) WebViewCompat.setProfile(p, privateProfile);
        setup(p);
        tabs.add(p);
        pages.addView(p, new FrameLayout.LayoutParams(-1, -1));
        select(p);
        if (url != null) go(p, url);
        return p;
    }

    private void go(Page p, String url) {
        if (url.startsWith(START)) showStart(p);
        else p.loadUrl(url);
    }

    private void select(Page p) {
        if (web != null) web.clearMatches();
        web = p;
        for (Page t : tabs) t.setVisibility(t == p ? View.VISIBLE : View.GONE);
        findBar.setVisibility(View.GONE);
        progress.setVisibility(View.INVISIBLE);
        tabButton.setText("[" + tabs.size() + "]");
        showAddress(p.getUrl());
        toolbar.setBackgroundColor(p.isPrivate ? 0xFFD9CCF2 : 0xFFF1F3F4);
    }

    private void showAddress(String url) {
        address.setText(url == null || url.startsWith(START) ? "" : url);
    }

    private void close(Page p) {
        int index = tabs.indexOf(p);
        if (index < 0) return;
        tabs.remove(p);
        pages.removeView(p);
        Page next = p != web ? web : tabs.isEmpty() ? null : tabs.get(Math.max(0, index - 1));
        if (p == web) web = null;
        p.destroy();
        if (next == null) newTab(START, false);
        else select(next);
    }

    private void showTabs() {
        String[] names = new String[tabs.size()];
        for (int i = 0; i < names.length; i++) {
            Page t = tabs.get(i);
            names[i] = (t == web ? "● " : "") + (t.isPrivate ? "[Private] " : "")
                    + (t.getTitle() == null ? "New tab" : t.getTitle());
        }
        new AlertDialog.Builder(this).setTitle("Tabs")
                .setItems(names, (d, i) -> select(tabs.get(i)))
                .setPositiveButton("New tab", (d, w) -> newTab(START, false))
                .setNeutralButton("Private tab", (d, w) -> newTab(START, true))
                .setNegativeButton("Close current", (d, w) -> close(web))
                .show();
    }

    private void deleteOldPrivateProfiles() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return;
        ProfileStore store = ProfileStore.getInstance();
        for (String name : new ArrayList<>(store.getAllProfileNames())) {
            if (name.startsWith("private-")) {
                try { store.deleteProfile(name); } catch (IllegalStateException ignored) { }
            }
        }
    }

    // ---------- Web engine ----------

    private void setup(Page p) {
        WebSettings s = p.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setSupportMultipleWindows(true);
        s.setAllowFileAccess(false);
        applyMode(p);

        p.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                String scheme = u.getScheme();
                if ("http".equals(scheme) || "https".equals(scheme)) return false;
                if ("mailto".equals(scheme) || "tel".equals(scheme) || "upi".equals(scheme)) {
                    if (r.hasGesture()) start(new Intent(Intent.ACTION_VIEW, u));
                }
                return true;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                String host = r.getUrl().getHost();
                if (adBlock && !r.isForMainFrame() && host != null) {
                    for (String ad : AD_HOSTS) {
                        if (host.equals(ad) || host.endsWith("." + ad)) {
                            return new WebResourceResponse("text/plain", "utf-8",
                                    new ByteArrayInputStream(new byte[0]));
                        }
                    }
                }
                return null;
            }

            @Override
            public void onPageStarted(WebView v, String url, Bitmap icon) {
                if (url.equals(START)) return;
                if (v == web) showAddress(url);
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (url.startsWith(START)) {
                    if (v == web) showAddress(url);
                    return;
                }
                inject((Page) v);
                if (v == web) showAddress(url);
                if (!((Page) v).isPrivate && url.startsWith("http")) {
                    addEntry("history", v.getTitle(), url);
                }
            }
        });

        p.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView v, int value) {
                if (v != web) return;
                progress.setProgress(value);
                progress.setVisibility(value < 100 ? View.VISIBLE : View.INVISIBLE);
            }

            @Override
            public boolean onCreateWindow(WebView v, boolean dialog, boolean gesture, android.os.Message msg) {
                if (!gesture) return false;
                Page child = newTab(null, ((Page) v).isPrivate);
                if (child == null) return false;
                ((WebView.WebViewTransport) msg.obj).setWebView(child);
                msg.sendToTarget();
                return true;
            }

            @Override
            public void onCloseWindow(WebView v) { close((Page) v); }

            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                try {
                    startActivityForResult(params.createIntent(), FILE_REQUEST);
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback cb) {
                fullVideo = view;
                videoCallback = cb;
                ((FrameLayout) getWindow().getDecorView()).addView(view, new FrameLayout.LayoutParams(-1, -1));
            }

            @Override
            public void onHideCustomView() {
                if (fullVideo == null) return;
                ((FrameLayout) getWindow().getDecorView()).removeView(fullVideo);
                fullVideo = null;
                videoCallback.onCustomViewHidden();
            }
        });

        p.setDownloadListener((url, agent, disposition, mime, length) -> {
            if (!url.startsWith("http")) {
                toast("This kind of download is not supported");
                return;
            }
            String name = URLUtil.guessFileName(url, disposition, mime);
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
            CookieManager jar = p.isPrivate
                    ? ProfileStore.getInstance().getOrCreateProfile(privateProfile).getCookieManager()
                    : CookieManager.getInstance();
            String cookie = jar.getCookie(url);
            if (cookie != null) r.addRequestHeader("Cookie", cookie);
            r.addRequestHeader("User-Agent", agent);
            r.setMimeType(mime);
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
            toast("Downloading " + name);
        });

        p.setOnTouchListener((v, e) -> {
            if (!hoverMode) return false;
            hover(e.getX(), e.getY());
            return true;
        });
    }

    private void open(String text) {
        text = text.trim();
        if (text.isEmpty()) return;
        String url;
        if (text.startsWith("http://") || text.startsWith("https://")) url = text;
        else if (text.contains(".") && !text.contains(" ")) url = "https://" + text;
        else url = prefs.getString("search", "https://www.google.com/search?q=") + Uri.encode(text);
        web.loadUrl(url);
        web.requestFocus();
        ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(address.getWindowToken(), 0);
    }

    private void reload() {
        String url = web.getUrl();
        if (url == null || url.startsWith(START)) showStart(web);
        else web.reload();
    }

    private void applyMode(Page p) {
        WebSettings s = p.getSettings();
        boolean desktop = prefs.getBoolean("desktop", true);
        if (desktop) {
            String version = "130.0.0.0";
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("Chrome/([0-9.]+)").matcher(mobileAgent);
            if (m.find()) version = m.group(1);
            s.setUserAgentString("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/"
                    + version + " Safari/537.36");
        } else {
            s.setUserAgentString(mobileAgent);
        }
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setTextZoom(desktop ? 100 : prefs.getInt("zoom", 100));
    }

    /** Applies desktop width, zoom and dark page after a page loads. */
    private void inject(Page p) {
        if (prefs.getBoolean("desktop", true)) {
            int width = prefs.getInt("width", 1280) * 100 / prefs.getInt("zoom", 100);
            p.evaluateJavascript("(function(){var m=document.querySelector('meta[name=viewport]');"
                    + "if(!m){m=document.createElement('meta');m.name='viewport';document.head.appendChild(m);}"
                    + "m.content='width=" + width + "';})()", null);
        }
        String css = prefs.getBoolean("dark", false)
                ? "html{filter:invert(1) hue-rotate(180deg);background:#fff}"
                  + "img,video,canvas,iframe{filter:invert(1) hue-rotate(180deg)}"
                : "";
        p.evaluateJavascript("(function(){var s=document.getElementById('desk-dark');"
                + "if(!s){s=document.createElement('style');s.id='desk-dark';document.documentElement.appendChild(s);}"
                + "s.textContent=" + JSONObject.quote(css) + ";})()", null);
    }

    private void applyToAll() {
        for (Page p : tabs) {
            applyMode(p);
            String url = p.getUrl();
            if (url != null && !url.startsWith(START)) p.reload();
        }
    }

    // ---------- Start page, history, bookmarks ----------

    private void showStart(WebView v) {
        StringBuilder html = new StringBuilder("<html><head><title>Start</title>"
                + "<meta name='viewport' content='width=device-width'><style>body{font-family:sans-serif;padding:24px}"
                + "a{display:block;padding:14px;margin:8px 0;background:#eef1f5;border-radius:8px;"
                + "color:#123;text-decoration:none}</style></head><body><h2>Desk Browser</h2>");
        JSONArray list = load("start");
        if (list.length() == 0) html.append("<p>Use Menu, then Add to start page, to pin sites here.</p>");
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            html.append("<a href=\"").append(Html.escapeHtml(o.optString("u"))).append("\">")
                    .append(Html.escapeHtml(o.optString("t"))).append("</a>");
        }
        v.loadDataWithBaseURL(START, html.append("</body></html>").toString(), "text/html", "utf-8", START);
    }

    private JSONArray load(String key) {
        try { return new JSONArray(prefs.getString(key, "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    private void addEntry(String key, String title, String url) {
        try {
            JSONArray old = load(key), list = new JSONArray();
            list.put(new JSONObject().put("t", title == null || title.isEmpty() ? url : title).put("u", url));
            for (int i = 0; i < old.length() && list.length() < 200; i++) {
                if (!url.equals(old.getJSONObject(i).optString("u"))) list.put(old.getJSONObject(i));
            }
            prefs.edit().putString(key, list.toString()).apply();
        } catch (Exception ignored) { }
    }

    private void showList(String key, String title) {
        JSONArray list = load(key);
        String[] names = new String[list.length()];
        for (int i = 0; i < names.length; i++) {
            JSONObject o = list.optJSONObject(i);
            names[i] = o.optString("t") + "\n" + o.optString("u");
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle(title)
                .setNegativeButton("Close", null)
                .setNeutralButton("Clear all", (d, w) -> prefs.edit().remove(key).apply());
        if (names.length == 0) b.setMessage("Nothing here yet");
        else b.setItems(names, (d, i) -> web.loadUrl(list.optJSONObject(i).optString("u")));
        b.show();
    }

    // ---------- Menu ----------

    private String mark(String label, boolean on) { return label + (on ? ":  ON" : ":  off"); }

    private void toggle(String key, boolean fallback) {
        prefs.edit().putBoolean(key, !prefs.getBoolean(key, fallback)).apply();
    }

    private void showMenu() {
        String[] items = {
            mark("Desktop mode", prefs.getBoolean("desktop", true)),
            mark("Ad blocker", adBlock),
            mark("Dark page", prefs.getBoolean("dark", false)),
            mark("PC keyboard", keys.getVisibility() == View.VISIBLE),
            mark("Hover mode", hoverMode),
            mark("Trackpad", trackpad.getVisibility() == View.VISIBLE),
            "Zoom (" + prefs.getInt("zoom", 100) + "%)",
            "Desktop width (" + prefs.getInt("width", 1280) + ")",
            "New tab", "New private tab", "Bookmark this page", "Bookmarks", "History", "Downloads",
            "Share", "Find in page", "Translate", "Screenshot / PDF / Print", "Full screen",
            "Add to start page", "Open in another browser", "Settings"
        };
        new AlertDialog.Builder(this).setTitle(web.getTitle()).setItems(items, (d, i) -> {
            String url = web.getUrl();
            boolean realPage = url != null && url.startsWith("http") && !url.startsWith(START);
            if (!realPage && (i == 10 || i == 14 || i == 16 || i == 19 || i == 20)) {
                toast("Open a website first");
                return;
            }
            switch (i) {
                case 0: toggle("desktop", true); applyToAll(); break;
                case 1: toggle("ads", true); adBlock = !adBlock; web.reload(); break;
                case 2: toggle("dark", false); for (Page p : tabs) inject(p); break;
                case 3: keys.setVisibility(keys.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE); break;
                case 4:
                    hoverMode = !hoverMode;
                    toast(hoverMode ? "Touch now moves the mouse pointer without clicking" : "Hover mode off");
                    break;
                case 5:
                    boolean show = trackpad.getVisibility() != View.VISIBLE;
                    trackpad.setVisibility(show ? View.VISIBLE : View.GONE);
                    cursor.setVisibility(show ? View.VISIBLE : View.GONE);
                    break;
                case 6: choose("Zoom", "zoom", new int[]{50, 75, 90, 100, 110, 125, 150, 200}); break;
                case 7: choose("Desktop width", "width", new int[]{1024, 1280, 1440, 1920}); break;
                case 8: newTab(START, false); break;
                case 9: newTab(START, true); break;
                case 10: addEntry("bookmarks", web.getTitle(), url); toast("Bookmarked"); break;
                case 11: showList("bookmarks", "Bookmarks"); break;
                case 12: showList("history", "History"); break;
                case 13: start(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)); break;
                case 14:
                    start(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, url), "Share"));
                    break;
                case 15: findBar.setVisibility(View.VISIBLE); findBar.getChildAt(0).requestFocus(); break;
                case 16: translate(url); break;
                case 17: capture(); break;
                case 18: setFullScreen(true); break;
                case 19: addEntry("start", web.getTitle(), url); toast("Added to start page"); break;
                case 20: start(Intent.createChooser(new Intent(Intent.ACTION_VIEW, Uri.parse(url)), "Open with")); break;
                case 21: settings(); break;
            }
        }).show();
    }

    private void choose(String title, String key, int[] values) {
        String[] names = new String[values.length];
        for (int i = 0; i < values.length; i++) names[i] = String.valueOf(values[i]);
        new AlertDialog.Builder(this).setTitle(title).setItems(names, (d, i) -> {
            prefs.edit().putInt(key, values[i]).apply();
            applyToAll();
        }).show();
    }

    private void translate(String url) {
        String[] names = {"Hindi", "English", "Bengali", "Tamil", "Telugu", "Marathi"};
        String[] codes = {"hi", "en", "bn", "ta", "te", "mr"};
        new AlertDialog.Builder(this).setTitle("Translate to").setItems(names, (d, i) ->
                web.loadUrl("https://translate.google.com/translate?sl=auto&tl=" + codes[i]
                        + "&u=" + Uri.encode(url))).show();
    }

    private void settings() {
        String[] items = {"Search with Google", "Search with Bing", "Search with DuckDuckGo",
                "Clear history, cookies and cache"};
        String[] engines = {"https://www.google.com/search?q=", "https://www.bing.com/search?q=",
                "https://duckduckgo.com/?q="};
        new AlertDialog.Builder(this).setTitle("Settings").setItems(items, (d, i) -> {
            if (i < 3) {
                prefs.edit().putString("search", engines[i]).apply();
            } else {
                prefs.edit().remove("history").apply();
                CookieManager.getInstance().removeAllCookies(null);
                WebStorage.getInstance().deleteAllData();
                web.clearCache(true);
                toast("Cleared");
            }
        }).show();
    }

    // ---------- Screenshot, PDF, print ----------

    private void capture() {
        String[] items = {"Screenshot: visible area", "Screenshot: full page", "Save as PDF / Print"};
        new AlertDialog.Builder(this).setItems(items, (d, i) -> {
            if (i == 2) print();
            else screenshot(i == 1);
        }).show();
    }

    private void print() {
        String name = "Page-" + System.currentTimeMillis();
        ((PrintManager) getSystemService(PRINT_SERVICE)).print(name,
                web.createPrintDocumentAdapter(name),
                new PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build());
    }

    private void screenshot(boolean full) {
        try {
            int w = full ? Math.max(web.getWidth(), web.fullWidth()) : web.getWidth();
            int h = full ? Math.max(web.getHeight(), web.fullHeight()) : web.getHeight();
            // Very long pages are scaled down so the phone does not run out of memory.
            float scale = (float) Math.min(1.0, Math.sqrt(16_000_000.0 / ((double) w * h)));
            Bitmap bitmap = Bitmap.createBitmap((int) (w * scale), (int) (h * scale), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            canvas.scale(scale, scale);
            if (!full) canvas.translate(-web.getScrollX(), -web.getScrollY());
            web.draw(canvas);

            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, "Shot-" + System.currentTimeMillis() + ".png");
            values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
            values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/DeskBrowser");
            Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
            bitmap.recycle();
            toast("Saved in Gallery: Pictures/DeskBrowser");
        } catch (Exception | OutOfMemoryError e) {
            toast("Screenshot failed");
        }
    }

    // ---------- PC keyboard ----------

    private LinearLayout buildKeyboard() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        String[][] rows = {
            {"Esc", "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12"},
            {"Tab", "Ctrl", "Alt", "Shift", "A", "C", "V", "X", "Z", "F"},
            {"←", "↑", "↓", "→", "Home", "End", "PgUp", "PgDn", "Del", "⌫", "Enter"}
        };
        for (String[] row : rows) {
            LinearLayout line = new LinearLayout(this);
            for (String k : row) line.addView(button(k, v -> press(k, (TextView) v)));
            HorizontalScrollView scroll = new HorizontalScrollView(this);
            scroll.addView(line);
            box.addView(scroll);
        }
        return box;
    }

    private void press(String k, TextView view) {
        if (k.equals("Ctrl") || k.equals("Alt") || k.equals("Shift")) {
            boolean on;
            if (k.equals("Ctrl")) on = ctrl = !ctrl;
            else if (k.equals("Alt")) on = alt = !alt;
            else on = shift = !shift;
            view.setBackgroundColor(on ? 0xFFB3D4FF : Color.TRANSPARENT);
            return;
        }
        String name;
        switch (k) {
            case "Esc": name = "ESCAPE"; break;
            case "←": name = "DPAD_LEFT"; break;
            case "↑": name = "DPAD_UP"; break;
            case "↓": name = "DPAD_DOWN"; break;
            case "→": name = "DPAD_RIGHT"; break;
            case "Home": name = "MOVE_HOME"; break;
            case "End": name = "MOVE_END"; break;
            case "PgUp": name = "PAGE_UP"; break;
            case "PgDn": name = "PAGE_DOWN"; break;
            case "Del": name = "FORWARD_DEL"; break;
            case "⌫": name = "DEL"; break;
            default: name = k.toUpperCase(java.util.Locale.ROOT);
        }
        int code = KeyEvent.keyCodeFromString("KEYCODE_" + name);
        int meta = (ctrl ? KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON : 0)
                | (alt ? KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON : 0)
                | (shift ? KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON : 0);
        long now = SystemClock.uptimeMillis();
        web.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta));
        web.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta));
    }

    // ---------- Trackpad and hover ----------

    private View buildTrackpad() {
        TextView pad = new TextView(this);
        pad.setText("Trackpad: drag to move, tap to click, two fingers to scroll");
        pad.setGravity(Gravity.CENTER);
        pad.setBackgroundColor(0xFFDDE1E7);
        final float[] last = new float[2];
        final float[] moved = new float[1];
        pad.setOnTouchListener((v, e) -> {
            float x = e.getX(0), y = e.getY(0);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: moved[0] = 0; break;
                case MotionEvent.ACTION_POINTER_DOWN: moved[0] += 1000; break;
                case MotionEvent.ACTION_MOVE:
                    float dx = x - last[0], dy = y - last[1];
                    moved[0] += Math.abs(dx) + Math.abs(dy);
                    if (e.getPointerCount() > 1) {
                        web.scrollBy((int) (-dx * 2), (int) (-dy * 2));
                    } else {
                        cursorX = Math.max(0, Math.min(web.getWidth() - 1, cursorX + dx * 1.5f));
                        cursorY = Math.max(0, Math.min(web.getHeight() - 1, cursorY + dy * 1.5f));
                        cursor.setX(cursorX);
                        cursor.setY(cursorY);
                        hover(cursorX, cursorY);
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    if (moved[0] < dp(8)) click(cursorX, cursorY);
                    break;
                // After a finger lifts, skip to the finger that stays, so the pointer does not jump.
                case MotionEvent.ACTION_POINTER_UP:
                    int stay = e.getActionIndex() == 0 ? 1 : 0;
                    x = e.getX(stay);
                    y = e.getY(stay);
                    break;
            }
            last[0] = x;
            last[1] = y;
            return true;
        });
        return pad;
    }

    private void click(float x, float y) {
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent up = MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP, x, y, 0);
        // onTouchEvent skips the touch listener, so clicks still work in hover mode.
        web.onTouchEvent(down);
        web.onTouchEvent(up);
        down.recycle();
        up.recycle();
    }

    private void hover(float x, float y) {
        MotionEvent.PointerProperties prop = new MotionEvent.PointerProperties();
        prop.id = 0;
        prop.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords at = new MotionEvent.PointerCoords();
        at.x = x;
        at.y = y;
        long now = SystemClock.uptimeMillis();
        MotionEvent e = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE, 1,
                new MotionEvent.PointerProperties[]{prop}, new MotionEvent.PointerCoords[]{at},
                0, 0, 1, 1, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        web.dispatchGenericMotionEvent(e);
        e.recycle();
    }

    // ---------- System ----------

    @SuppressWarnings("deprecation")
    private void setFullScreen(boolean on) {
        fullScreen = on;
        toolbar.setVisibility(on ? View.GONE : View.VISIBLE);
        getWindow().getDecorView().setSystemUiVisibility(on
                ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                  | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        if (on) toast("Press Back to leave full screen");
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (fullVideo != null) web.getWebChromeClient().onHideCustomView();
        else if (fullScreen) setFullScreen(false);
        else if (web.canGoBack()) web.goBack();
        else if (tabs.size() > 1) close(web);
        else super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == FILE_REQUEST && fileCallback != null) {
            fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            fileCallback = null;
        }
    }

    private void start(Intent intent) {
        try { startActivity(intent); }
        catch (Exception e) { toast("No app can open this"); }
    }

    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }
}
