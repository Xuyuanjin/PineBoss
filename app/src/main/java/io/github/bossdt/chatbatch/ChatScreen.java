package io.github.bossdt.chatbatch;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

final class ChatScreen {
    private static final long VIEW_TIMEOUT = 3500;
    private static final long DELETE_TIMEOUT = 9000;
    private static final long PAGE_SETTLE = 1500;
    private static final long SCAN_TIMEOUT = 90000;
    private static final long LAYOUT_RETRY = 32;
    private static final long WINDOW_RETRY = 48;
    private static final int MAX_POSITIONS = 5000;
    private static final String DIALOG_SPACE = "[\\s\\p{Z}]*";

    private enum Phase {
        IDLE, SELECTING, SCANNING, REVIEWING, FINDING_ROW, OPENING_MENU, DELETING, PAUSED
    }

    final Activity activity;
    private final ChatLayout layout;
    private final FrameLayout content;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ViewTreeObserver.OnGlobalLayoutListener onLayout = this::refreshControls;
    private final ViewTreeObserver.OnPreDrawListener beforeDraw = this::observeFrame;
    private final ViewTreeObserver.OnWindowFocusChangeListener onWindowFocus = this::windowFocusChanged;
    private final Runnable update = this::update;
    private final LinearLayout controls;
    private final InPlaceChecks checks;
    private final BatchCover cover;
    private final TextView selectButton;
    private final TextView aiButton;
    private final TextView clearButton;
    private final TextView selectAllButton;
    private final TextView deleteButton;
    private final TextView cancelButton;

    private Phase phase = Phase.IDLE;
    private Phase resumePhase;
    private boolean closed;
    private boolean clearAll;
    private boolean reviewFromSelection;
    private boolean stopRequested;
    private boolean nativeConfirmationClicked;
    private ViewGroup list;
    private Object adapter;
    private int expectedCount;
    private int nextPosition;
    private int requestedPosition = -1;
    private int originalPosition;
    private int deleted;
    private int skippedDuplicates;
    private int totalToDelete;
    private long deadline;
    private long bottomSince;
    private long countChangedAt;
    private long scanDeadline;
    private int lastScanProgress = -1;
    private long touchStarted;
    private long releaseTouchAt;
    private float touchX;
    private float touchY;
    private final List<PopupWindow> openingPopups = new ArrayList<>();
    private PopupWindow pendingPopup;
    private Dialog nativeDialog;
    private AlertDialog reviewDialog;

    private final List<Entry> scanned = new ArrayList<>();
    private final Map<ChatLayout.Row, Integer> frequencies = new HashMap<>();
    private final TreeMap<Integer, Entry> selection = new TreeMap<>();
    private final ArrayDeque<Entry> queue = new ArrayDeque<>();

    ChatScreen(Activity activity, ChatLayout layout) {
        this.activity = activity;
        this.layout = layout;
        content = activity.findViewById(android.R.id.content);
        controls = new LinearLayout(activity);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        checks = new InPlaceChecks(content, this::toggle);
        cover = new BatchCover(content, this::stopBatch);
        aiButton = button("AI 坐席", () -> BossUi.openAiSettings(activity));
        selectButton = button("选择删除", this::startSelection);
        clearButton = button("清空", this::startScan);
        selectAllButton = button("全选删除", this::startScan);
        deleteButton = button("删除所选", this::confirmSelection);
        cancelButton = button("取消", this::reset);
        content.getViewTreeObserver().addOnGlobalLayoutListener(onLayout);
        content.getViewTreeObserver().addOnPreDrawListener(beforeDraw);
        content.getViewTreeObserver().addOnWindowFocusChangeListener(onWindowFocus);
        refreshControls();
    }

    void close() {
        closed = true;
        reset();
        ViewTreeObserver observer = content.getViewTreeObserver();
        if (observer.isAlive()) {
            observer.removeOnGlobalLayoutListener(onLayout);
            observer.removeOnPreDrawListener(beforeDraw);
            observer.removeOnWindowFocusChangeListener(onWindowFocus);
        }
        content.removeView(controls);
    }

