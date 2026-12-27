/* Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.arkui.widget;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.navigation.NavigationBarView;

import java.util.ArrayList;
import java.util.List;

/**
 * Floating bottom navigation styled after the SukiSU manager:
 * a rounded capsule container, a horizontal selected pill with icon + label,
 * and icon-only unselected items.
 *
 * Keeps BottomNavigationView's Menu / listener / NavigationUI API surface so
 * existing callers and navigation controllers continue to work.
 */
public final class ArkFloatingTabBar extends BottomNavigationView {
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint mTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mCapsule = new RectF();
    private final RectF mPill = new RectF();
    private final int mSurface;
    private final int mSelection;
    private final int mOutline;
    private final int mSelectedContent;
    private final int mContent;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private View mMenuView;
    private long mLastState = -1L;
    private OnItemSelectedListener mSelectedListener;
    private OnItemReselectedListener mReselectedListener;

    private final Runnable mSync = new Runnable() {
        @Override
        public void run() {
            if (!isAttachedToWindow()) return;
            long state = computeState();
            if (state != mLastState) {
                mLastState = state;
                invalidate();
            }
            mHandler.postDelayed(this, 120);
        }
    };

    public ArkFloatingTabBar(Context context) {
        this(context, null);
    }

    public ArkFloatingTabBar(Context context, AttributeSet attrs) {
        super(context, attrs);
        TypedArray t = context.obtainStyledAttributes(new int[] {
                themeAttribute(context, "colorSurfaceContainerHigh"),
                themeAttribute(context, "colorSecondaryContainer"),
                themeAttribute(context, "colorOutlineVariant"),
                themeAttribute(context, "colorOnSecondaryContainer"),
                themeAttribute(context, "colorOnSurfaceVariant"),
                android.R.attr.colorBackground,
                android.R.attr.colorAccent,
                android.R.attr.textColorPrimary,
                android.R.attr.textColorSecondary
        });
        try {
            int background = t.getColor(5, Color.WHITE);
            int primary = t.getColor(7, Color.BLACK);
            int accent = t.getColor(6, primary);
            mSurface = t.getColor(0, blend(background, primary, 0.09f));
            mSelection = t.getColor(1, blend(mSurface, accent, 0.25f));
            mOutline = t.getColor(2, blend(mSurface, primary, 0.20f));
            mSelectedContent = t.getColor(3, primary);
            mContent = t.getColor(4, t.getColor(8, primary));
        } finally {
            t.recycle();
        }
        setBackground(null);
        setElevation(dp(4));
        setClipChildren(false);
        setClipToPadding(false);
        setItemActiveIndicatorEnabled(false);
        setItemHorizontalTranslationEnabled(false);
        setLabelVisibilityMode(LABEL_VISIBILITY_SELECTED);
        setMinimumHeight(Math.max(getMinimumHeight(), (int) dp(72)));
        setItemIconTintList(ColorStateList.valueOf(mContent));
        setItemTextColor(ColorStateList.valueOf(mContent));
        mMenuView = getChildAt(0);
        if (mMenuView != null) {
            mMenuView.setAlpha(0f);
            mMenuView.setBackground(null);
        }
        mTextPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        mTextPaint.setTextAlign(Paint.Align.LEFT);
    }

    private static int themeAttribute(Context context, String name) {
        return context.getResources().getIdentifier(name, "attr", context.getPackageName());
    }

    private static int blend(int from, int to, float ratio) {
        float inv = 1f - ratio;
        return Color.argb(
                Math.round(Color.alpha(from) * inv + Color.alpha(to) * ratio),
                Math.round(Color.red(from) * inv + Color.red(to) * ratio),
                Math.round(Color.green(from) * inv + Color.green(to) * ratio),
                Math.round(Color.blue(from) * inv + Color.blue(to) * ratio));
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }

    private float sp(float value) {
        return value * getResources().getDisplayMetrics().scaledDensity;
    }

