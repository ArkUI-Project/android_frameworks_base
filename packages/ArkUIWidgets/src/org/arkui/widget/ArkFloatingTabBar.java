/* Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.arkui.widget;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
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
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;

import com.google.android.material.bottomnavigation.BottomNavigationView;

import java.util.ArrayList;
import java.util.List;

/**
 * Floating bottom navigation matching the SukiSU Material presentation:
 * a 64dp elevated capsule with no outline, 48dp item pills, a 24dp icon,
 * 14sp bold selected label, and content-width spring expansion of the
 * selected tab (padding 12->16dp, label width 0->text, fade in/out).
 */
public final class ArkFloatingTabBar extends BottomNavigationView {
    private static final long SPRING_DURATION_MS = 440L;
    private static final float SPRING_OMEGA = 20f; // sqrt(400) critically damped
    private static final long FADE_DURATION_MS = 220L;
    private static final float CAPSULE_HEIGHT_DP = 64f;
    private static final float CAPSULE_SIDE_MARGIN_DP = 24f;
    private static final float CAPSULE_VERTICAL_MARGIN_DP = 12f;
    private static final float INNER_PADDING_DP = 8f;
    private static final float ITEM_HEIGHT_DP = 48f;
    private static final float ICON_SIZE_DP = 24f;
    private static final float ICON_GAP_DP = 8f;
    private static final float PAD_UNSELECTED_DP = 12f;
    private static final float PAD_SELECTED_DP = 16f;
    private static final float LABEL_SIZE_SP = 14f;

    private static final TimeInterpolator SPRING = input -> {
        double x = input * (SPRING_DURATION_MS / 1000.0) * SPRING_OMEGA;
        return (float) (1.0 - (1.0 + x) * Math.exp(-x));
    };

    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint mTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final PathInterpolator mFadeInterpolator =
            new PathInterpolator(0.4f, 0f, 0.2f, 1f);
    private final RectF mCapsule = new RectF();
    private final int mSurface;
    private final int mSelection;
    private final int mSelectedContent;
    private final int mContent;
    private final Handler mHandler = new Handler(Looper.getMainLooper());

    private long mLastState = -1L;
    private OnItemSelectedListener mSelectedListener;
    private OnItemReselectedListener mReselectedListener;

    private ValueAnimator mAnimator;
    private boolean mAnimating;
    private float mAnimProgress = 1f;
    private float mFadeProgress = 1f;
    private int mTargetSelectedId;
    private int mLastLaidOutSelectedId = -1;
    private int[] mAnimIds = new int[0];
    private float[] mAnimStart = new float[0];
    private float[] mAnimEnd = new float[0];

    private final Runnable mSync = new Runnable() {
        @Override
        public void run() {
            if (!isAttachedToWindow()) return;
            long state = computeState();
            if (state != mLastState) {
                mLastState = state;
                invalidate();
            }
            mHandler.postDelayed(this, 100);
        }
    };

    public ArkFloatingTabBar(Context context) {
        this(context, null);
    }

