package cn.zzydd.app.fuck_campus_run;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.view.Gravity;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.PopupWindow;
import android.widget.TextView;

final class RangeInput extends EditText {
    private final String message;
    private PopupWindow errorBubble;

    RangeInput(Context context, int min, int max) {
        super(context);
        message = "请输入 " + min + " 到 " + max + " 之间的数值";
        setCompoundDrawablePadding(Ui.dp(context, 4));
    }

    @Override protected void onTextChanged(CharSequence s, int start, int before, int count) {
        super.onTextChanged(s, start, before, count);
        if (errorBubble != null) setOutOfRange(false);
    }

    void setOutOfRange(boolean invalid) {
        if (invalid == (errorBubble != null)) return;
        if (!invalid) {
            errorBubble.dismiss();
            errorBubble = null;
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0);
            return;
        }

        Context c = getContext();
        TextView text = Ui.text(c, message, 14, R.color.range_error_text, false);
        Ui.pad(text, 14, 9);
        text.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        int width = getRootView().getWidth() - Ui.dp(c, 24);
        text.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED);

        GradientDrawable shape = Ui.bg(c, R.color.range_error_surface, 14);
        shape.setStroke(Ui.dp(c, 1), c.getColor(R.color.range_error_outline));
        int gap = Ui.dp(c, 5);
        errorBubble = new PopupWindow(text, text.getMeasuredWidth(), text.getMeasuredHeight() + 2 * gap, false);
        errorBubble.setBackgroundDrawable(new InsetDrawable(shape, 0, gap, 0, gap));
        errorBubble.setElevation(Ui.dp(c, 4));
        errorBubble.setTouchable(false);
        errorBubble.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
        setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_range_error, 0);
        errorBubble.showAsDropDown(this, 0, 0, Gravity.END);
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (errorBubble != null) {
            info.setContentInvalid(true);
            info.setError(message);
        }
    }

    @Override protected void onDetachedFromWindow() {
        setOutOfRange(false);
        super.onDetachedFromWindow();
    }
}
