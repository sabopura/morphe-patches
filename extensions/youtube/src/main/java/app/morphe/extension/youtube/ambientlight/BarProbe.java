/*
 * Copyright 2026 Morphe.
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.ambientlight;

import static app.morphe.extension.youtube.ambientlight.PageAmbientColors.FEED_ID;
import static app.morphe.extension.youtube.ambientlight.PageAmbientColors.MYSUBS_ELEMENT_CONTAINER_ID;
import static app.morphe.extension.youtube.ambientlight.PageAmbientColors.PANE_FRAGMENT_CONTAINER_ID;
import static app.morphe.extension.youtube.ambientlight.PageAmbientColors.hasId;
import static app.morphe.extension.youtube.ambientlight.PageAmbientColors.parentOf;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.patches.ElementHostsPatch;
import app.morphe.extension.shared.ui.TranslucentDrawable;
import app.morphe.extension.youtube.settings.Settings;

/** Screenshot-only probe for #6671. No text, channel IDs, URLs, screenshots or log buffers. */
final class BarProbe extends TranslucentDrawable implements Runnable {
    private record Fill(int input, int output, String action) {}
    private record Row(int top, int height, String label, int priority) {}

    // Mounts can precede the first frame. Keep only the last decision per live paint unit.
    private static final Map<Object, Fill> fills = new WeakHashMap<>();
    private static final int MAX_ROWS = 5;
    private static final int REFRESH_MS = 250;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private WeakReference<View> owner = new WeakReference<>(null);
    private boolean pending, lit;
    private String text = "";