    private int contentWidth(int availableWidth) {
        return Math.min((int) dp(480), Math.max(0, availableWidth - (int) dp(32)));
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        View menu = getChildAt(0);
        if (menu != null && MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) menu.getLayoutParams();
            params.width = contentWidth(MeasureSpec.getSize(widthSpec)
                    - getPaddingLeft() - getPaddingRight());
            params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            params.bottomMargin = (int) dp(8);
            menu.setAlpha(0f);
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        mLastState = computeState();
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        mHandler.removeCallbacks(mSync);
        mHandler.post(mSync);
    }

    @Override
    protected void onDetachedFromWindow() {
        mHandler.removeCallbacks(mSync);
        super.onDetachedFromWindow();
    }

    @Override
    public void setOnItemSelectedListener(OnItemSelectedListener listener) {
        mSelectedListener = listener;
        super.setOnItemSelectedListener(item -> {
            postInvalidateOnAnimation();
            return mSelectedListener != null
                    && mSelectedListener.onNavigationItemSelected(item);
        });
    }

    @Override
    public void setOnItemReselectedListener(OnItemReselectedListener listener) {
        mReselectedListener = listener;
        super.setOnItemReselectedListener(item -> {
            postInvalidateOnAnimation();
            if (mReselectedListener != null) {
                mReselectedListener.onNavigationItemReselected(item);
            }
        });
    }

    @Override
    public void setSelectedItemId(int itemId) {
        super.setSelectedItemId(itemId);
        postInvalidateOnAnimation();
    }

    private List<MenuItem> visibleItems() {
        List<MenuItem> items = new ArrayList<>();
        Menu menu = getMenu();
        for (int i = 0; i < menu.size(); i++) {
            MenuItem item = menu.getItem(i);
            if (item.isVisible()) items.add(item);
        }
        return items;
    }

    private MenuItem selectedItem(List<MenuItem> items) {
        if (items.isEmpty()) return null;
        int selectedId = getSelectedItemId();
        for (MenuItem item : items) {
            if (item.getItemId() == selectedId) return item;
        }
        for (MenuItem item : items) {
            if (item.isChecked()) return item;
        }
        return items.get(0);
    }

    private long computeState() {
        long hash = 1469598103934665603L;
        hash = hash * 31 + getSelectedItemId();
        for (MenuItem item : visibleItems()) {
            hash = hash * 31 + item.getItemId();
            hash = hash * 31 + (item.isChecked() ? 1 : 0);
            hash = hash * 31 + (item.isVisible() ? 1 : 0);
        }
        return hash;
    }

    private void updateCapsule() {
        int padLeft = getPaddingLeft();
        int padRight = getPaddingRight();
        int available = getWidth() - padLeft - padRight;
        int width = contentWidth(available);
        float left = padLeft + (available - width) / 2f;
        float right = left + width;
        float top = getPaddingTop();
        float bottom = getHeight() - getPaddingBottom() - dp(8);
        if (bottom <= top) bottom = getHeight();
        mCapsule.set(left, top, right, bottom);
    }

    private boolean hitCapsule(float x, float y) {
        if (mCapsule.isEmpty()) return false;
        float r = Math.min(mCapsule.width(), mCapsule.height()) / 2f;
        float cx = Math.max(mCapsule.left + r, Math.min(x, mCapsule.right - r));
        float cy = Math.max(mCapsule.top + r, Math.min(y, mCapsule.bottom - r));
        float dx = x - cx;
        float dy = y - cy;
        return dx * dx + dy * dy <= r * r;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            updateCapsule();
            if (!hitCapsule(event.getX(), event.getY())) return false;
        }
        return super.dispatchTouchEvent(event);
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        updateCapsule();
        if (mCapsule.isEmpty()) {
            super.dispatchDraw(canvas);
            return;
        }
        float radius = mCapsule.height() / 2f;
        mPaint.setStyle(Paint.Style.FILL);
        mPaint.setColor(mSurface);
        canvas.drawRoundRect(mCapsule, radius, radius, mPaint);
        mPaint.setStyle(Paint.Style.STROKE);
        mPaint.setStrokeWidth(dp(1));
        mPaint.setColor(mOutline);
        canvas.drawRoundRect(mCapsule, radius, radius, mPaint);

