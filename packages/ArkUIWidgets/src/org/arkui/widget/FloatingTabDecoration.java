/* Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.arkui.widget;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.OvershootInterpolator;

/** Shared background and moving selection for native navigation views. */
public final class FloatingTabDecoration {
    private final ViewGroup mHost;
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect mItemRect = new Rect();
    private final RectF mPill = new RectF();
    private final RectF mTarget = new RectF();
    private final RectF mIndicator = new RectF();
    private final int mSurface;
    private final int mSelection;
    private final int mOutline;
    private final int mSelectedContent;
    private final int mContent;
    private ValueAnimator mAnimation;

    public FloatingTabDecoration(ViewGroup host) {
        mHost = host;
        Context context = host.getContext();
        TypedArray t = context.obtainStyledAttributes(new int[] {
                themeAttribute(context, "colorSurfaceContainerHigh"),
                themeAttribute(context, "colorSecondaryContainer"),
                themeAttribute(context, "colorOutlineVariant"),
                themeAttribute(context, "colorOnSecondaryContainer"),
                themeAttribute(context, "colorOnSurfaceVariant"), android.R.attr.colorBackground,
                android.R.attr.colorAccent, android.R.attr.textColorPrimary,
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
        host.setBackground(null);
        host.setElevation(dp(5));
        host.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                updatePill();
                if (!mPill.isEmpty()) {
                    outline.setRoundRect((int) mPill.left, (int) mPill.top, (int) mPill.right,
                            (int) mPill.bottom, mPill.height() / 2f);
                }
            }
        });
    }

    private static int themeAttribute(Context context, String name) {
        // Host apps bring their own Material version; legacy themes may omit these tokens.
        return context.getResources().getIdentifier(name, "attr", context.getPackageName());
    }

    public int dp(float value) {
        return Math.round(value * mHost.getResources().getDisplayMetrics().density);
    }

    public int selectedContentColor() {
        return mSelectedContent;
    }

    public int contentColor() {
        return mContent;
    }

    public int contentWidth(int availableWidth) {
        return Math.min(dp(480), Math.max(0, availableWidth - dp(32)));
    }

    private void updatePill() {
        float left = mHost.getPaddingLeft();
        float right = mHost.getWidth() - mHost.getPaddingRight();
        int width = contentWidth(Math.round(right - left));
        float center = (left + right) / 2f;
        mPill.set(center - width / 2f, mHost.getPaddingTop(), center + width / 2f,
                mHost.getHeight() - mHost.getPaddingBottom() - dp(8));
    }

    public boolean hit(float x, float y) {
        updatePill();
        if (!mPill.contains(x, y)) return false;
        float r = Math.min(mPill.width(), mPill.height()) / 2f;
        float centerX = Math.max(mPill.left + r, Math.min(x, mPill.right - r));
        float centerY = Math.max(mPill.top + r, Math.min(y, mPill.bottom - r));
        float dx = x - centerX;
        float dy = y - centerY;
        return dx * dx + dy * dy <= r * r;
    }

    public void draw(Canvas canvas, View selected) {
        updatePill();
        if (mPill.isEmpty()) return;
        mPaint.setStyle(Paint.Style.FILL);
        mPaint.setColor(mSurface);
        float radius = mPill.height() / 2f;
        canvas.drawRoundRect(mPill, radius, radius, mPaint);
        mPaint.setStyle(Paint.Style.STROKE);
        mPaint.setStrokeWidth(dp(1));
        mPaint.setColor(mOutline);
        canvas.drawRoundRect(mPill, radius, radius, mPaint);
        mPaint.setStyle(Paint.Style.FILL);
        if (selected == null || selected.getVisibility() != View.VISIBLE
                || selected.getWidth() == 0) {
            stop();
            mTarget.setEmpty();
            mIndicator.setEmpty();
            return;
        }
        mItemRect.set(0, 0, selected.getWidth(), selected.getHeight());
        mHost.offsetDescendantRectToMyCoords(selected, mItemRect);
        float halfWidth = Math.min(mItemRect.width() / 2f - dp(4), dp(50));
        float inset = dp(4);
        mItemRect.set((int) (mItemRect.exactCenterX() - halfWidth), (int) (mPill.top + inset),
                (int) (mItemRect.exactCenterX() + halfWidth), (int) (mPill.bottom - inset));
        if (mTarget.left != mItemRect.left || mTarget.top != mItemRect.top
                || mTarget.right != mItemRect.right || mTarget.bottom != mItemRect.bottom) {
            moveToItem();
        }
        if (!mIndicator.isEmpty()) {
            mPaint.setColor(mSelection);
            int save = canvas.save();
            canvas.clipRect(mPill);
            canvas.drawRoundRect(mIndicator, mIndicator.height() / 2f, mIndicator.height() / 2f,
                    mPaint);
            canvas.restoreToCount(save);
        }
    }

    private void moveToItem() {
        stop();
        mTarget.set(mItemRect);
        if (mIndicator.isEmpty() || (Build.VERSION.SDK_INT >= 26
                && !ValueAnimator.areAnimatorsEnabled())) {
            mIndicator.set(mTarget);
            return;
        }
        RectF from = new RectF(mIndicator);
        mAnimation = ValueAnimator.ofFloat(0f, 1f);
        mAnimation.setDuration(280);
        mAnimation.setInterpolator(new OvershootInterpolator(0.65f));
        mAnimation.addUpdateListener(animation -> {
            float t = (Float) animation.getAnimatedValue();
            float stretch = dp(5) * (float) Math.sin(Math.PI * Math.min(1f, t));
            mIndicator.set(lerp(from.left, mTarget.left, t) - stretch,
                    lerp(from.top, mTarget.top, t), lerp(from.right, mTarget.right, t) + stretch,
                    lerp(from.bottom, mTarget.bottom, t));
            mHost.invalidate();
        });
        mAnimation.start();
    }

    public void stop() {
        if (mAnimation != null) {
            mAnimation.cancel();
            mAnimation = null;
        }
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static int blend(int a, int b, float t) {
        return Color.rgb(Math.round(lerp(Color.red(a), Color.red(b), t)),
                Math.round(lerp(Color.green(a), Color.green(b), t)),
                Math.round(lerp(Color.blue(a), Color.blue(b), t)));
    }
}
