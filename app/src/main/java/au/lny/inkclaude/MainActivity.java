package au.lny.inkclaude;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.view.Gravity;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;

/**
 * Ink Claude: claude.ai in an e-ink friendly shell for the Mudita Kompakt.
 * Email login (no Google needed), microphone passed through to Claude, a Speak button,
 * photo/file uploads. Closes fully when you leave it, except mid-login.
 */
public class MainActivity extends Activity {

    private static final String HOME = "https://claude.ai/new";

    private static final int REQ_SPEECH = 1;
    private static final int REQ_FILE = 2;
    private static final int REQ_MIC = 3;

    // Injected into every page: black and white, no motion, bigger text.
    private static final String INK_CSS =
            "html{filter:grayscale(1) contrast(1.3)!important;background:#fff!important}"
            + "*,*::before,*::after{animation:none!important;transition:none!important;"
            + "scroll-behavior:auto!important;caret-color:#000!important;box-shadow:none!important}"
            + "video{display:none!important}"
            + "body{font-size:17px!important}";

    private static final String INJECT_JS =
            "(function(){if(document.getElementById('ink-claude-style'))return;"
            + "var s=document.createElement('style');s.id='ink-claude-style';"
            + "s.textContent=" + jsString(INK_CSS) + ";"
            + "(document.head||document.documentElement).appendChild(s);})();";

    // Fallback when no speech app is installed: press claude.ai's own mic button.
    private static final String PRESS_MIC_JS =
            "(function(){var b=[].slice.call(document.querySelectorAll('button')).find(function(x){"
            + "var l=((x.getAttribute('aria-label')||'')+' '+(x.title||'')).toLowerCase();"
            + "return /dictat|voice|microphone|speak|record/.test(l);});"
            + "if(b){b.click();return 'ok';}return 'none';})();";

    private WebView web;
    private TextView status;
    private TextView speak;

    private ValueCallback<Uri[]> fileCallback;
    private PermissionRequest pendingMic;
    private boolean awayForResult = false; // speech or file picker open: don't close the app

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        try {
            setContentView(R.layout.activity_main);
        } catch (Exception e) {
            TextView msg = new TextView(this);
            msg.setGravity(Gravity.CENTER);
            msg.setPadding(48, 48, 48, 48);
            msg.setTextSize(18);
            msg.setText("This phone is missing Android System WebView, which this app needs.");
            setContentView(msg);
            return;
        }

        web = findViewById(R.id.web);
        status = findViewById(R.id.status);
        speak = findViewById(R.id.speak);