    public ArkFloatingTabBar(Context context, AttributeSet attrs) {
        super(context, attrs);
        int surfaceAttr = themeAttribute(context, "colorSurfaceContainerHighest");
        if (surfaceAttr == 0) {
            surfaceAttr = themeAttribute(context, "colorSurfaceContainerHigh");
        }
        TypedArray t = context.obtainStyledAttributes(new int[] {
                surfaceAttr,
                themeAttribute(context, "colorPrimary"),
                themeAttribute(context, "colorOnPrimary"),
                themeAttribute(context, "colorOnSurfaceVariant"),
                android.R.attr.colorBackground,
                android.R.attr.textColorPrimary,
                android.R.attr.colorAccent,
                android.R.attr.textColorSecondary
        });
        try {
            int background = t.getColor(4, Color.WHITE);
            int foreground = t.getColor(5, Color.BLACK);
            int accent = t.getColor(6, foreground);
            int secondary = t.getColor(7, foreground);
            mSurface = t.getColor(0, blend(background, foreground, 0.09f));
            mSelection = t.getColor(1, accent);
            mSelectedContent = t.getColor(2, contrastFor(mSelection));
            mContent = t.getColor(3, secondary);
        } finally {
            t.recycle();
        }
        setBackground(null);
        setClipChildren(false);
        setClipToPadding(false);
        setElevation(dp(6));
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                updateCapsule();
                if (mCapsule.width() > 0f && mCapsule.height() > 0f) {
                    outline.setRoundRect(Math.round(mCapsule.left), Math.round(mCapsule.top),
                            Math.round(mCapsule.right), Math.round(mCapsule.bottom),
                            mCapsule.height() / 2f);
                } else {
                    outline.setEmpty();
                }
            }
        });
        setItemActiveIndicatorEnabled(false);
        setItemHorizontalTranslationEnabled(false);
        setItemRippleColor(ColorStateList.valueOf(Color.TRANSPARENT));
        setLabelVisibilityMode(LABEL_VISIBILITY_SELECTED);
        setMinimumHeight(0);
        setItemIconTintList(ColorStateList.valueOf(mContent));
        setItemTextColor(ColorStateList.valueOf(mContent));
        View menu = getChildAt(0);
        if (menu != null) {
            menu.setAlpha(0f);
            menu.setBackground(null);
        }
        mTextPaint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        mTextPaint.setTextAlign(Paint.Align.LEFT);
    }

    private static int themeAttribute(Context context, String name) {
        return context.getResources().getIdentifier(name, "attr", context.getPackageName());
    }

    private static int blend(int from, int to, float ratio) {
        float r = Math.max(0f, Math.min(1f, ratio));
        float inv = 1f - r;
        return Color.argb(
                Math.round(Color.alpha(from) * inv + Color.alpha(to) * r),
                Math.round(Color.red(from) * inv + Color.red(to) * r),
                Math.round(Color.green(from) * inv + Color.green(to) * r),
                Math.round(Color.blue(from) * inv + Color.blue(to) * r));
    }

    private static int contrastFor(int color) {
        double luminance = (0.299 * Color.red(color) + 0.587 * Color.green(color)
                + 0.114 * Color.blue(color)) / 255.0;
        return luminance > 0.5 ? blend(color, Color.BLACK, 0.78f) : Color.WHITE;
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }

    private float sp(float value) {
        return value * getResources().getDisplayMetrics().scaledDensity;
    }

    private int contentWidth(int availableWidth) {
        return Math.min((int) dp(480),
                Math.max(0, availableWidth - (int) dp(CAPSULE_SIDE_MARGIN_DP * 2f)));
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        View menu = getChildAt(0);
        if (menu != null && MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) menu.getLayoutParams();
            params.width = contentWidth(MeasureSpec.getSize(widthSpec)
                    - getPaddingLeft() - getPaddingRight());
            params.height = (int) dp(CAPSULE_HEIGHT_DP);
            params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            params.topMargin = (int) dp(CAPSULE_VERTICAL_MARGIN_DP);
            params.bottomMargin = (int) dp(CAPSULE_VERTICAL_MARGIN_DP);
            menu.setAlpha(0f);
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        invalidateOutline();
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        invalidateOutline();
        layoutMenuItems();
        mLastState = computeState();
        invalidate();
    }

    private void layoutMenuItems() {
        View child = getChildAt(0);
        if (!(child instanceof ViewGroup)) return;
        ViewGroup menu = (ViewGroup) child;
        List<MenuItem> items = visibleItems();
        if (items.isEmpty()) return;
        MenuItem selected = selectedItem(items);
        int selectedIndex = items.indexOf(selected);
        float menuWidth = menu.getWidth();
        if (menuWidth <= 0f) return;
        float innerPad = dp(INNER_PADDING_DP);
        float innerWidth = menuWidth - innerPad * 2f;
        int count = items.size();
        float baseWidth = dp(ITEM_HEIGHT_DP);
        float maxTextWidth = Math.max(0f,
                innerWidth - (count - 1) * baseWidth - dp(64));
        float[] widths = new float[count];
        float total = 0f;
        for (int i = 0; i < count; i++) {
            float textWidth = 0f;
            if (i == selectedIndex) {
                CharSequence title = ellipsizeTitle(items.get(i), maxTextWidth);
                if (title != null) textWidth = mTextPaint.measureText(title.toString());
                widths[i] = baseWidth + dp(2f * (PAD_SELECTED_DP - PAD_UNSELECTED_DP))
                        + dp(ICON_GAP_DP) + textWidth;
            } else {
                widths[i] = baseWidth;
            }
            total += widths[i];
        }
        float gap = count > 1 ? Math.max(0f, (innerWidth - total) / (count - 1)) : 0f;
        float itemHeight = dp(ITEM_HEIGHT_DP);
        int itemTop = Math.round((menu.getHeight() - itemHeight) / 2f);
        int itemBottom = itemTop + Math.round(itemHeight);
        float x = innerPad;
        int itemIndex = 0;
        for (int i = 0; i < menu.getChildCount() && itemIndex < count; i++) {
            View itemView = menu.getChildAt(i);
            if (itemView.getVisibility() != VISIBLE) continue;
            float width = widths[itemIndex];
            itemView.layout(Math.round(x), itemTop, Math.round(x + width), itemBottom);
            x += width + gap;
            itemIndex++;
        }
        if (selected != null) mLastLaidOutSelectedId = selected.getItemId();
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
        if (mAnimator != null) {
            mAnimator.cancel();
            mAnimator = null;
        }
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
        float top = getPaddingTop() + dp(CAPSULE_VERTICAL_MARGIN_DP);
        float height = dp(CAPSULE_HEIGHT_DP);
        mCapsule.set(left, top, left + width, top + height);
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

    private CharSequence ellipsizeTitle(MenuItem item, float maxWidth) {
        CharSequence title = item.getTitle();
        if (TextUtils.isEmpty(title) || maxWidth <= 0f) return null;
        mTextPaint.setTextSize(sp(LABEL_SIZE_SP));
        return TextUtils.ellipsize(title, mTextPaint, maxWidth, TextUtils.TruncateAt.END);
    }

    private float currentSelectionValue(int itemId) {
        if (mAnimating) {
            for (int i = 0; i < mAnimIds.length; i++) {
                if (mAnimIds[i] == itemId) {
                    return mAnimStart[i] + (mAnimEnd[i] - mAnimStart[i]) * mAnimProgress;
                }
            }
        }
        return itemId == mTargetSelectedId ? 1f : 0f;
    }

    private float labelAlphaFor(int itemId) {
        if (!mAnimating) return itemId == mTargetSelectedId ? 1f : 0f;
        for (int i = 0; i < mAnimIds.length; i++) {
            if (mAnimIds[i] != itemId) continue;
            float start = mAnimStart[i];
            float end = mAnimEnd[i];
            if (end > start + 0.001f) return mFadeInterpolator.getInterpolation(mFadeProgress);
            if (end < start - 0.001f) return 1f - mFadeInterpolator.getInterpolation(mFadeProgress);
            return end > 0.5f ? 1f : 0f;
        }
        return itemId == mTargetSelectedId ? 1f : 0f;
    }

    private void snapshotSelectionState(List<MenuItem> items, int selectedId) {
        int count = items.size();
        mAnimIds = new int[count];
        mAnimStart = new float[count];
        mAnimEnd = new float[count];
        for (int i = 0; i < count; i++) {
            int id = items.get(i).getItemId();
            mAnimIds[i] = id;
            float value = id == selectedId ? 1f : 0f;
            mAnimStart[i] = value;
            mAnimEnd[i] = value;
        }
        mAnimProgress = 1f;
        mFadeProgress = 1f;
        mAnimating = false;
    }

    private void startSelectionTransition(List<MenuItem> items, int newSelectedId) {
        int count = items.size();
        int[] ids = new int[count];
        float[] start = new float[count];
        float[] end = new float[count];
        for (int i = 0; i < count; i++) {
            int id = items.get(i).getItemId();
            ids[i] = id;
            start[i] = currentSelectionValue(id);
            end[i] = id == newSelectedId ? 1f : 0f;
        }
        mAnimIds = ids;
        mAnimStart = start;
        mAnimEnd = end;
        mAnimProgress = 0f;
        mFadeProgress = 0f;
        mAnimating = true;
        if (mAnimator != null) {
            mAnimator.cancel();
            mAnimator = null;
        }
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(SPRING_DURATION_MS);
        animator.setInterpolator(SPRING);
        animator.addUpdateListener(a -> {
            mAnimProgress = a.getAnimatedFraction();
            mFadeProgress = Math.min(1f,
                    a.getCurrentPlayTime() / (float) FADE_DURATION_MS);
            invalidate();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mAnimator == animation) {
                    mAnimating = false;
                    mAnimProgress = 1f;
                    mFadeProgress = 1f;
                    mAnimator = null;
                    invalidate();
                }
            }
        });
        mAnimator = animator;
        animator.start();
    }

    private void drawIcon(Canvas canvas, MenuItem item, float cx, float cy, int color) {
        Drawable icon = item.getIcon();
        if (icon == null) return;
        icon = icon.mutate();
        icon.setTintList(ColorStateList.valueOf(color));
        icon.setAlpha(255);
        int half = Math.round(dp(ICON_SIZE_DP) / 2f);
        icon.setBounds(Math.round(cx) - half, Math.round(cy) - half,
                Math.round(cx) + half, Math.round(cy) + half);
        icon.draw(canvas);
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        updateCapsule();
        if (mCapsule.isEmpty()) {
            super.dispatchDraw(canvas);
            return;
        }
        float capsuleRadius = mCapsule.height() / 2f;
        mPaint.setStyle(Paint.Style.FILL);
        mPaint.setColor(mSurface);
        canvas.drawRoundRect(mCapsule, capsuleRadius, capsuleRadius, mPaint);

        List<MenuItem> items = visibleItems();
        if (items.isEmpty()) {
            super.dispatchDraw(canvas);
            return;
        }
        MenuItem selected = selectedItem(items);
        int selectedId = selected.getItemId();
        if (mTargetSelectedId == 0) {
            mTargetSelectedId = selectedId;
            snapshotSelectionState(items, selectedId);
        } else if (selectedId != mTargetSelectedId) {
            startSelectionTransition(items, selectedId);
            mTargetSelectedId = selectedId;
        }

        int count = items.size();
        float innerPad = dp(INNER_PADDING_DP);
        float innerLeft = mCapsule.left + innerPad;
        float innerWidth = mCapsule.width() - innerPad * 2f;
        float baseWidth = dp(48);
        float maxTextWidth = Math.max(0f,
                innerWidth - (count - 1) * baseWidth - dp(64));
        CharSequence[] titles = new CharSequence[count];
        float[] textWidths = new float[count];
        float[] selections = new float[count];
        float[] widths = new float[count];
        float total = 0f;
        for (int i = 0; i < count; i++) {
            MenuItem item = items.get(i);
            titles[i] = ellipsizeTitle(item, maxTextWidth);
            if (titles[i] != null) textWidths[i] = mTextPaint.measureText(titles[i].toString());
            selections[i] = currentSelectionValue(item.getItemId());
            widths[i] = baseWidth
                    + selections[i] * (dp(2f * (PAD_SELECTED_DP - PAD_UNSELECTED_DP))
                    + dp(ICON_GAP_DP) + textWidths[i]);
            total += widths[i];
        }
        float gap = count > 1 ? Math.max(0f, (innerWidth - total) / (count - 1)) : 0f;
        float itemHeight = dp(ITEM_HEIGHT_DP);
        float itemTop = mCapsule.centerY() - itemHeight / 2f;
        float itemBottom = itemTop + itemHeight;
        float itemRadius = itemHeight / 2f;
        float centerY = mCapsule.centerY();
        float x = innerLeft;
        for (int i = 0; i < count; i++) {
            MenuItem item = items.get(i);
            float sel = selections[i];
            float width = widths[i];
            float left = x;
            x += width + gap;

            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(blend(mSurface, mSelection, sel));
            canvas.drawRoundRect(left, itemTop, left + width, itemBottom,
                    itemRadius, itemRadius, mPaint);

            int contentColor = blend(mContent, mSelectedContent, sel);
            float padding = dp(PAD_UNSELECTED_DP
                    + (PAD_SELECTED_DP - PAD_UNSELECTED_DP) * sel);
            float iconCenterX = left + padding + dp(ICON_SIZE_DP) / 2f;
            drawIcon(canvas, item, iconCenterX, centerY, contentColor);

            CharSequence title = titles[i];
            if (title != null) {
                float labelWidth = textWidths[i] * sel;
                float alpha = labelAlphaFor(item.getItemId());
                if (labelWidth > 0.5f && alpha > 0.001f) {
                    float textLeft = left + padding + dp(ICON_SIZE_DP)
                            + dp(ICON_GAP_DP) * sel;
                    mTextPaint.setTextSize(sp(LABEL_SIZE_SP));
                    mTextPaint.setColor(contentColor);
                    mTextPaint.setAlpha(Math.round(alpha * 255f));
                    float baseline = centerY
                            - (mTextPaint.descent() + mTextPaint.ascent()) / 2f;
                    int save = canvas.save();
                    canvas.clipRect(textLeft, itemTop, textLeft + labelWidth, itemBottom);
                    canvas.drawText(title.toString(), textLeft, baseline, mTextPaint);
                    canvas.restoreToCount(save);
                }
            }
        }
        super.dispatchDraw(canvas);
        if (mLastLaidOutSelectedId != selectedId) {
            post(this::requestLayout);
        }
    }
}