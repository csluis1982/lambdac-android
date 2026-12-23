package lambdac.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputType;
import android.text.Layout;
import android.text.TextWatcher;
import android.view.Gravity;
import android.widget.EditText;

/** Text editor with line numbers and one highlighted error line. */
final class CodeEditor extends EditText {
    private final Paint numbers = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint error = new Paint();
    private final int pad;
    private int errorLine = 0;

    /** Real monospace font: on Samsung phones a custom system font replaces Typeface.MONOSPACE. */
    static Typeface mono() {
        java.io.File f = new java.io.File("/system/fonts/DroidSansMono.ttf");
        try {
            if (f.canRead()) return Typeface.createFromFile(f);
        } catch (RuntimeException e) {
            // fall back to the system's choice
        }
        return Typeface.MONOSPACE;
    }

    CodeEditor(Context c) {
        super(c);
        pad = Math.round(10 * getResources().getDisplayMetrics().density);
        // "visible password" stops autocorrect, smart quotes and double-space-to-full-stop
        setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        setTypeface(mono());
        setTextSize(15);
        setGravity(Gravity.TOP | Gravity.START);
        setBackground(null);
        setTextColor(c.getColor(R.color.ink));
        setHintTextColor(c.getColor(R.color.muted));
        setHint("square x = x * x;\nsquare 7");
        setContentDescription("Program source");
        numbers.setTypeface(mono());
        numbers.setTextAlign(Paint.Align.RIGHT);
        numbers.setColor(c.getColor(R.color.muted));
        error.setColor(c.getColor(R.color.error_bg));
        numbers.setTextSize(getTextSize() * 0.8f);
        gutter();
        addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int d) { }
            public void onTextChanged(CharSequence s, int a, int b, int d) { }
            public void afterTextChanged(Editable s) { errorLine = 0; gutter(); }
        });
    }

    private void gutter() {
        int digits = Math.max(2, String.valueOf(getLineCount()).length());
        int left = Math.round(numbers.measureText("0") * digits) + 2 * pad;
        if (left != getPaddingLeft()) setPadding(left, pad, pad, pad);
    }

    void insert(String s) {
        int a = Math.max(0, getSelectionStart()), b = Math.max(0, getSelectionEnd());
        getText().replace(Math.min(a, b), Math.max(a, b), s);
    }

    void showError(int line) {
        errorLine = line;
        int pos = 0;
        String s = getText().toString();
        for (int i = 1; i < line; i++) {
            int nl = s.indexOf('\n', pos);
            if (nl < 0) break;
            pos = nl + 1;
        }
        setSelection(pos);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        Layout l = getLayout();
        if (l != null) {
            CharSequence s = getText();
            int line = 0, top = getExtendedPaddingTop();
            int from = getScrollY() - getLineHeight(), to = getScrollY() + getHeight() + getLineHeight();
            for (int i = 0; i < l.getLineCount(); i++) {
                int start = l.getLineStart(i);
                boolean first = start == 0 || s.charAt(start - 1) == '\n';
                if (first) line++;
                int y = top + l.getLineTop(i);
                if (y > to) break;
                if (y < from) continue;
                if (line == errorLine) canvas.drawRect(0, y, getWidth(), top + l.getLineBottom(i), error);
                if (first) canvas.drawText(String.valueOf(line), getPaddingLeft() - pad, top + l.getLineBaseline(i), numbers);
            }
        }
        super.onDraw(canvas);
    }
}