        findViewById(R.id.back).setOnClickListener(v -> goBack());
        findViewById(R.id.newchat).setOnClickListener(v -> web.loadUrl(HOME));
        findViewById(R.id.update).setOnClickListener(v -> {
            String current = web.getUrl();
            if (current == null || current.isEmpty() || current.startsWith("about:")) {
                web.loadUrl(HOME);
            } else {
                web.reload();
            }
        });
        speak.setOnClickListener(v -> speak());
        status.setOnClickListener(v -> web.loadUrl(HOME));

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false); // so Claude can play its voice replies
        s.setSupportMultipleWindows(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setTextZoom(105);
        // Look like normal mobile Chrome so claude.ai serves the full site, not "get the app".
        String ua = s.getUserAgentString();
        if (ua != null) {
            s.setUserAgentString(ua.replace("; wv", "").replace("Version/4.0 ", ""));
        }

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(web, true);

        web.setWebChromeClient(new InkChrome());
        web.setWebViewClient(new InkClient());

        Uri link = linkFrom(getIntent());
        web.loadUrl(link != null ? link.toString() : HOME);
    }

    // A tapped sign-in link from Claude's email, while the app is already open.
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        Uri link = linkFrom(intent);
        if (link != null && web != null) web.loadUrl(link.toString());
    }

    private static Uri linkFrom(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return null;
        Uri data = intent.getData();
        return (data != null && isClaude(data)) ? data : null;
    }

    // ---------- Speaking ----------

    private void speak() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Talk to Claude");
        if (i.resolveActivity(getPackageManager()) != null) {
            setSpeaking(true);
            awayForResult = true;
            try {
                startActivityForResult(i, REQ_SPEECH);
                return;
            } catch (ActivityNotFoundException ignored) {
                awayForResult = false;
                setSpeaking(false);
            }
        }
        // No offline speech app: use claude.ai's own mic button instead.
        ensureMicPermission();
        web.evaluateJavascript(PRESS_MIC_JS, result -> {
            if (result == null || !result.contains("ok")) {
                toast("Open a chat, then tap Speak again");
            }
        });
    }

    private void setSpeaking(boolean on) {
        speak.setBackgroundResource(on ? R.drawable.ink_button_on : R.drawable.ink_button);
        speak.setTextColor(on ? 0xFFFFFFFF : 0xFF000000);
    }

    /** Types the spoken words into Claude's message box (you still tap send). */
    private void insertIntoComposer(String text) {
        String js = "(function(t){var el=document.querySelector('div[contenteditable=\"true\"]')"
                + "||document.querySelector('textarea');if(!el)return 'none';el.focus();"
                + "if(el.tagName==='TEXTAREA'){var v=el.value;el.value=v+(v?' ':'')+t;"
                + "el.dispatchEvent(new Event('input',{bubbles:true}));}"
                + "else{document.execCommand('insertText',false,t);}return 'ok';})("
                + jsString(text) + ");";
        web.evaluateJavascript(js, result -> {
            if (result == null || !result.contains("ok")) toast("Open a chat first");
        });
    }

    private void ensureMicPermission() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode != REQ_MIC) return;
        boolean ok = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (pendingMic != null) {
            if (ok) pendingMic.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
            else pendingMic.deny();
            pendingMic = null;
        }
        if (!ok) toast("Microphone is off for this app");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        awayForResult = false;
        if (requestCode == REQ_SPEECH) {
            setSpeaking(false);
            if (resultCode == RESULT_OK && data != null) {
                ArrayList<String> words = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
                if (words != null && !words.isEmpty()) insertIntoComposer(words.get(0));
            }
        } else if (requestCode == REQ_FILE && fileCallback != null) {
            fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
            fileCallback = null;
        }
    }

    // ---------- Web ----------

    private class InkChrome extends WebChromeClient {

        // claude.ai asks for the microphone (dictation / voice): allow it for Claude only.
        @Override
        public void onPermissionRequest(PermissionRequest request) {
            runOnUiThread(() -> {
                boolean wantsMic = false;
                for (String r : request.getResources()) {
                    if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) wantsMic = true;
                }
                if (!wantsMic || !isClaude(request.getOrigin())) {
                    request.deny();
                    return;
                }
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    request.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
                } else {
                    pendingMic = request;
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                }
            });
        }

        // Attach photos and files to a chat.
        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                         FileChooserParams params) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = callback;
            try {
                awayForResult = true;
                startActivityForResult(params.createIntent(), REQ_FILE);
            } catch (ActivityNotFoundException e) {
                awayForResult = false;
                fileCallback = null;
                toast("No file picker on this phone");
                return false;
            }
            return true;
        }
    }

    private class InkClient extends WebViewClient {

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (!request.isForMainFrame()) return false;
            return handleNavigation(request.getUrl());
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            inject(view);
        }

        @Override
        public void onPageCommitVisible(WebView view, String url) {
            inject(view);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            inject(view);
            status.setVisibility(View.GONE);
            CookieManager.getInstance().flush();
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame()) {
                status.setText("Couldn't connect.\n\nTap Update to try again.");
                status.setVisibility(View.VISIBLE);
            }
        }
    }

    /** Returns true if we handled (blocked or sent elsewhere) the navigation. */
    private boolean handleNavigation(Uri uri) {
        String scheme = uri.getScheme();
        if (scheme == null) return true;
        if (!scheme.equals("https") && !scheme.equals("http")) return true; // intent:// etc.

        if (isClaude(uri)) return false;

        String host = uri.getHost() == null ? "" : uri.getHost();
        if (host.equals("accounts.google.com")) {
            toast("Google sign-in won't work here. Use your email instead.");
            return true;
        }
        // Cloudflare's "are you human" check and Anthropic pages stay inside.
        if (host.endsWith("cloudflare.com") || host.endsWith("anthropic.com")) return false;

        openExternal(uri);
        return true;
    }

    private static boolean isClaude(Uri uri) {
        if (uri == null) return false;
        String host = uri.getHost();
        return host != null && (host.equals("claude.ai") || host.endsWith(".claude.ai"));
    }

    /** Login screens stay open when you switch to your email to grab the code or link. */
    private boolean onLoginPage() {
        if (web == null || web.getUrl() == null) return false;
        Uri u = Uri.parse(web.getUrl());
        String p = u.getPath() == null ? "" : u.getPath();
        return isClaude(u) && (p.startsWith("/login") || p.startsWith("/magic-link")
                || p.startsWith("/verify") || p.startsWith("/onboarding"));
    }

    private void openExternal(Uri uri) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, uri);
            i.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            toast("No browser on this phone to open that link");
        }
    }

    private void inject(WebView view) {
        view.evaluateJavascript(INJECT_JS, null);
    }

    private void goBack() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            finish();
        }
    }

    @Override
    public void onBackPressed() {
        goBack();
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    // ---------- Lifecycle: nothing runs in the background ----------

    @Override
    protected void onPause() {
        super.onPause();
        if (web != null) {
            CookieManager.getInstance().flush();
            if (!awayForResult) {
                web.onPause();
                web.pauseTimers();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) {
            web.resumeTimers();
            web.onResume();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Leaving the app closes it fully, so the mic and connection stop with it.
        // Exceptions: the speech/file picker is open, or you're mid-login.
        if (!isFinishing() && !awayForResult && !onLoginPage()) finishAndRemoveTask();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            CookieManager.getInstance().flush();
            web.stopLoading();
            web.loadUrl("about:blank");
            web.removeAllViews();
            web.destroy();
            web = null;
        }
        super.onDestroy();
        if (isFinishing()) android.os.Process.killProcess(android.os.Process.myPid());
    }

    private static String jsString(String s) {
        return "'" + s.replace("\\", "\\\\").replace("'", "\\'")
                .replace("\n", "\\n").replace("\r", "") + "'";
    }
}
