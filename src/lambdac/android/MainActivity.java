package lambdac.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import lambdac.CompileError;
import lambdac.Compiler;

public final class MainActivity extends Activity {
    private static final String[] TABS = {"Output", "C", "NASM", "AST", "IR", "Tokens"};
    private static final String[] KEYS = {"λ", ".", "=", ";", "(", ")", "\"", "+", "-", "*", "/", "%", "<", ">", "==", "!=", "++", "if ", "then ", "else ", "let ", "in "};
    private static final int OPEN = 1, SAVE = 2, MAX_OUTPUT = 200_000;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private CodeEditor editor;
    private TextView title, runButton, output, code;
    private ScrollView outputScroll, codeScroll;
    private LinearLayout results;
    private final TextView[] tabs = new TextView[TABS.length];
    private int tab = 0;
    private String saved = "", name = "untitled.lmb";
    private Interpreter running;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (Build.VERSION.SDK_INT >= 29) getWindow().setNavigationBarContrastEnforced(false);
        LinearLayout root = column();
        root.setBackgroundColor(getColor(R.color.bg));

        LinearLayout bar = row();
        bar.setPadding(dp(16), dp(6), dp(8), dp(6));
        title = label("", 17, R.color.ink);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(button("Examples", R.color.accent, 0, this::showExamples));
        runButton = button("Run", R.color.on_accent, R.color.accent, v -> runOrStop());
        bar.addView(runButton);
        TextView more = button("⋮", R.color.ink, 0, this::showMenu);
        more.setContentDescription("More options");
        bar.addView(more);
        root.addView(bar);

