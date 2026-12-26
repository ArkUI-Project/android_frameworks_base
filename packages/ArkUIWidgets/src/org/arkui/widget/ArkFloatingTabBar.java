/* Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.arkui.widget;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import com.google.android.material.bottomnavigation.BottomNavigationView;

/** Floating Android View navigation that retains Material menus, badges and selection callbacks. */
public final class ArkFloatingTabBar extends BottomNavigationView {
    private final FloatingTabDecoration mDecoration;

    public ArkFloatingTabBar(Context context, AttributeSet attrs) {
        super(context, attrs);
        mDecoration = new FloatingTabDecoration(this);
        setItemActiveIndicatorEnabled(false);
        setItemHorizontalTranslationEnabled(false);
        setLabelVisibilityMode(LABEL_VISIBILITY_SELECTED);
        setMinimumHeight(Math.max(getMinimumHeight(), mDecoration.dp(72)));
        ColorStateList colors = new ColorStateList(
                new int[][] {{android.R.attr.state_checked}, {}},
                new int[] {mDecoration.selectedContentColor(), mDecoration.contentColor()});
        setItemIconTintList(colors);
        setItemTextColor(colors);
        setClipChildren(false);
        setClipToPadding(false);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        View menu = getChildAt(0);
        if (menu != null && mDecoration != null
                && MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) menu.getLayoutParams();
            params.width = mDecoration.contentWidth(
                    MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight());
            params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            params.bottomMargin = mDecoration.dp(8);
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        mDecoration.draw(canvas, findViewById(getSelectedItemId()));
        super.dispatchDraw(canvas);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                && !mDecoration.hit(event.getX(), event.getY())) return false;
        return super.dispatchTouchEvent(event);
    }

    @Override
    protected void onDetachedFromWindow() {
        mDecoration.stop();
        super.onDetachedFromWindow();
    }
}
