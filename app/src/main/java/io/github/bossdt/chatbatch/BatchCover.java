package io.github.bossdt.chatbatch;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.IdentityHashMap;
import java.util.Map;

final class BatchCover {
    private final FrameLayout content;
    private final FrameLayout cover;
    private final LinearLayout actions;
    private final LinearLayout buttons;
    private final TextView progress;
    private final TextView resume;
    private final TextView deleteChecked;
    private final TextView stop;
    private final LinearLayout.LayoutParams progressParams;
    private final ViewTreeObserver.OnGlobalLayoutListener align = this::alignStrip;
    private final Map<View, Integer> previousAccessibility = new IdentityHashMap<>();
    private Runnable onResume;
    private Runnable onEnd;
    private Runnable onDeleteChecked;

    BatchCover(FrameLayout content, Runnable onStop) {
        this.content = content;
        Context context = content.getContext();
        cover = new FrameLayout(context);
        cover.setClickable(true);
        cover.setTranslationZ(dp(16));
        cover.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        actions = new LinearLayout(context);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPaddingRelative(dp(12), 0, dp(4), 0);
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.rgb(232, 250, 248));
        background.setCornerRadius(dp(14));
        actions.setBackground(background);
        FrameLayout.LayoutParams stripParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        stripParams.setMarginStart(dp(86));
        stripParams.setMarginEnd(dp(12));
        cover.addView(actions, stripParams);

        progress = new TextView(context);
        progress.setGravity(Gravity.CENTER_VERTICAL);
        progress.setTextColor(Color.rgb(0, 89, 92));
        progress.setTextSize(13);
        progress.setMaxLines(2);
        progress.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        progressParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        actions.addView(progress, progressParams);

        HorizontalScrollView buttonScroll = new HorizontalScrollView(context);
        buttonScroll.setHorizontalScrollBarEnabled(false);
        buttons = new LinearLayout(context);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        buttonScroll.addView(buttons, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        actions.addView(buttonScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        resume = addButton("继续删除", true);
        resume.setVisibility(View.GONE);
        resume.setOnClickListener(ignored -> {
            if (onResume != null) onResume.run();
        });
        deleteChecked = addButton("删除已检查", true);
        deleteChecked.setVisibility(View.GONE);
        deleteChecked.setOnClickListener(ignored -> {
            if (onDeleteChecked != null) onDeleteChecked.run();
        });
        stop = addButton("停止", false);
        stop.setOnClickListener(ignored -> {
            if (onEnd != null) onEnd.run();
            else onStop.run();
        });
    }

    private TextView addButton(String label, boolean accent) {
        Button button = new Button(content.getContext());
        button.setText(label);
        button.setTextSize(13);
        button.setSingleLine(true);
        button.setMinimumHeight(dp(44));
        button.setMinHeight(dp(44));
        button.setTextColor(accent ? Color.WHITE : Color.rgb(0, 89, 92));
        button.setBackgroundTintList(ColorStateList.valueOf(accent
                ? Color.rgb(0, 112, 114) : Color.rgb(204, 235, 231)));
        button.setMinimumWidth(dp(44));
        button.setPaddingRelative(dp(8), 0, dp(8), 0);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMarginStart(dp(4));
        buttons.addView(button, params);
        return button;
    }

    void show(String message) {
        onResume = null;
        onEnd = null;
        onDeleteChecked = null;
        showDeleteChecked(false);
        if (resume.getVisibility() != View.GONE) {
            resume.setVisibility(View.GONE);
            stop.setText("停止");
        }
        showStrip(message);
    }

    void showPaused(String message, Runnable onResume, Runnable onEnd) {
        showPaused(message, onResume, onEnd, null);
    }

    void showPaused(String message, Runnable onResume, Runnable onEnd, Runnable onDeleteChecked) {
        this.onResume = onResume;
        this.onEnd = onEnd;
        this.onDeleteChecked = onDeleteChecked;
        if (resume.getVisibility() != View.VISIBLE) {
            resume.setVisibility(View.VISIBLE);
            stop.setText("结束");
        }
        showDeleteChecked(onDeleteChecked != null);
        showStrip(message);
    }

    private void showDeleteChecked(boolean visible) {
        int visibility = visible ? View.VISIBLE : View.GONE;
        if (deleteChecked.getVisibility() == visibility) return;
        deleteChecked.setVisibility(visibility);
        actions.setOrientation(visible ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        actions.setGravity(visible ? Gravity.END : Gravity.CENTER_VERTICAL);
        actions.setPaddingRelative(dp(12), visible ? dp(5) : 0, dp(4), 0);
        progressParams.weight = visible ? 0f : 1f;
        progressParams.gravity = visible ? Gravity.START : Gravity.CENTER_VERTICAL;
        progress.setLayoutParams(progressParams);
    }

    private void showStrip(String message) {
        if (!TextUtils.equals(progress.getText(), message)) progress.setText(message);
        if (cover.getParent() != null) return;
        for (int i = 0; i < content.getChildCount(); i++) {
            View child = content.getChildAt(i);
            previousAccessibility.put(child, child.getImportantForAccessibility());
            child.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        content.addView(cover, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        content.getViewTreeObserver().addOnGlobalLayoutListener(align);
        alignStrip();
        cover.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
    }

    void hide() {
        onResume = null;
        onEnd = null;
        onDeleteChecked = null;
        if (cover.getParent() == content) {
            ViewTreeObserver observer = content.getViewTreeObserver();
            if (observer.isAlive()) observer.removeOnGlobalLayoutListener(align);
            content.removeView(cover);
        }
        for (Map.Entry<View, Integer> entry : previousAccessibility.entrySet()) {
            View view = entry.getKey();
            if (view.getImportantForAccessibility()
                    == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) {
                view.setImportantForAccessibility(entry.getValue());
            }
        }
        previousAccessibility.clear();
    }

    private void alignStrip() {
        int[] position = new int[2];
        cover.getLocationInWindow(position);
        int contentTop = position[1];
        View header = ChatLayout.header(content);
        int top;
        if (header != null) {
            header.getLocationInWindow(position);
            top = position[1] - contentTop
                    + Math.max(0, (header.getHeight() - actions.getHeight()) / 2);
        } else {
            top = statusBarBottom() - contentTop + dp(4);
        }
        top = Math.max(0, top);
        if (actions.getTranslationY() != top) actions.setTranslationY(top);
    }

    private int statusBarBottom() {
        WindowInsets window = content.getRootWindowInsets();
        if (window == null) return 0;
        if (Build.VERSION.SDK_INT >= 30) {
            Insets insets = window.getInsets(WindowInsets.Type.statusBars()
                    | WindowInsets.Type.displayCutout());
            return insets.top;
        }
        return window.getSystemWindowInsetTop();
    }

    private int dp(int dp) {
        return Math.round(dp * content.getResources().getDisplayMetrics().density);
    }
}
