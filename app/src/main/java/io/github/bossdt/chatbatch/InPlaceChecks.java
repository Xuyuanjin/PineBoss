package io.github.bossdt.chatbatch;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

final class InPlaceChecks {
    private final FrameLayout content;
    private final FrameLayout overlay;
    private final Consumer<View> onToggle;
    private final List<Slot> slots = new ArrayList<>();
    private final Rect listBounds = new Rect();
    private final Rect rowBounds = new Rect();
    private final Rect appliedClip = new Rect();
    private final Point listOrigin = new Point();
    private final int[] listScreen = new int[2];
    private final int[] overlayScreen = new int[2];
    private final int size;
    private final int inset;

    InPlaceChecks(FrameLayout content, Consumer<View> onToggle) {
        this.content = content;
        this.onToggle = onToggle;
        overlay = new FrameLayout(content.getContext());
        overlay.setClickable(false);
        overlay.setFocusable(false);
        overlay.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        float density = content.getResources().getDisplayMetrics().density;
        size = Math.round(44 * density);
        inset = Math.round(5 * density);
        overlay.setElevation(Math.round(3 * density));
    }

    void show(ViewGroup list, Predicate<View> eligible, Predicate<View> checked) {
        if (overlay.getParent() == null) {
            content.addView(overlay, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        if (overlay.getWidth() == 0 || overlay.getHeight() == 0
                || !list.getGlobalVisibleRect(listBounds, listOrigin)) {
            clearSlotsFrom(0);
            return;
        }

        // Map the visible rectangles from the common root's coordinates into the overlay.
        list.getLocationOnScreen(listScreen);
        overlay.getLocationOnScreen(overlayScreen);
        int offsetX = listScreen[0] - listOrigin.x - overlayScreen[0];
        int offsetY = listScreen[1] - listOrigin.y - overlayScreen[1];
        listBounds.offset(offsetX, offsetY);
        if (!listBounds.intersect(0, 0, overlay.getWidth(), overlay.getHeight())
                || listBounds.width() < size) {
            clearSlotsFrom(0);
            return;
        }
        if (!listBounds.equals(appliedClip)) {
            appliedClip.set(listBounds);
            overlay.setClipBounds(appliedClip);
        }

        boolean rightToLeft = list.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        int used = 0;
        for (int i = 0; i < list.getChildCount(); i++) {
            View row = list.getChildAt(i);
            if (!row.getGlobalVisibleRect(rowBounds) || !eligible.test(row)) continue;
            rowBounds.offset(offsetX, offsetY);
            if (!rowBounds.intersect(listBounds) || rowBounds.height() < size
                    || rowBounds.width() < size) continue;
            int margin = Math.min(inset, rowBounds.width() - size);
            int left = rightToLeft ? rowBounds.right - margin - size : rowBounds.left + margin;
            int top = rowBounds.top + (rowBounds.height() - size) / 2;
            Slot slot = used == slots.size() ? addSlot() : slots.get(used);
            slot.bind(row, checked.test(row), left, top, rightToLeft);
            used++;
        }
        clearSlotsFrom(used);
    }

    void hide() {
        clearSlotsFrom(0);
        if (overlay.getParent() == content) content.removeView(overlay);
        appliedClip.setEmpty();
    }

    private Slot addSlot() {
        Slot slot = new Slot();
        slots.add(slot);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(size, size,
                Gravity.TOP | Gravity.LEFT);
        overlay.addView(slot.check, params);
        return slot;
    }

    private void clearSlotsFrom(int used) {
        for (int i = used; i < slots.size(); i++) {
            Slot slot = slots.get(i);
            if (slot.row == null) continue;
            slot.cancelTouch();
            slot.row = null;
            slot.check.setVisibility(View.INVISIBLE);
            slot.check.setContentDescription(null);
        }
    }

    private final class Slot {
        final CheckBox check = new CheckBox(content.getContext());
        View row;
        boolean staleTouch;

        Slot() {
            int teal = Color.rgb(0, 125, 127);
            int darkTeal = Color.rgb(0, 99, 102);
            Drawable icon = check.getButtonDrawable();
            if (icon != null && icon.getIntrinsicWidth() > 0) {
                int iconInset = Math.max(0, (size - icon.getIntrinsicWidth()) / 2);
                check.setButtonDrawable(new InsetDrawable(icon, iconInset, 0, iconInset, 0));
            }
            check.setButtonTintList(new ColorStateList(
                    new int[][]{{android.R.attr.state_checked}, {}},
                    new int[]{teal, darkTeal}));
            GradientDrawable background = new GradientDrawable();
            background.setShape(GradientDrawable.OVAL);
            background.setColor(Color.argb(237, 240, 255, 254));
            check.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(Color.argb(40, 0, 125, 127)), background, null));
            check.setGravity(Gravity.CENTER_VERTICAL);
            check.setVisibility(View.INVISIBLE);
            check.setOnTouchListener((ignored, event) -> {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) staleTouch = false;
                if (!staleTouch || event.getActionMasked() != MotionEvent.ACTION_UP) return false;
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                check.onTouchEvent(cancel);
                cancel.recycle();
                return true;
            });
            check.setOnClickListener(ignored -> {
                View boundRow = row;
                if (boundRow != null) onToggle.accept(boundRow);
            });
        }

        void cancelTouch() {
            staleTouch = true;
            check.cancelPendingInputEvents();
            check.setPressed(false);
        }

        void bind(View row, boolean checked, int left, int top, boolean rightToLeft) {
            String name = ChatLayout.text(row, "tv_name");
            boolean nameChanged = !TextUtils.equals(check.getContentDescription(), name);
            if (this.row != row || nameChanged) {
                // A finger down on the old binding must not toggle the row that took its place.
                cancelTouch();
                this.row = row;
            }
            int direction = rightToLeft ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR;
            if (check.getLayoutDirection() != direction) check.setLayoutDirection(direction);
            if (nameChanged) check.setContentDescription(name);
            if (check.getTranslationX() != left) check.setTranslationX(left);
            if (check.getTranslationY() != top) check.setTranslationY(top);
            if (check.isChecked() != checked) check.setChecked(checked);
            if (check.getVisibility() != View.VISIBLE) check.setVisibility(View.VISIBLE);
        }
    }
}