        editor = new CodeEditor(this);
        root.addView(editor, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout keys = row();
        for (String k : KEYS) keys.addView(button(k.trim(), R.color.ink, 0, v -> editor.insert(k)));
        root.addView(strip(keys));

        results = column();
        LinearLayout tabRow = row();
        for (int i = 0; i < TABS.length; i++) {
            int n = i;
            tabs[i] = button(TABS[i], R.color.muted, 0, v -> select(n));
            tabRow.addView(tabs[i]);
        }
        results.addView(strip(tabRow));
        output = codeText();
        outputScroll = new ScrollView(this);
        outputScroll.addView(output);
        results.addView(outputScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        code = codeText();
        HorizontalScrollView wide = new HorizontalScrollView(this);
        wide.addView(code);
        codeScroll = new ScrollView(this);
        codeScroll.addView(wide);
        results.addView(codeScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(results, new LinearLayout.LayoutParams(-1, 0, 1));

        // keep clear of the system bars and the keyboard; hide results while typing
        root.setOnApplyWindowInsetsListener((v, in) -> {
            boolean typing;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets b = in.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(b.left, b.top, b.right, b.bottom);
                typing = in.isVisible(WindowInsets.Type.ime());
            } else {
                v.setPadding(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(),
                        in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
                typing = in.getSystemWindowInsetBottom() > dp(120);
            }
            results.setVisibility(typing ? View.GONE : View.VISIBLE);
            return in;
        });
        setContentView(root);

        SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        String draft = prefs.getString("draft", null);
        if (draft == null) load("basics.lmb", asset("examples/basics.lmb"));
        else {
            load(prefs.getString("name", name), draft);
            saved = prefs.getString("saved", draft);
        }
        select(0);
    }

    @Override
    protected void onPause() {
        super.onPause();
        getPreferences(MODE_PRIVATE).edit().putString("draft", source()).putString("name", name).putString("saved", saved).apply();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (running != null) running.stop();
    }

    // ------------------------------------------------------------- compile and run

    private String source() { return editor.getText().toString(); }

    private Compiler.Result compile() {
        try {
            return Compiler.compile(source(), name);
        } catch (CompileError e) {
            if (e.line() > 0) editor.showError(e.line());
            message("Error on " + e);
        } catch (StackOverflowError e) {
            message("The program is nested too deeply to compile.");
        }
        return null;
    }

    private void message(String s) {
        output.setText(s);
        output.setTextColor(getColor(R.color.error));
        select(0);
    }

    private void runOrStop() {
        if (running != null) { running.stop(); return; }
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(editor.getWindowToken(), 0);
        Compiler.Result r = compile();
        if (r == null) return;
        select(0);
        output.setText("");
        output.setTextColor(getColor(R.color.ink));
        StringBuilder pending = new StringBuilder();
        int[] total = {0};
        Interpreter it = new Interpreter(r.ir(), s -> {
            synchronized (pending) {
                if (total[0] > MAX_OUTPUT) return;
                total[0] += s.length() + 1;
                if (total[0] > MAX_OUTPUT) pending.append("… more output not shown\n");
                else pending.append(s).append('\n');
            }
        });
        running = it;
        setRunning(true);
        Runnable flush = new Runnable() {
            public void run() {
                synchronized (pending) {
                    if (pending.length() > 0) { output.append(pending.toString()); pending.setLength(0); }
                }
                if (running == it) ui.postDelayed(this, 100);
            }
        };
        ui.post(flush);
        new Thread(null, () -> {
            String end;
            long t0 = System.nanoTime();
            try {
                it.run();
                end = null;
            } catch (Interpreter.RuntimeError e) {
                end = "runtime error: " + e.getMessage();
            } catch (Interpreter.Stopped e) {
                end = "Stopped.";
            }
            long ms = (System.nanoTime() - t0) / 1_000_000;
            String error = end;
            ui.post(() -> {
                running = null;
                flush.run();
                setRunning(false);
                android.text.SpannableString s = new android.text.SpannableString(error != null ? error : "Finished in " + ms + " ms");
                s.setSpan(new android.text.style.ForegroundColorSpan(getColor(error != null ? R.color.error : R.color.muted)), 0, s.length(), 0);
                output.append(s);
                outputScroll.post(() -> outputScroll.fullScroll(View.FOCUS_DOWN));
            });
        }, "lambdac-run", Interpreter.STACK_BYTES).start();
    }

    private void setRunning(boolean on) {
        runButton.setText(on ? "Stop" : "Run");
    }

    private void select(int n) {
        if (n > 0) {
            Compiler.Result r = compile();
            if (r == null) return;
            code.setText(n == 1 ? r.c() : n == 2 ? r.nasm() : n == 3 ? r.astDump() : n == 4 ? r.irDump() : r.tokenDump());
            codeScroll.scrollTo(0, 0);
        }
        tab = n;
        outputScroll.setVisibility(n == 0 ? View.VISIBLE : View.GONE);
        codeScroll.setVisibility(n == 0 ? View.GONE : View.VISIBLE);
        for (int i = 0; i < tabs.length; i++) {
            tabs[i].setTextColor(getColor(i == n ? R.color.accent : R.color.muted));
            tabs[i].setTypeface(i == n ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            tabs[i].setSelected(i == n);
        }
    }

    // ------------------------------------------------------------- files and menus

    private void load(String fileName, String text) {
        name = fileName;
        title.setText(fileName);
        editor.setText(text);
        editor.setSelection(0);
        saved = source();
        output.setText("");
        if (tab != 0) select(0);
    }

    private void unlessUnsaved(Runnable action) {
        if (source().equals(saved)) { action.run(); return; }
        new AlertDialog.Builder(this).setMessage("Discard your changes to " + name + "?")
                .setPositiveButton("Discard", (d, w) -> action.run()).setNegativeButton("Keep editing", null).show();
    }

    private void showExamples(View anchor) {
        PopupMenu m = new PopupMenu(this, anchor);
        try {
            for (String f : getAssets().list("examples"))
                m.getMenu().add(f.replace(".lmb", "").replace('_', ' '))
                        .setOnMenuItemClickListener(i -> { unlessUnsaved(() -> load(f, asset("examples/" + f))); return true; });
        } catch (IOException e) {
            toast("Can't read the examples");
        }
        m.show();
    }

    private void showMenu(View anchor) {
        PopupMenu m = new PopupMenu(this, anchor);
        item(m, "New", () -> unlessUnsaved(() -> load("untitled.lmb", "")));
        item(m, "Open…", () -> unlessUnsaved(() -> startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), OPEN)));
        item(m, "Save as…", () -> startActivityForResult(
                new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, name), SAVE));
        item(m, "Copy " + TABS[tab] + (tab == 0 ? "" : " code"), () -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(
                    ClipData.newPlainText(TABS[tab], (tab == 0 ? output : code).getText().toString()));
            if (Build.VERSION.SDK_INT < 33) toast("Copied");
        });
        item(m, "Cheat sheet", () -> {
            TextView t = codeText();
            t.setText(asset("cheatsheet.txt"));
            t.setTextSize(12);
            HorizontalScrollView h = new HorizontalScrollView(this);
            h.addView(t);
            ScrollView s = new ScrollView(this);
            s.addView(h);
            new AlertDialog.Builder(this).setTitle("Cheat sheet").setView(s).setPositiveButton("Close", null).show();
        });
        m.show();
    }

    private static void item(PopupMenu m, String text, Runnable r) {
        m.getMenu().add(text).setOnMenuItemClickListener(i -> { r.run(); return true; });
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            if (request == OPEN) {
                try (InputStream in = getContentResolver().openInputStream(uri)) { load(displayName(uri), read(in)); }
            } else if (request == SAVE) {
                String text = source();
                try (OutputStream o = getContentResolver().openOutputStream(uri, "wt")) { o.write(text.getBytes(StandardCharsets.UTF_8)); }
                saved = text;
                name = displayName(uri);
                title.setText(name);
                toast("Saved " + name);
            }
        } catch (IOException | RuntimeException e) {
            toast((request == OPEN ? "Can't open the file: " : "Can't save the file: ") + e.getMessage());
        }
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        }
        return "program.lmb";
    }

    private String asset(String path) {
        try (InputStream in = getAssets().open(path)) { return read(in); }
        catch (IOException e) { return ""; }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
        return new String(b.toByteArray(), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    // ------------------------------------------------------------- view helpers

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private View strip(LinearLayout content) {
        HorizontalScrollView s = new HorizontalScrollView(this);
        s.setHorizontalScrollBarEnabled(false);
        s.setBackgroundColor(getColor(R.color.panel));
        s.addView(content);
        return s;
    }

    private TextView label(String text, int size, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(getColor(color));
        return t;
    }

    private TextView codeText() {
        TextView t = label("", 13, R.color.ink);
        t.setTypeface(CodeEditor.mono());
        t.setTextIsSelectable(true);
        t.setPadding(dp(16), dp(10), dp(16), dp(16));
        return t;
    }

    private TextView button(String text, int color, int fill, View.OnClickListener click) {
        TextView t = label(text, 15, color);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(dp(44));
        t.setMinHeight(dp(44));
        t.setPadding(dp(12), 0, dp(12), 0);
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(8));
        shape.setColor(fill == 0 ? 0 : getColor(fill));
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(8));
        mask.setColor(0xFFFFFFFF);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33808080), shape, mask));
        t.setFocusable(true);
        t.setOnClickListener(click);
        return t;
    }
}