    private TextView button(String label, Runnable action) {
        TextView view = BossUi.action(activity, label);
        view.setOnClickListener(ignored -> action.run());
        LinearLayout.LayoutParams margins = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(BossUi.ACTION_HEIGHT));
        margins.setMarginStart(dp(8));
        controls.addView(view, margins);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    ViewGroup autoReplyList() {
        return closed || phase != Phase.IDLE || !activity.hasWindowFocus()
                || ChatLayout.header(content) == null ? null : layout.list(content);
    }

    private void refreshControls() {
        if (closed) return;
        try {
            View header = ChatLayout.header(content);
            ViewGroup currentList = layout.list(content);
            boolean chat = currentList != null && header != null;
            if (!chat) {
                if (controls.getParent() == content) content.removeView(controls);
                if (phase != Phase.IDLE) finish("消息页已切换，操作结束");
                return;
            }
            if (controls.getParent() == null) {
                FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.END);
                params.setMarginEnd(dp(20));
                content.addView(controls, params);
                Log.i(ChatBatchModule.TAG, "Chat controls attached");
            }
            int[] area = new int[2];
            int[] container = new int[2];
            header.getLocationInWindow(area);
            content.getLocationInWindow(container);
            controls.setTranslationY(area[1] - container[1]
                    + (header.getHeight() - dp(BossUi.ACTION_HEIGHT)) / 2f);
            visibility(aiButton, phase == Phase.IDLE);
            visibility(selectButton, phase == Phase.IDLE);
            visibility(clearButton, phase == Phase.IDLE);
            visibility(selectAllButton, phase == Phase.SELECTING);
            visibility(deleteButton, phase == Phase.SELECTING);
            visibility(cancelButton, phase == Phase.SELECTING);
        } catch (RuntimeException e) {
            Log.e(ChatBatchModule.TAG, "Unable to resolve chat layout", e);
            close();
        }
    }

    private static void visibility(View view, boolean visible) {
        int state = visible ? View.VISIBLE : View.GONE;
        if (view.getVisibility() != state) view.setVisibility(state);
    }

    private boolean openList() {
        list = layout.list(content);
        adapter = list == null ? null : layout.adapter(list);
        expectedCount = layout.count(adapter);
        if (expectedCount == 0) {
            finish("暂无可删除会话");
            return false;
        }
        return true;
    }

    private void startSelection() {
        if (phase != Phase.IDLE) return;
        try {
            if (!openList()) return;
            phase = Phase.SELECTING;
            updateSelectionCount();
            refreshControls();
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    private boolean observeFrame() {
        try {
            if (phase == Phase.FINDING_ROW && requestedPosition >= 0
                    && activity.hasWindowFocus() && !layout.isUpdating(list)
                    && findVisible(requestedPosition) != null) {
                tick(0);
            } else if (phase == Phase.DELETING
                    && (nativeDialog == null || !nativeDialog.isShowing())
                    && layout.count(adapter) != expectedCount && !layout.isUpdating(list)) {
                tick(0);
            } else if (phase == Phase.SELECTING) {
                drawChecks();
            }
        } catch (RuntimeException e) {
            failed(e);
        }
        return true;
    }

    private void windowFocusChanged(boolean focused) {
        if (focused && (phase == Phase.FINDING_ROW || phase == Phase.DELETING)) tick(0);
    }

    private void drawChecks() {
        if (!sameList() || layout.count(adapter) < expectedCount) {
            finish("消息列表已变化，请重新勾选");
            return;
        }
        expectedCount = layout.count(adapter);
        checks.show(list, row -> layout.position(list, row) >= 0
                && ChatLayout.describe(row) != null, row -> {
            Entry selected = selection.get(layout.position(list, row));
            return selected != null && selected.row.equals(ChatLayout.describe(row));
        });
    }

    private void toggle(View row) {
        if (phase != Phase.SELECTING || row.getParent() != list) return;
        try {
            if (!sameList()) {
                finish("消息列表已变化，请重新勾选");
                return;
            }
            int position = layout.position(list, row);
            ChatLayout.Row identity = ChatLayout.describe(row);
            if (position < 0 || identity == null) return;
            Entry selected = selection.get(position);
            if (selected != null && selected.row.equals(identity)) selection.remove(position);
            else selection.put(position, new Entry(position, identity));
            updateSelectionCount();
            content.invalidate();
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    private void updateSelectionCount() {
        int size = selection.size();
        deleteButton.setText(size == 0 ? "删除所选" : "删除 (" + size + ")");
        deleteButton.setEnabled(size != 0);
        deleteButton.setAlpha(size == 0 ? 0.45f : 1f);
    }

    private void confirmSelection() {
        if (phase != Phase.SELECTING || selection.isEmpty()) return;
        try {
            int count = layout.count(adapter);
            if (!sameList() || count < expectedCount) {
                finish("消息列表已变化，请重新勾选");
                return;
            }
            expectedCount = count;
            List<Entry> chosen = new ArrayList<>(selection.values());
            for (Entry entry : chosen) {
                View visible = findVisible(entry.position);
                if (visible != null && !entry.row.equals(ChatLayout.describe(visible))) {
                    finish("部分已选会话已变化，请重新勾选");
                    return;
                }
            }
            clearAll = false;
            reviewFromSelection = true;
            showConfirmation(chosen);
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    private void startScan() {
        if (phase != Phase.IDLE && phase != Phase.SELECTING) return;
        try {
            scanAll();
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    private void scanAll() {
        boolean selecting = phase == Phase.SELECTING;
        if (!selecting && !openList()) return;
        if (!sameList()) {
            finish("消息列表已变化，请重新勾选");
            return;
        }
        clearAll = true;
        reviewFromSelection = selecting;
        originalPosition = firstVisiblePosition();
        phase = Phase.SCANNING;
        checks.hide();
        cover.show("正在统计普通会话…");
        Log.i(ChatBatchModule.TAG, "Scanning entire conversation list");
        countChangedAt = now();
        deadline = now() + VIEW_TIMEOUT;
        scanDeadline = now() + SCAN_TIMEOUT;
        refreshControls();
        tick(0);
    }

    private void cancelConfirmation() {
        reviewDialog = null;
        if (resumePhase == Phase.SCANNING) {
            if (sameList() && layout.count(adapter) == expectedCount) {
                skippedDuplicates = 0;
                pauseBatch(Phase.SCANNING);
            } else {
                finish("消息列表已变化，请重新操作");
            }
            return;
        }
        if (!reviewFromSelection || !sameList()) {
            reset();
            return;
        }
        clearScan();
        phase = Phase.SELECTING;
        updateSelectionCount();
        refreshControls();
        content.invalidate();
    }

    private void clearScan() {
        scanned.clear();
        frequencies.clear();
        nextPosition = 0;
        requestedPosition = -1;
        originalPosition = 0;
        skippedDuplicates = 0;
        bottomSince = 0;
        lastScanProgress = -1;
    }

    private int firstVisiblePosition() {
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            if (!ChatLayout.shown(child)) continue;
            int position = layout.position(list, child);
            if (position >= 0) return position;
        }
        return 0;
    }

    private void tick(long delay) {
        handler.removeCallbacks(update);
        handler.postDelayed(update, delay);
    }

    private void update() {
        if (closed || phase == Phase.IDLE || phase == Phase.SELECTING
                || phase == Phase.REVIEWING || phase == Phase.PAUSED) return;
        try {
            if (!sameList()) {
                finish("消息列表已变化");
                return;
            }
            switch (phase) {
                case SCANNING:
                    scan();
                    break;
                case FINDING_ROW:
                    findForDeletion();
                    break;
                case OPENING_MENU:
                    useMenu();
                    break;
                case DELETING:
                    verifyDeletion();
                    break;
                default:
                    break;
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    private boolean sameList() {
        return !activity.isFinishing() && list != null && layout.list(content) == list
                && layout.adapter(list) == adapter;
    }

    private void scan() {
        if (now() > scanDeadline) {
            restoreScanPosition();
            finish("统计超时，请稍后重试");
            return;
        }
        int count = layout.count(adapter);
        if (count < expectedCount || count > MAX_POSITIONS) {
            finish("列表条目已变化或超过 5000 条");
            return;
        }
        if (expectedCount != count) {
            expectedCount = count;
            countChangedAt = now();
            bottomSince = 0;
        }
        SparseArray<View> rows = new SparseArray<>(list.getChildCount());
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            int position = layout.position(list, child);
            if (position >= nextPosition && position < expectedCount && ChatLayout.shown(child)) {
                rows.put(position, child);
            }
        }
        while (nextPosition < expectedCount) {
            View row = rows.get(nextPosition);
            if (row == null) {
                seek(nextPosition);
                return;
            }
            ChatLayout.Row data = ChatLayout.describe(row);
            if (data != null) {
                scanned.add(new Entry(nextPosition, data));
                frequencies.merge(data, 1, Integer::sum);
            }
            nextPosition++;
            if (nextPosition >= lastScanProgress + 20) {
                lastScanProgress = nextPosition;
                cover.show("已检查 " + nextPosition + " 条");
            }
            requestedPosition = -1;
        }
        if (list.canScrollVertically(1)) {
            if (bottomSince == 0) {
                list.scrollBy(0, Math.max(1, list.getHeight() / 2));
                bottomSince = now();
            } else if (now() - bottomSince > VIEW_TIMEOUT) {
                finish("无法确认已到列表末尾");
                return;
            } else {
                list.scrollBy(0, Math.max(1, list.getHeight() / 2));
            }
            tick(130);
            return;
        }
        if (bottomSince == 0) bottomSince = now();
        if (now() - Math.max(bottomSince, countChangedAt) < PAGE_SETTLE) {
            tick(150);
            return;
        }
        restoreScanPosition();
        reviewAll();
    }

    private void restoreScanPosition() {
        if (sameList()) {
            int count = layout.count(adapter);
            if (count > 0) layout.scrollTo(list, Math.min(originalPosition, count - 1));
        }
    }

    private View findVisible(int position) {
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            if (layout.position(list, child) == position && ChatLayout.shown(child)) return child;
        }
        return null;
    }

    private void seek(int position) {
        if (requestedPosition != position) {
            requestedPosition = position;
            deadline = now() + VIEW_TIMEOUT;
            if (phase == Phase.SCANNING) layout.scrollScanTo(list, position);
            else layout.scrollTo(list, position);
        } else if (now() > deadline) {
            finish("无法定位会话");
            return;
        }
        tick(LAYOUT_RETRY);
    }

    private void reviewAll() {
        List<Entry> chosen = uniqueScanned();
        if (chosen.isEmpty()) {
            finish(skippedDuplicates == 0 ? "暂无可删除会话" : "所选会话无法区分，已跳过");
            return;
        }
        Log.i(ChatBatchModule.TAG, "All-conversation review ready, count=" + chosen.size());
        showConfirmation(chosen);
    }

    private List<Entry> uniqueScanned() {
        skippedDuplicates = 0;
        List<Entry> chosen = new ArrayList<>();
        for (Entry entry : scanned) {
            if (Integer.valueOf(1).equals(frequencies.get(entry.row))) chosen.add(entry);
            else skippedDuplicates++;
        }
        return chosen;
    }

    private void reviewChecked() {
        if (phase != Phase.PAUSED || resumePhase != Phase.SCANNING) return;
        try {
            if (!sameList() || layout.count(adapter) != expectedCount) {
                finish("消息列表已变化，请重新操作");
                return;
            }
            List<Entry> chosen = uniqueScanned();
            if (chosen.isEmpty()) {
                String message = skippedDuplicates == 0 ? "已检查范围内暂无可删除会话"
                        : "已检查范围内有 " + skippedDuplicates + " 条无法区分的会话，已跳过";
                Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
                return;
            }
            showConfirmation(chosen);
        } catch (RuntimeException error) {
            failed(error);
        }
    }

    private void showConfirmation(List<Entry> chosen) {
        phase = Phase.REVIEWING;
        checks.hide();
        cover.hide();
        refreshControls();
        boolean checkedOnly = resumePhase == Phase.SCANNING;
        String message = checkedOnly ? "将删除已检查的 " + chosen.size() + " 条普通会话。"
                : "将删除 " + chosen.size() + " 条普通会话。";
        if (skippedDuplicates > 0) message += "\n已跳过 " + skippedDuplicates + " 条无法区分的会话。";
        String title = checkedOnly ? "删除已检查"
                : clearAll ? "全选删除普通会话" : "确认删除所选会话";
        AlertDialog confirmation = new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setNegativeButton("取消", (dialog, which) -> cancelConfirmation())
                .setPositiveButton("确认删除", (dialog, which) -> beginDeletion(chosen))
                .create();
        reviewDialog = confirmation;
        confirmation.setOnCancelListener(ignored -> cancelConfirmation());
        confirmation.show();
    }

    private void beginDeletion(List<Entry> chosen) {
        if (phase != Phase.REVIEWING || chosen.isEmpty()) return;
        reviewDialog = null;
        if (!sameList() || layout.count(adapter) != expectedCount) {
            finish("消息列表已变化，请重新勾选");
            return;
        }
        resumePhase = null;
        for (Entry entry : chosen) queue.addFirst(entry);
        totalToDelete = queue.size();
        requestedPosition = -1;
        phase = Phase.FINDING_ROW;
        showDeleteProgress();
        tick(0);
    }

    private void showDeleteProgress() {
        cover.show("删除 " + deleted + "/" + totalToDelete + " 条");
    }

    private void stopBatch() {
        try {
            switch (phase) {
                case SCANNING:
                    pauseBatch(Phase.SCANNING);
                    break;
                case FINDING_ROW:
                case OPENING_MENU:
                    pauseBatch(Phase.FINDING_ROW);
                    break;
                case DELETING:
                    stopRequested = true;
                    cover.show("等待当前会话结果…");
                    tick(0);
                    break;
                default:
                    break;
            }
        } catch (RuntimeException error) {
            failed(error);
        }
    }

    private void pauseBatch(Phase next) {
        phase = Phase.PAUSED;
        resumePhase = next;
        stopRequested = false;
        nativeConfirmationClicked = false;
        requestedPosition = -1;
        handler.removeCallbacks(update);
        cancelRowTouch();
        closeDeleteMenus();
        nativeDialog = null;
        String progress = next == Phase.SCANNING
                ? "已暂停 · 检查 " + nextPosition + " 条"
                : "已暂停 · 删除 " + deleted + "/" + totalToDelete;
        cover.showPaused(progress, this::resumeBatch, this::endPausedBatch,
                next == Phase.SCANNING ? this::reviewChecked : null);
        Log.i(ChatBatchModule.TAG, "Batch paused, stage=" + next + ", checked=" + nextPosition
                + ", deleted=" + deleted + "/" + totalToDelete);
    }

    private void resumeBatch() {
        if (phase != Phase.PAUSED) return;
        try {
            if (!sameList()) {
                finish("消息列表已变化，请重新操作");
                return;
            }
            phase = resumePhase;
            resumePhase = null;
            if (phase == Phase.SCANNING) {
                long now = now();
                scanDeadline = now + SCAN_TIMEOUT;
                countChangedAt = now;
                bottomSince = 0;
                cover.show("已检查 " + nextPosition + " 条");
            } else {
                showDeleteProgress();
            }
            Log.i(ChatBatchModule.TAG, "Batch resumed, stage=" + phase + ", checked=" + nextPosition
                    + ", deleted=" + deleted + "/" + totalToDelete);
            tick(0);
        } catch (RuntimeException error) {
            failed(error);
        }
    }

    private void endPausedBatch() {
        if (phase != Phase.PAUSED) return;
        try {
            if (resumePhase == Phase.SCANNING) restoreScanPosition();
            finish("已结束");
        } catch (RuntimeException error) {
            failed(error);
        }
    }

    private void findForDeletion() {
        if (layout.count(adapter) != expectedCount) {
            finish("消息列表已变化");
            return;
        }
        Entry entry = queue.getFirst();
        View row = findVisible(entry.position);
        if (row == null) {
            seek(entry.position);
            return;
        }
        if (!entry.row.equals(ChatLayout.describe(row))) {
            finish("会话顺序已变化");
            return;
        }
        if (!activity.hasWindowFocus()) {
            if (requestedPosition != entry.position) {
                requestedPosition = entry.position;
                deadline = now() + VIEW_TIMEOUT;
            } else if (now() > deadline) {
                finish("消息页焦点已变化");
                return;
            }
            tick(WINDOW_RETRY);
            return;
        }

        Rect visible = new Rect();
        Rect listBounds = new Rect();
        Point origin = new Point();
        if (!row.getGlobalVisibleRect(visible) || !list.getGlobalVisibleRect(listBounds, origin)
                || !visible.intersect(listBounds)) {
            finish("会话已离开屏幕");
            return;
        }
        touchX = visible.exactCenterX() - origin.x;
        touchY = visible.exactCenterY() - origin.y;
        pendingPopup = null;
        openingPopups.clear();
        deadline = now() + VIEW_TIMEOUT;
        phase = Phase.OPENING_MENU;
        touchStarted = now();
        releaseTouchAt = touchStarted + ViewConfiguration.getLongPressTimeout() + 140;
        dispatchRowTouch(MotionEvent.ACTION_DOWN);
        tick(ViewConfiguration.getLongPressTimeout() + 70);
    }

    private void dispatchRowTouch(int action) {
        MotionEvent event = MotionEvent.obtain(touchStarted, now(), action, touchX, touchY, 0);
        event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        try {
            list.dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    private void cancelRowTouch() {
        if (touchStarted == 0) return;
        try {
            dispatchRowTouch(MotionEvent.ACTION_CANCEL);
        } finally {
            touchStarted = 0;
        }
    }

    void onPopup(PopupWindow popup) {
        if (closed || !popup.isShowing() || popup.getContentView() == null) return;
        if (phase == Phase.OPENING_MENU && !openingPopups.contains(popup)) {
            openingPopups.add(popup);
            View action = deleteControl(popup.getContentView());
            if (action != null && action.isAttachedToWindow()) tick(0);
        }
    }

    private static View deleteControl(View root) {
        View menu = ChatLayout.byName(root, "ll_list");
        TextView text = menu == null ? null : ChatLayout.exactText(menu, "删除消息");
        if (text == null) return null;
        View action = ChatLayout.clickableAncestor(text, menu);
        return action != null && ChatLayout.byName(action, "tv_text") == text ? action : null;
    }

    private void useMenu() {
        if (touchStarted != 0) {
            if (now() < releaseTouchAt && openingPopups.isEmpty()) {
                tick(WINDOW_RETRY);
                return;
            }
            cancelRowTouch();
        }
        if (now() > deadline) {
            finish("未检测到原生删除菜单");
            return;
        }
        View action = findDeleteAction();
        if (action == null) {
            tick(WINDOW_RETRY);
            return;
        }
        Entry entry = queue.getFirst();
        View row = findVisible(entry.position);
        if (row == null || !entry.row.equals(ChatLayout.describe(row))
                || layout.count(adapter) != expectedCount) {
            finish("待删除会话已变化");
            return;
        }
        deadline = now() + DELETE_TIMEOUT;
        phase = Phase.DELETING;
        nativeDialog = null;
        nativeConfirmationClicked = false;
        openingPopups.clear();
        if (!action.performClick()) {
            finish("原生删除入口未响应");
            return;
        }
        Log.i(ChatBatchModule.TAG, "Submitted native delete action");
        tick(nativeDialog == null ? WINDOW_RETRY : 0);
    }

    private View findDeleteAction() {
        for (PopupWindow popup : openingPopups) {
            if (!popup.isShowing() || popup.getContentView() == null) continue;
            View action = deleteControl(popup.getContentView());
            if (action != null && action.isAttachedToWindow()) {
                pendingPopup = popup;
                return action;
            }
        }
        return null;
    }

    void onDialog(Dialog dialog) {
        if (phase == Phase.DELETING && !nativeConfirmationClicked && dialog.isShowing()) {
            nativeDialog = dialog;
            Log.i(ChatBatchModule.TAG, "Native delete action opened a dialog");
            tick(0);
        }
    }

    private View confirmationButton(Dialog dialog, Entry entry) {
        Activity owner = dialog.getOwnerActivity();
        Window window = dialog.getWindow();
        if (window == null || (owner != null && owner != activity)) return null;
        View decor = window.getDecorView();
        if (!decor.isAttachedToWindow() || ChatLayout.exactText(decor, "温馨提示") == null) {
            return null;
        }
        Pattern message = Pattern.compile("确认删除与" + DIALOG_SPACE
                + Pattern.quote(entry.row.name.trim())
                + DIALOG_SPACE + "的聊天吗[？?]");
        if (visibleText(decor, message) == null) return null;
        View cancel = uniqueAction(decor, "取消");
        View delete = uniqueAction(decor, "删除");
        return cancel == null || cancel == delete ? null : delete;
    }

    private static TextView visibleText(View view, Pattern text) {
        if (view instanceof TextView && ChatLayout.shown(view)
                && text.matcher(((TextView) view).getText().toString().trim()).matches()) {
            return (TextView) view;
        }
        if (!(view instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            TextView result = visibleText(group.getChildAt(i), text);
            if (result != null) return result;
        }
        return null;
    }

    private static View uniqueAction(View root, String label) {
        List<View> actions = new ArrayList<>();
        collectActions(root, root, label, actions);
        return actions.size() == 1 ? actions.get(0) : null;
    }

    private static void collectActions(View root, View view, String label, List<View> actions) {
        if (view instanceof TextView && label.contentEquals(((TextView) view).getText())
                && ChatLayout.shown(view)) {
            View action = ChatLayout.clickableAncestor(view, root);
            if (action != null && !actions.contains(action)) actions.add(action);
        }
        if (!(view instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            collectActions(root, group.getChildAt(i), label, actions);
        }
    }

    private void confirmNativeDeletion() {
        Entry entry = queue.getFirst();
        Dialog dialog = nativeDialog;
        View button = confirmationButton(dialog, entry);
        if (button == null) {
            if (now() > deadline) {
                finish(stopRequested ? "已停止" : "无法识别原生删除确认，批处理已停止");
            } else {
                tick(WINDOW_RETRY);
            }
            return;
        }
        if (stopRequested) {
            dialog.dismiss();
            pauseBatch(Phase.FINDING_ROW);
            return;
        }
        View row = findVisible(entry.position);
        if (row == null || !entry.row.equals(ChatLayout.describe(row))
                || layout.count(adapter) != expectedCount) {
            dialog.dismiss();
            finish("待删除会话已变化");
            return;
        }
        nativeConfirmationClicked = true;
        deadline = now() + DELETE_TIMEOUT;
        if (!button.performClick()) {
            finish("原生删除按钮未响应");
            return;
        }
        Log.i(ChatBatchModule.TAG, "Confirmed native deletion");
        if (phase == Phase.DELETING) tick(dialog.isShowing() ? WINDOW_RETRY : 0);
    }

    private void verifyDeletion() {
        if (nativeDialog != null && nativeDialog.isShowing()) {
            if (!nativeConfirmationClicked) {
                confirmNativeDeletion();
            } else if (now() > deadline) {
                finish("原生确认已提交，未能确认列表更新");
            } else {
                tick(WINDOW_RETRY);
            }
            return;
        }
        int count = layout.count(adapter);
        if (count == expectedCount - 1) {
            if (layout.isUpdating(list)) {
                if (now() > deadline) finish("列表布局未完成，未能确认本条会话已删除");
                else tick(LAYOUT_RETRY);
                return;
            }
            Entry entry = queue.getFirst();
            View currentRow = findVisible(entry.position);
            if (currentRow != null && entry.row.equals(ChatLayout.describe(currentRow))) {
                if (now() > deadline) finish("列表已更新，但原会话仍在，批处理已停止");
                else tick(WINDOW_RETRY);
                return;
            }
            deleted++;
            expectedCount = count;
            queue.removeFirst();
            pendingPopup = null;
            nativeDialog = null;
            if (queue.isEmpty()) {
                finish("完成");
                return;
            }
            if (stopRequested) {
                pauseBatch(Phase.FINDING_ROW);
                return;
            }
            showDeleteProgress();
            requestedPosition = -1;
            phase = Phase.FINDING_ROW;
            tick(0);
            return;
        } else if (count != expectedCount || now() > deadline) {
            finish(stopRequested ? "已停止，最后一条结果待刷新" : "未能确认本条会话已删除");
            return;
        }
        tick(WINDOW_RETRY);
    }

    private void finish(String message) {
        Log.i(ChatBatchModule.TAG, "Batch stage=" + phase + ", completed=" + deleted + "/" + totalToDelete
                + ", checked=" + nextPosition + ", status=" + message);
        String status = totalToDelete == 0 ? message
                : message + "，已确认删除 " + deleted + "/" + totalToDelete + " 条";
        reset();
        if (!closed && !activity.isFinishing()) {
            Toast.makeText(activity, status, Toast.LENGTH_LONG).show();
        }
    }

    private void failed(RuntimeException error) {
        Log.e(ChatBatchModule.TAG, "Batch action stopped", error);
        finish("会话操作已停止");
    }

    private void reset() {
        phase = Phase.IDLE;
        handler.removeCallbacks(update);
        cancelRowTouch();
        checks.hide();
        cover.hide();
        AlertDialog dialog = reviewDialog;
        reviewDialog = null;
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
        closeDeleteMenus();
        nativeDialog = null;
        list = null;
        adapter = null;
        clearScan();
        selection.clear();
        queue.clear();
        resumePhase = null;
        reviewFromSelection = false;
        stopRequested = false;
        nativeConfirmationClicked = false;
        deleted = 0;
        totalToDelete = 0;
        refreshControls();
    }

    private void closeDeleteMenus() {
        if (pendingPopup != null && pendingPopup.isShowing()) pendingPopup.dismiss();
        for (PopupWindow popup : openingPopups) {
            if (popup.isShowing() && popup.getContentView() != null
                    && deleteControl(popup.getContentView()) != null) popup.dismiss();
        }
        pendingPopup = null;
        openingPopups.clear();
    }

    private static long now() {
        return SystemClock.uptimeMillis();
    }

    private static final class Entry {
        final int position;
        final ChatLayout.Row row;

        Entry(int position, ChatLayout.Row row) {
            this.position = position;
            this.row = row;
        }
    }
}