        List<MenuItem> items = visibleItems();
        int count = items.size();
        if (count == 0) {
            super.dispatchDraw(canvas);
            return;
        }
        MenuItem selected = selectedItem(items);
        float itemWidth = mCapsule.width() / count;
        float centerY = mCapsule.centerY();
        int iconSize = (int) dp(24);
        int iconHalf = iconSize / 2;

        for (int i = 0; i < count; i++) {
            MenuItem item = items.get(i);
            if (item == selected) continue;
            Drawable icon = item.getIcon();
            if (icon == null) continue;
            icon = icon.mutate();
            icon.setTintList(ColorStateList.valueOf(mContent));
            float cx = mCapsule.left + itemWidth * (i + 0.5f);
            icon.setBounds((int) (cx - iconHalf), (int) (centerY - iconHalf),
                    (int) (cx + iconHalf), (int) (centerY + iconHalf));
            icon.draw(canvas);
        }

        if (selected != null) {
            int selectedIndex = items.indexOf(selected);
            float cx = mCapsule.left + itemWidth * (selectedIndex + 0.5f);
            CharSequence title = selected.getTitle() != null
                    ? selected.getTitle() : selected.getTitleCondensed();
            mTextPaint.setTextSize(sp(13));
            mTextPaint.setColor(mSelectedContent);
            float gap = dp(6);
            float padding = dp(16);
            float maxPillWidth = Math.min(mCapsule.width() - dp(8),
                    itemWidth + dp(84));
            float maxTextWidth = Math.max(dp(8),
                    maxPillWidth - padding * 2 - iconSize - gap);
            CharSequence shown = title;
            float textWidth = 0f;
            if (!TextUtils.isEmpty(shown)) {
                shown = TextUtils.ellipsize(shown, mTextPaint, maxTextWidth,
                        TextUtils.TruncateAt.END);
                textWidth = mTextPaint.measureText(shown.toString());
            }
            float pillWidth = Math.max(itemWidth - dp(4), Math.min(maxPillWidth,
                    iconSize + gap + textWidth + padding * 2));
            float pillHeight = mCapsule.height() - dp(8);
            float pillLeft = cx - pillWidth / 2f;
            if (pillLeft < mCapsule.left) pillLeft = mCapsule.left;
            if (pillLeft + pillWidth > mCapsule.right) {
                pillLeft = mCapsule.right - pillWidth;
            }
            float pillTop = mCapsule.top + dp(4);
            mPill.set(pillLeft, pillTop, pillLeft + pillWidth, pillTop + pillHeight);

            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(mSelection);
            canvas.drawRoundRect(mPill, pillHeight / 2f, pillHeight / 2f, mPaint);

            float totalWidth = iconSize + (textWidth > 0f ? gap + textWidth : 0f);
            float startX = mPill.left + (mPill.width() - totalWidth) / 2f;
            Drawable icon = selected.getIcon();
            if (icon != null) {
                icon = icon.mutate();
                icon.setTintList(ColorStateList.valueOf(mSelectedContent));
                float iconCx = startX + iconHalf;
                float iconCy = mPill.centerY();
                icon.setBounds((int) (iconCx - iconHalf), (int) (iconCy - iconHalf),
                        (int) (iconCx + iconHalf), (int) (iconCy + iconHalf));
                icon.draw(canvas);
            }
            if (textWidth > 0f) {
                float baseline = mPill.centerY()
                        - (mTextPaint.descent() + mTextPaint.ascent()) / 2f;
                canvas.drawText(shown.toString(), startX + iconSize + gap, baseline,
                        mTextPaint);
            }
        }
        super.dispatchDraw(canvas);
    }
}