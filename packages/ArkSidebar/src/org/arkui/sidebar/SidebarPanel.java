/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.sidebar;

import static com.android.internal.arkui.SidebarContract.*;
import static org.arkui.sidebar.SidebarStyle.*;

import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Insets;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.android.internal.graphics.ColorUtils;

import java.util.List;
import java.util.function.Consumer;

final class SidebarPanel {
    interface Actions {
        void launch(AppCatalog.App app, boolean smallWindow);
        void edit();
        void recognize();
    }
    private final Context context;
    private final SidebarPreferences prefs;
    private final List<AppCatalog.App> apps;
    private final List<AppCatalog.App> pinned;
    private final Actions actions;
    private final Runnable onClosed;
    private final boolean left;
    private final float touchY;
    private final Dialog dialog;
    private final FrameLayout root;
    private final RailContainer rail;
    private final LinearLayout drawer, icons;
    private final Glyph gridButton;
    private EditText appSearch;
    private RecyclerView appGrid;
    private Insets insets = Insets.NONE;
    private boolean expanded, closing;
    private int iconSize, railWidth, panelHeight, drawerWidth, drawerHeight;

    SidebarPanel(Context c, SidebarPreferences p, List<AppCatalog.App> all,
            List<AppCatalog.App> railApps, boolean isLeft, float y,
            Actions actions, Runnable onClosed) {
        context = c; prefs = p; apps = all; pinned = railApps; left = isLeft; touchY = y;
        this.actions = actions; this.onClosed = onClosed;
        iconSize = dp(c, prefs.get(ICON_SIZE, 44, 32, 56));
        railWidth = iconSize + dp(c, 20);
        dialog = new Dialog(c, R.style.SidebarOverlayTheme);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = dialog.getWindow();
        w.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);
        w.setBackgroundDrawableResource(android.R.color.transparent);
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        // Without DRAWS_SYSTEM_BAR_BACKGROUNDS, DecorView falls back to a black bar
        // even when the overlay background itself is transparent.
        w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        w.setNavigationBarDividerColor(Color.TRANSPARENT);
        w.setStatusBarContrastEnforced(false);
        w.setNavigationBarContrastEnforced(false);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        w.setDecorFitsSystemWindows(false);
        root = new FrameLayout(c);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        root.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) close();
            return true;
        });
        rail = new RailContainer(c);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setPadding(dp(c, 7), dp(c, 10), dp(c, 7), dp(c, 10));
        rail.setClipChildren(true);
        rail.setClipToPadding(true);
        rail.setGravity(Gravity.CENTER_HORIZONTAL);
        drawer = new LinearLayout(c);
        drawer.setOrientation(LinearLayout.VERTICAL);
        drawer.setPadding(dp(c, 16), dp(c, 16), dp(c, 16), dp(c, 8));
        // The Expressive activity theme disables clipping for its app bar. This overlay
        // must clip each scroll viewport so app tiles cannot cover the fixed header.
        drawer.setClipChildren(true);
        drawer.setClipToPadding(true);
        drawer.setVisibility(View.GONE);
        drawer.setOnTouchListener((v, e) -> true);
        root.addView(drawer);
        root.addView(rail);
        ScrollView scroll = new ScrollView(c);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipChildren(true);
        scroll.setClipToPadding(true);
        icons = new LinearLayout(c);
        icons.setOrientation(LinearLayout.VERTICAL);
        icons.setGravity(Gravity.CENTER_HORIZONTAL);
        for (AppCatalog.App app : pinned) {
            View tile = appTile(app, false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    iconSize + dp(c, 6), iconSize + dp(c, 10));
            icons.addView(tile, lp);
        }
        scroll.addView(icons);
        rail.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        View divider = new View(c);
        divider.setBackgroundColor(ColorUtils.setAlphaComponent(outlineVariant(c), 120));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(c, 26), dp(c, 1));
        dlp.topMargin = dp(c, 5); dlp.bottomMargin = dp(c, 5);
        rail.addView(divider, dlp);
        int buttonSize = railWidth - rail.getPaddingLeft() - rail.getPaddingRight();
        gridButton = new Glyph(c, Glyph.GRID, c.getString(R.string.all_apps));
        gridButton.setBackground(buttonBackground(c, secondaryContainer(c), buttonSize / 2f));
        attachPressSpring(gridButton);
        gridButton.setOnClickListener(v -> { if (expanded) collapse(); else showApps(); });
        rail.addView(gridButton, new LinearLayout.LayoutParams(buttonSize, buttonSize));
        root.setOnApplyWindowInsetsListener((v, wi) -> {
            insets = wi.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.ime());
            layout();
            return wi;
        });
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) layout();
        });
        dialog.setContentView(root);
        dialog.setOnKeyListener((d, key, event) -> {
            if (key != KeyEvent.KEYCODE_BACK) return false;
            if (event.getAction() == KeyEvent.ACTION_UP) {
                if (expanded) collapse(); else close();
            }
            return true;
        });
        dialog.setOnDismissListener(d -> {
            rail.cancelDragTracking();
            rail.animate().cancel(); drawer.animate().cancel();
            gridButton.cancelMorph(); gridButton.animate().cancel();
            if (appGrid != null) appGrid.animate().cancel();
            for (int i = 0; i < icons.getChildCount(); i++) {
                icons.getChildAt(i).animate().cancel();
            }
            if (rail.getBackground() != null) rail.getBackground().setVisible(false, false);
            if (drawer.getBackground() != null) drawer.getBackground().setVisible(false, false);
            onClosed.run();
        });
    }

    void show() {
        dialog.show();
        dialog.getWindow().setLayout(-1, -1);
        root.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_HIGH);
        dialog.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                () -> { if (expanded) collapse(); else close(); });
        root.post(() -> {
            if (closing || !dialog.isShowing()) return;
            layout(); applySurface(rail);
            rail.setPivotX(left ? 0 : railWidth);
            rail.setPivotY(Math.max(0, Math.min(panelHeight, touchY - rail.getY())));
            long dur = duration(320);
            if (dur > 0) {
                float slideFrom = left ? -railWidth * 0.78f : railWidth * 0.78f;
                rail.setTranslationX(slideFrom);
                rail.setScaleX(0.90f);
                rail.setScaleY(0.94f);
                rail.setAlpha(0f);
                rail.animate().translationX(0f).scaleX(1f).scaleY(1f).alpha(1f)
                        .setDuration(dur).setInterpolator(SPRING_EXPRESSIVE).start();
                animateRailItems();
            } else {
                rail.setTranslationX(0f);
                rail.setScaleX(1f);
                rail.setScaleY(1f);
                rail.setAlpha(1f);
            }
            if (prefs.enabled(HAPTICS)) rail.performHapticFeedback(HapticFeedbackConstants.GESTURE_END);
        });
    }

    private void animateRailItems() {
        int count = icons.getChildCount();
        int stepHeight = Math.max(1, iconSize + dp(context, 10));
        float relY = Math.max(0f, touchY - rail.getY() - rail.getPaddingTop());
        int anchor = Math.max(0, Math.min(count, Math.round(relY / stepHeight)));
        float slideOffset = left ? -dp(context, 10) : dp(context, 10);
        long itemDur = duration(280);
        for (int i = 0; i < count; i++) {
            View child = icons.getChildAt(i);
            long delay = Math.min(duration(110), duration(Math.abs(i - anchor) * 16));
            child.setTranslationX(slideOffset);
            child.setScaleX(0.86f);
            child.setScaleY(0.86f);
            child.setAlpha(0f);
            child.animate().translationX(0f).scaleX(1f).scaleY(1f).alpha(1f)
                    .setStartDelay(delay).setDuration(itemDur)
                    .setInterpolator(SPRING_EXPRESSIVE).start();
        }
        long btnDelay = Math.min(duration(110), duration(Math.abs(count - anchor) * 16));
        gridButton.setTranslationX(slideOffset);
        gridButton.setScaleX(0.86f);
        gridButton.setScaleY(0.86f);
        gridButton.setAlpha(0f);
        gridButton.animate().translationX(0f).scaleX(1f).scaleY(1f).alpha(1f)
                .setStartDelay(btnDelay).setDuration(itemDur)
                .setInterpolator(SPRING_EXPRESSIVE).start();
    }

    private long duration(int base) {
        return ValueAnimator.areAnimatorsEnabled()
                ? (long) base * prefs.get(ANIMATION, 100, 0, 200) / 100
                : 0;
    }

    private void layout() {
        if (root.getWidth() == 0) return;
        int availableHeight = Math.max(dp(context, 80), root.getHeight() - insets.top - insets.bottom);
        panelHeight = Math.min(dp(context, 490), availableHeight - dp(context, 16));
        int contentHeight = Math.max(1, Math.min(7, pinned.size())) * (iconSize + dp(context, 10))
                + rail.getPaddingTop() + rail.getPaddingBottom()
                + gridButton.getLayoutParams().height + dp(context, 11);
        panelHeight = Math.min(panelHeight, contentHeight);
        int margin = dp(context, 10);
        int top = Math.max(insets.top + dp(context, 8),
                Math.min((int) touchY - panelHeight / 2,
                        root.getHeight() - insets.bottom - panelHeight - dp(context, 8)));
        int railX = left ? insets.left + margin
                : root.getWidth() - insets.right - margin - railWidth;
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(railWidth, panelHeight);
        rlp.leftMargin = railX; rlp.topMargin = top;
        rail.setLayoutParams(rlp);
        drawerWidth = Math.min(dp(context, 278), root.getWidth() - insets.left - insets.right
                - railWidth - margin * 3);
        // Keep the catalog usable even when the user has pinned only one item.
        drawerHeight = Math.min(dp(context, 490), availableHeight - dp(context, 16));
        int drawerTop = Math.max(insets.top + dp(context, 8),
                Math.min((int) touchY - drawerHeight / 2,
                        root.getHeight() - insets.bottom - drawerHeight - dp(context, 8)));
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(drawerWidth, drawerHeight);
        dlp.leftMargin = left ? railX + railWidth + margin : railX - margin - drawerWidth;
        dlp.topMargin = drawerTop;
        drawer.setLayoutParams(dlp);
    }

    private void applySurface(View view) {
        if (!view.isAttachedToWindow() || view.getBackground() != null) return;
        float radius = view == rail ? railWidth / 2f : dp(context, 28);
        applyFrostedSurface(view, surfaceLow(context), radius, view == rail ? 30 : 34);
    }

    private View appTile(AppCatalog.App app, boolean label) {
        LinearLayout tile = createAppTile(label);
        bindAppTile(tile, app);
        return tile;
    }

    private LinearLayout createAppTile(boolean label) {
        LinearLayout tile = new LinearLayout(context);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setFocusable(true);
        tile.setBackground(buttonBackground(context, Color.TRANSPARENT, dp(context, 20)));
        attachPressSpring(tile);
        ImageView icon = new ImageView(context);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        tile.addView(icon, new LinearLayout.LayoutParams(iconSize, iconSize));
        if (label) {
            TextView title = text(context, "", 12, onSurface(context));
            title.setSingleLine(); title.setEllipsize(TextUtils.TruncateAt.END);
            title.setGravity(Gravity.CENTER);
            title.setPadding(0, dp(context, 4), 0, 0);
            tile.addView(title, new LinearLayout.LayoutParams(-1, -2));
        }
        return tile;
    }

    private void bindAppTile(LinearLayout tile, AppCatalog.App app) {
        tile.setContentDescription(app.label);
        ((ImageView) tile.getChildAt(0)).setImageDrawable(app.icon);
        if (tile.getChildCount() > 1) ((TextView) tile.getChildAt(1)).setText(app.label);
        tile.setOnClickListener(v -> {
            close();
            launch(app, prefs.get(LAUNCH_MODE, 0, 0, 1) == 0);
        });
        tile.setOnLongClickListener(v -> {
            PopupMenu menu = new PopupMenu(context, v);
            if (app.recognition) {
                menu.getMenu().add(R.string.recognize_screen).setOnMenuItemClickListener(i -> {
                    close(); launch(app, false); return true;
                });
            } else {
                menu.getMenu().add(R.string.small_window).setOnMenuItemClickListener(i -> {
                    close(); launch(app, true); return true;
                });
                menu.getMenu().add(R.string.fullscreen).setOnMenuItemClickListener(i -> {
                    close(); launch(app, false); return true;
                });
            }
            List<String> keys = prefs.list(PINNED);
            if (!prefs.store.contains(PINNED)) for (AppCatalog.App a : pinned) keys.add(a.key());
            boolean contains = keys.contains(app.key());
            menu.getMenu().add(contains ? R.string.unpin : R.string.pin)
                    .setOnMenuItemClickListener(i -> {
                        if (contains) keys.remove(app.key()); else keys.add(app.key());
                        prefs.putList(PINNED, keys); close(); return true;
                    });
            menu.show(); return true;
        });
    }

    private void launch(AppCatalog.App app, boolean smallWindow) {
        if (app.recognition) actions.recognize();
        else actions.launch(app, smallWindow);
    }

    private void showApps() {
        if (closing) return;
        if (appSearch == null) createApps();
        else {
            // Preserve the existing reset-on-open behavior while retaining the grid's
            // holders and search controls for the lifetime of this panel.
            if (appSearch.length() != 0) appSearch.setText("");
            appGrid.scrollToPosition(0);
        }
        // Opening the drawer must not immediately summon the keyboard.
        drawer.setFocusableInTouchMode(true); drawer.requestFocus();
        expand();
    }

    private void createApps() {
        LinearLayout searchRow = new LinearLayout(context);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText search = new EditText(context);
        appSearch = search;
        search.setSingleLine(); search.setTextSize(14); search.setTextColor(onSurface(context));
        search.setHintTextColor(onSurfaceVariant(context));
        search.setHint(R.string.search);
        search.setPadding(0, 0, dp(context, 8), 0);
        search.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout searchBox = new LinearLayout(context);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setBackground(rounded(ColorUtils.setAlphaComponent(surfaceHighest(context), 165),
                dp(context, 24)));
        Glyph magnifier = new Glyph(context, Glyph.SEARCH, context.getString(R.string.search));
        magnifier.setFocusable(false);
        magnifier.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        searchBox.addView(magnifier, new LinearLayout.LayoutParams(dp(context, 38), dp(context, 40)));
        searchBox.addView(search, new LinearLayout.LayoutParams(0, dp(context, 40), 1));
        searchRow.addView(searchBox, new LinearLayout.LayoutParams(0, dp(context, 40), 1));
        Glyph edit = new Glyph(context, Glyph.EDIT, context.getString(R.string.edit));
        edit.setBackground(buttonBackground(context, secondaryContainer(context), dp(context, 24)));
        attachPressSpring(edit);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(dp(context, 40), dp(context, 40));
        elp.leftMargin = dp(context, 8); searchRow.addView(edit, elp);
        edit.setOnClickListener(v -> { close(); actions.edit(); });
        drawer.addView(searchRow);
        TextView title = text(context, context.getString(R.string.all_apps), 14, onSurface(context));
        title.setPadding(dp(context, 4), dp(context, 12), 0, dp(context, 10));
        drawer.addView(title);
        RecyclerView grid = new RecyclerView(context);
        appGrid = grid;
        grid.setClipChildren(true);
        grid.setClipToPadding(true);
        grid.setLayoutManager(new GridLayoutManager(context, 3));
        grid.setItemAnimator(null);
        AppGridAdapter adapter = new AppGridAdapter();
        grid.setAdapter(adapter);
        TextView empty = text(context, context.getString(R.string.no_apps), 14, onSurface(context));
        drawer.addView(empty);
        drawer.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
        Consumer<String> populate = query -> {
            List<AppCatalog.App> entries = AppCatalog.filter(apps, query);
            if (!adapter.entries.equals(entries)) {
                adapter.entries = entries;
                adapter.notifyDataSetChanged();
            }
            grid.scrollToPosition(0);
            empty.setVisibility(adapter.entries.isEmpty() ? View.VISIBLE : View.GONE);
        };
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { populate.accept(s.toString()); }
            public void afterTextChanged(Editable e) {}
        });
        populate.accept("");
    }

    private final class AppGridAdapter extends RecyclerView.Adapter<AppHolder> {
        private List<AppCatalog.App> entries = List.of();
        @Override public AppHolder onCreateViewHolder(android.view.ViewGroup parent, int viewType) {
            LinearLayout tile = createAppTile(true);
            tile.setLayoutParams(new RecyclerView.LayoutParams(-1, iconSize + dp(context, 44)));
            return new AppHolder(tile);
        }
        @Override public void onBindViewHolder(AppHolder holder, int position) {
            bindAppTile((LinearLayout) holder.itemView, entries.get(position));
        }
        @Override public int getItemCount() { return entries.size(); }
    }

    private static final class AppHolder extends RecyclerView.ViewHolder {
        AppHolder(View tile) { super(tile); }
    }

    private void expand() {
        if (closing) return;
        expanded = true;
        drawer.animate().cancel();
        drawer.animate().withEndAction(null);
        gridButton.setKindAnimated(Glyph.BACK, !left, duration(200));
        gridButton.setContentDescription(context.getString(R.string.collapse));
        if (prefs.enabled(HAPTICS)) gridButton.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        drawer.setVisibility(View.VISIBLE); applySurface(drawer);
        drawer.setPivotX(left ? 0 : drawerWidth);
        drawer.setPivotY(Math.max(0, Math.min(drawerHeight, touchY - drawer.getY())));
        long dur = duration(320);
        if (dur > 0) {
            float slideFrom = left ? -dp(context, 36) : dp(context, 36);
            drawer.setTranslationX(slideFrom);
            drawer.setScaleX(0.92f);
            drawer.setScaleY(0.96f);
            drawer.setAlpha(0f);
            drawer.animate().translationX(0f).scaleX(1f).scaleY(1f).alpha(1f)
                    .setDuration(dur).setInterpolator(SPRING_EXPRESSIVE).start();
            if (appGrid != null) {
                appGrid.animate().cancel();
                appGrid.setTranslationY(dp(context, 10));
                appGrid.setAlpha(0.25f);
                appGrid.animate().translationY(0f).alpha(1f)
                        .setDuration(duration(250)).setInterpolator(DECEL_SMOOTH).start();
            }
            // Subtle coupled recoil on the rail as the drawer opens beside it.
            rail.animate().cancel();
            rail.setAlpha(1f); rail.setScaleX(1f); rail.setScaleY(1f);
            float nudge = left ? -dp(context, 3) : dp(context, 3);
            rail.animate().translationX(nudge).setDuration(duration(75))
                    .setInterpolator(DECEL_SMOOTH)
                    .withEndAction(() -> {
                        if (!closing) {
                            rail.animate().translationX(0f).setDuration(duration(220))
                                    .setInterpolator(SPRING_SNAPPY).start();
                        }
                    }).start();
        } else {
            drawer.setTranslationX(0f);
            drawer.setScaleX(1f);
            drawer.setScaleY(1f);
            drawer.setAlpha(1f);
        }
    }

    private void collapse() {
        expanded = false;
        gridButton.setKindAnimated(Glyph.GRID, false, duration(180));
        if (prefs.enabled(HAPTICS)) gridButton.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        context.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(), 0);
        gridButton.setContentDescription(context.getString(R.string.all_apps));
        drawer.animate().cancel();
        long dur = duration(170);
        if (dur == 0) {
            drawer.setVisibility(View.GONE);
            drawer.setTranslationX(0f);
            drawer.setAlpha(1f);
            return;
        }
        float slideTo = left ? -dp(context, 28) : dp(context, 28);
        drawer.animate().translationX(slideTo).scaleX(0.93f).scaleY(0.97f).alpha(0f)
                .setDuration(dur).setInterpolator(EXIT_CRISP)
                .withEndAction(() -> {
                    if (!expanded && !closing) drawer.setVisibility(View.GONE);
                }).start();
    }

    void dismissImmediately() { closing = true; dialog.dismiss(); }

    void close() {
        if (closing) return;
        closing = true;
        rail.cancelDragTracking();
        drawer.animate().cancel(); rail.animate().cancel();
        long railDur = duration(190);
        if (railDur == 0) {
            dialog.dismiss();
            return;
        }
        if (drawer.getVisibility() == View.VISIBLE) {
            float drawerOut = left ? -dp(context, 42) : dp(context, 42);
            drawer.animate().translationX(drawerOut).scaleX(0.92f).scaleY(0.95f).alpha(0f)
                    .setDuration(duration(150)).setInterpolator(EXIT_CRISP).start();
        }
        float railOut = left ? -railWidth * 0.72f : railWidth * 0.72f;
        rail.animate().translationX(railOut).scaleX(0.90f).scaleY(0.94f).alpha(0f)
                .setDuration(railDur).setInterpolator(EXIT_CRISP)
                .withEndAction(dialog::dismiss).start();
    }

    /** Interactive rail container supporting horizontal swipe-toward-edge dismiss with spring-back. */
    private final class RailContainer extends LinearLayout {
        private final int touchSlop;
        private float downX, downY, dragOffset;
        private boolean dragging;
        private VelocityTracker velocity;

        RailContainer(Context c) {
            super(c);
            touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        }

        void cancelDragTracking() {
            dragging = false;
            if (velocity != null) {
                velocity.recycle();
                velocity = null;
            }
        }

        private void trackRawVelocity(MotionEvent e) {
            if (velocity == null) velocity = VelocityTracker.obtain();
            MotionEvent raw = MotionEvent.obtain(e);
            raw.setLocation(e.getRawX(), e.getRawY());
            velocity.addMovement(raw);
            raw.recycle();
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            if (closing) return true;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    cancelDragTracking();
                    downX = e.getRawX();
                    downY = e.getRawY();
                    dragOffset = 0f;
                    trackRawVelocity(e);
                    return false;
                case MotionEvent.ACTION_MOVE:
                    trackRawVelocity(e);
                    float dxEdge = (e.getRawX() - downX) * (left ? -1 : 1);
                    float dy = Math.abs(e.getRawY() - downY);
                    if (dxEdge > touchSlop && dxEdge > dy * 1.25f) {
                        dragging = true;
                        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                        rail.animate().cancel();
                        drawer.animate().cancel();
                        return true;
                    }
                    return false;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    cancelDragTracking();
                    return false;
            }
            return false;
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (closing) {
                cancelDragTracking();
                return true;
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    cancelDragTracking();
                    downX = e.getRawX();
                    downY = e.getRawY();
                    dragOffset = 0f;
                    trackRawVelocity(e);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    trackRawVelocity(e);
                    float dxEdge = (e.getRawX() - downX) * (left ? -1 : 1);
                    float dy = Math.abs(e.getRawY() - downY);
                    if (!dragging && dxEdge > touchSlop && dxEdge > dy * 1.25f) {
                        dragging = true;
                        rail.animate().cancel();
                        drawer.animate().cancel();
                    }
                    if (dragging) {
                        dragOffset = dxEdge >= 0f
                                ? dxEdge
                                : -Math.min(dp(context, 14), (-dxEdge) * 0.18f);
                        float tx = left ? -dragOffset : dragOffset;
                        rail.setTranslationX(tx);
                        float progress = Math.max(0f, Math.min(1f,
                                dragOffset / Math.max(1f, railWidth * 1.15f)));
                        rail.setAlpha(1f - 0.55f * progress);
                        if (expanded && drawer.getVisibility() == View.VISIBLE) {
                            drawer.setTranslationX(tx * 0.45f);
                            drawer.setAlpha(1f - 0.45f * progress);
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragging) {
                        float vxEdge = 0f;
                        if (velocity != null) {
                            velocity.computeCurrentVelocity(1000);
                            vxEdge = velocity.getXVelocity() * (left ? -1 : 1);
                        }
                        cancelDragTracking();
                        boolean shouldClose = e.getActionMasked() == MotionEvent.ACTION_UP
                                && (dragOffset > railWidth * 0.40f
                                        || (dragOffset > dp(context, 12) && vxEdge > dp(context, 550)));
                        if (shouldClose) {
                            close();
                        } else {
                            long snapDur = duration(240);
                            rail.animate().translationX(0f).alpha(1f).setDuration(snapDur)
                                    .setInterpolator(SPRING_EXPRESSIVE).start();
                            if (expanded && drawer.getVisibility() == View.VISIBLE) {
                                drawer.animate().translationX(0f).alpha(1f).setDuration(snapDur)
                                        .setInterpolator(SPRING_EXPRESSIVE).start();
                            }
                        }
                    } else {
                        cancelDragTracking();
                    }
                    return true;
            }
            return true;
        }
    }
}