    static int note(Object unit, int input, int output, String action) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Fill old = fills.get(unit);
            if (old == null || old.input != input || old.output != output || !old.action.equals(action)) {
                fills.put(unit, new Fill(input, output, action));
            }
        }
        return output;
    }

    void schedule(View root, boolean hasColors) {
        lit = hasColors;
        if (pending) return;
        pending = true;
        if (owner.get() != root) {
            owner = new WeakReference<>(root);
            root.getOverlay().add(this);
        }
        root.postDelayed(this, REFRESH_MS);
    }

    void hide(View root) {
        if (owner.get() != root) return;
        root.removeCallbacks(this);
        root.getOverlay().remove(this);
        owner.clear();
        pending = false;
        text = "";
    }

    private static String hex(int color) {
        return String.format(Locale.ROOT, "%06X", color & 0xffffff);
    }

    private static String location(View host) {
        boolean feed = false;
        for (View v = parentOf(host); v != null; v = parentOf(v)) {
            if (hasId(v, MYSUBS_ELEMENT_CONTAINER_ID)) return "SUB";
            if (hasId(v, PANE_FRAGMENT_CONTAINER_ID)) break;
            feed |= hasId(v, FEED_ID);
        }
        return feed ? "ROW" : "OUT";
    }

    private final List<Row> rows = new ArrayList<>();
    private final Rect visible = new Rect();
    private final int[] xy = new int[2];
    private String bar, page;
    private int barTop, barBottom;

    private void row(View root, View host, Rect bounds, String kind, Fill fill) {
        if (bounds.width() < root.getWidth() / 2 || bounds.height() < root.getHeight() / 48) return;
        host.getLocationOnScreen(xy);
        final int top = xy[1] + bounds.top;
        if (top < 0 || top > root.getHeight() / 2 || !host.getGlobalVisibleRect(visible)
                || visible.width() < root.getWidth() / 2 || visible.bottom <= top) return;
        String location = location(host);
        String label = kind + " " + location + " " + fill.action + " " + hex(fill.input)
                + (kind.equals("V") ? "@" : ">") + String.format(Locale.ROOT, "%02X", Color.alpha(fill.output));
        final int priority = location.equals("SUB") ? 0 : Color.alpha(fill.input) == 255 ? 2 : 3;
        Row row = new Row(top, bounds.height(), label, priority);
        if (!rows.contains(row)) rows.add(row);
    }

    private int rank(Row row) {
        if (row.priority == 0) return 0;
        return row.top < barBottom && row.top + row.height > barTop ? 1 : row.priority;
    }

    // Look for the native container independently of both rendering hooks.
    private void inspect(View root, View view) {
        if (view.getVisibility() != View.VISIBLE || view.getAlpha() == 0
                || view.getWidth() < root.getWidth() / 2 || !view.getGlobalVisibleRect(visible)
                || visible.top > root.getHeight() / 2) return;
        if (hasId(view, MYSUBS_ELEMENT_CONTAINER_ID)) {
            view.getLocationOnScreen(xy);
            barTop = xy[1];
            barBottom = barTop + view.getHeight();
            bar = barTop + "+" + view.getHeight();
        }
        if (view.getBackground() instanceof ColorDrawable background) {
            final int color = background.getColor();
            if (hasId(view, PANE_FRAGMENT_CONTAINER_ID)) {
                page = hex(color);
            } else if (Color.alpha(color) > 0 && view.getHeight() < root.getHeight() / 2) {
                String action = background instanceof PageAmbientColors.WrappedColorLight ? "wrap" : "view";
                row(root, view, background.getBounds(), "V", new Fill(color, color, action));
            }
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) inspect(root, group.getChildAt(i));
        }
    }

    @Override
    public void run() {
        pending = false;
        View root = owner.get();
        if (root == null || !root.isAttachedToWindow() || !root.isShown()) return;
        String next;
        try {
            rows.clear();
            bar = MYSUBS_ELEMENT_CONTAINER_ID == 0 ? "no-id" : "none";
            page = "------";
            barTop = barBottom = 0;
            for (View p = root; p != null; p = parentOf(p)) {
                if (hasId(p, PANE_FRAGMENT_CONTAINER_ID) && p.getBackground() instanceof ColorDrawable bg) {
                    page = hex(bg.getColor());
                    break;
                }
            }
            inspect(root, root);
            for (Map.Entry<Object, Fill> entry : fills.entrySet()) {
                Object unit = entry.getKey();
                if (unit == null) continue;
                Drawable drawable = unit instanceof Drawable d ? d : null;
                View host = drawable != null ? PageAmbientColors.hostOf(drawable)
                        : ElementHostsPatch.getBackgroundView(unit);
                if (host == null || !host.isShown() || !host.isAttachedToWindow()) continue;
                if (!PageAmbientColors.isInside(host, root) || host.getAlpha() == 0) continue;
                Rect bounds = drawable != null ? drawable.getBounds() : ElementHostsPatch.getBounds(host, unit);
                row(root, host, bounds, drawable != null ? "L" : "R", entry.getValue());
            }
            rows.sort((a, b) -> {
                final int order = Integer.compare(rank(a), rank(b));
                return order != 0 ? order : Integer.compare(a.top, b.top);
            });
            StringBuilder result = new StringBuilder("6671 D1   YT ").append(Utils.getAppVersionName())
                    .append(Utils.isDarkModeEnabled() ? "  DARK" : "  LIGHT")
                    .append(Settings.FORCE_RENDERNEXT.get() ? "  R+" : "  R-")
                    .append("\nBar ").append(bar).append("  Page ").append(page)
                    .append(lit ? "  Glow ON" : "  Glow WAIT");
            if (rows.isEmpty()) result.append("\nNo wide fill in upper half");
            for (int i = 0; i < Math.min(rows.size(), MAX_ROWS); i++) {
                Row row = rows.get(i);
                result.append("\n").append(row.top).append("+").append(row.height).append(" ").append(row.label);
            }
            if (rows.size() > MAX_ROWS) result.append(" +").append(rows.size() - MAX_ROWS);
            next = result.toString();
        } catch (RuntimeException ex) {
            next = "6671 D1   Probe error\n" + ex.getClass().getSimpleName();
        }
        if (!next.equals(text) || getBounds().width() != root.getWidth() || getBounds().height() != root.getHeight()) {
            text = next;
            setBounds(0, 0, root.getWidth(), root.getHeight());
            invalidateSelf();
        }
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        if (text.isEmpty()) return;
        String[] lines = text.split("\n");
        final float width = getBounds().width();
        final float height = getBounds().height();
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setTextSize(Math.min(width / 22, height * .255f / (1.33f * lines.length + 1)));
        float longest = 1;
        for (String line : lines) longest = Math.max(longest, paint.measureText(line));
        paint.setTextSize(paint.getTextSize() * Math.min(1, width * .89f / longest));
        final float size = paint.getTextSize();
        final float step = size * 1.33f;
        final float top = height * .615f;
        paint.setColor(0xF51C1C1C);
        canvas.drawRoundRect(.025f * width, top, .975f * width, top + step * lines.length + size,
                size * .55f, size * .55f, paint);
        for (int i = 0; i < lines.length; i++) {
            paint.setColor(i == 0 ? 0xFFE0E0E0 : Color.WHITE);
            canvas.drawText(lines[i], .055f * width, top + step * (i + 1), paint);
        }
    }
}
