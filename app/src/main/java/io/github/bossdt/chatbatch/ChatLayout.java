package io.github.bossdt.chatbatch;

import android.content.res.Resources;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.util.Objects;

final class ChatLayout {
    private final Class<?> recyclerClass;
    private final Class<?> pagerClass;
    private final Method adapterMethod;
    private final Method positionMethod;
    private final Method pendingUpdatesMethod;
    private final Method scrollMethod;
    private final Method layoutManagerMethod;
    private final Method scrollWithOffsetMethod;
    private final Method countMethod;
    private final Method pageMethod;

    ChatLayout(ClassLoader loader) throws ReflectiveOperationException {
        recyclerClass = Class.forName("androidx.recyclerview.widget.RecyclerView", false, loader);
        Class<?> adapterClass = Class.forName(
                "androidx.recyclerview.widget.RecyclerView$Adapter", false, loader);
        pagerClass = Class.forName("androidx.viewpager.widget.ViewPager", false, loader);
        adapterMethod = recyclerClass.getMethod("getAdapter");
        positionMethod = recyclerClass.getMethod("getChildAdapterPosition", View.class);
        pendingUpdatesMethod = recyclerClass.getMethod("hasPendingAdapterUpdates");
        scrollMethod = recyclerClass.getMethod("scrollToPosition", int.class);
        layoutManagerMethod = recyclerClass.getMethod("getLayoutManager");
        scrollWithOffsetMethod = findOffsetScroll(loader);
        countMethod = adapterClass.getMethod("getItemCount");
        pageMethod = pagerClass.getMethod("getCurrentItem");
    }

    private static Method findOffsetScroll(ClassLoader loader) {
        try {
            return Class.forName("androidx.recyclerview.widget.LinearLayoutManager", false, loader)
                    .getMethod("scrollToPositionWithOffset", int.class, int.class);
        } catch (ClassNotFoundException | NoSuchMethodException ignored) {
            return null;
        }
    }

    static View byName(View root, String name) {
        int id = resourceId(root.getResources(), name);
        return id == 0 ? null : root.findViewById(id);
    }

    private static int resourceId(Resources resources, String name) {
        return resources.getIdentifier(name, "id", ChatBatchModule.TARGET);
    }

    private static View visibleById(View root, int id, Class<?> type) {
        if (id == 0 || !shown(root)) return null;
        if (root.getId() == id && type.isInstance(root)) return root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = visibleById(group.getChildAt(i), id, type);
                if (found != null) return found;
            }
        }
        return null;
    }

    static TextView exactText(View root, String value) {
        if (root instanceof TextView && root.isShown()
                && value.contentEquals(((TextView) root).getText())) {
            return (TextView) root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = exactText(group.getChildAt(i), value);
                if (found != null) return found;
            }
        }
        return null;
    }

    static String text(View root, String resource) {
        View view = byName(root, resource);
        return view instanceof TextView ? ((TextView) view).getText().toString() : "";
    }

    static View clickableAncestor(View child, View root) {
        for (View view = child; view != null && view != root; ) {
            if (view.isEnabled() && view.isClickable()) return view;
            view = view.getParent() instanceof View ? (View) view.getParent() : null;
        }
        return null;
    }

    ViewGroup list(View root) {
        Resources resources = root.getResources();
        View mainPager = visibleById(root, resourceId(resources, "contact_vp_root"), pagerClass);
        if (mainPager == null) return null;
        View tabs = visibleById(mainPager, resourceId(resources, "contact_tab_view"), View.class);
        if (tabs == null || exactText(tabs, "全部") == null) return null;
        View pager = visibleById(mainPager, resourceId(resources, "contact_vp"), pagerClass);
        if (pager == null || (int) call(pageMethod, pager) != 0) return null;
        return (ViewGroup) visibleById(pager, resourceId(resources, "recyclerView"), recyclerClass);
    }

    static View header(View root) {
        View header = visibleById(root, resourceId(root.getResources(), "main_tool_bar"), View.class);
        if (header == null) return null;
        View title = exactText(header, "聊天");
        if (title == null || !shown(title)) return null;
        int headerId = resourceId(root.getResources(), "ly_root");
        for (View view = title; view != header; ) {
            if (view.getId() == headerId) return view;
            if (!(view.getParent() instanceof View)) break;
            view = (View) view.getParent();
        }
        return header;
    }

    static boolean shown(View view) {
        return view != null && view.isShown() && view.getGlobalVisibleRect(new Rect());
    }

    Object adapter(ViewGroup list) {
        return call(adapterMethod, list);
    }

    int count(Object adapter) {
        return adapter == null ? 0 : (int) call(countMethod, adapter);
    }

    int position(ViewGroup list, View child) {
        return (int) call(positionMethod, list, child);
    }

    boolean isUpdating(ViewGroup list) {
        return list.isLayoutRequested() || (boolean) call(pendingUpdatesMethod, list);
    }

    void scrollTo(ViewGroup list, int position) {
        call(scrollMethod, list, position);
    }

    void scrollScanTo(ViewGroup list, int position) {
        if (scrollWithOffsetMethod != null) {
            Object manager = call(layoutManagerMethod, list);
            if (scrollWithOffsetMethod.getDeclaringClass().isInstance(manager)) {
                call(scrollWithOffsetMethod, manager, position, 0);
                return;
            }
        }
        scrollTo(list, position);
    }

    static Row describe(View child) {
        String name = text(child, "tv_name");
        View customer = byName(child, "tv_contact_info_container");
        if (!shown(child) || !child.isLongClickable() || name.trim().isEmpty()
                || customer == null || !customer.isShown()) return null;
        return new Row(name, text(child, "tv_position"), text(child, "tv_time"),
                text(child, "tv_msg"), text(child, "tv_time_v2"));
    }

    private static Object call(Method method, Object receiver, Object... args) {
        try {
            return method.invoke(receiver, args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(method.getName(), e);
        }
    }

    static final class Row {
        final String name;
        final String detail;
        final String rate;
        final String preview;
        final String time;

        Row(String name, String detail, String rate, String preview, String time) {
            this.name = name;
            this.detail = detail;
            this.rate = rate;
            this.preview = preview;
            this.time = time;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Row)) return false;
            Row row = (Row) other;
            return name.equals(row.name) && detail.equals(row.detail) && rate.equals(row.rate)
                    && preview.equals(row.preview) && time.equals(row.time);
        }

        @Override
        public int hashCode() {
            return Objects.hash(name, detail, rate, preview, time);
        }
    }
}
