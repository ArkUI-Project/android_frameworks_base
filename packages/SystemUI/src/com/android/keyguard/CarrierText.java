/*
 * Copyright (C) 2012 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.keyguard;

import android.content.Context;
import android.content.res.TypedArray;
import android.text.TextUtils;
import android.text.method.SingleLineTransformationMethod;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

import com.android.systemui.res.R;

import java.util.Locale;

/** The names of the carriers in one line, or one line for each of them if they contain breaks. */
public class CarrierText extends TextView {
    /** The size of the carriers in the shade. Not in sp: two lines have to fit the status bar. */
    private static final float LINES_TEXT_SIZE_DP = 13f;
    private static final int MAX_LINES = 2;
    /**
     * Moves two lines down until the first of them is as high as the icons on the other side. With
     * both of them centred the first one is close to the edge and the round corner of the screen.
     */
    private static final float LINES_SHIFT_DP = 7.5f;

    private final boolean mAllCaps;
    private boolean mShowsLines;
    private float mOneLineTextSize;

    private final boolean mShowMissingSim;

    private final boolean mShowAirplaneMode;

    private final String mDebugLocation;

    public CarrierText(Context context) {
        this(context, null);
    }

    public CarrierText(Context context, AttributeSet attrs) {
        super(context, attrs);
        boolean useAllCaps;
        TypedArray a = context.getTheme().obtainStyledAttributes(
                attrs, R.styleable.CarrierText, 0, 0);
        try {
            useAllCaps = a.getBoolean(R.styleable.CarrierText_allCaps, false);
            mShowAirplaneMode = a.getBoolean(R.styleable.CarrierText_showAirplaneMode, false);
            mShowMissingSim = a.getBoolean(R.styleable.CarrierText_showMissingSim, false);
            mDebugLocation = a.getString(R.styleable.CarrierText_debugLocation);
        } finally {
            a.recycle();
        }
        mAllCaps = useAllCaps;
        setTransformationMethod(
                new CarrierTextTransformationMethod(mContext, mAllCaps, mShowsLines));
    }

    @Override
    public void setText(CharSequence text, BufferType type) {
        super.setText(text, type);
        final boolean lines = text != null && TextUtils.indexOf(text, '\n') >= 0;
        if (mShowsLines == lines) return;
        mShowsLines = lines;
        if (lines) {
            mOneLineTextSize = getTextSize();
            setSingleLine(false);
            setMaxLines(MAX_LINES);
            // Names that are too long get shortened, they don't move into the line of the other.
            setHorizontallyScrolling(true);
            applyLinesPlacement();
        } else {
            setTranslationY(0f);
            setSingleLine(true);
            super.setTextSize(TypedValue.COMPLEX_UNIT_PX, mOneLineTextSize);
        }
        setTransformationMethod(
                new CarrierTextTransformationMethod(mContext, mAllCaps, mShowsLines));
        updateEllipsize();
    }

    private void applyLinesPlacement() {
        super.setTextSize(TypedValue.COMPLEX_UNIT_DIP, LINES_TEXT_SIZE_DP);
        setTranslationY(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, LINES_SHIFT_DP,
                getResources().getDisplayMetrics()));
    }

    @Override
    public void setTextSize(int unit, float size) {
        if (mShowsLines) {
            mOneLineTextSize = TypedValue.applyDimension(
                    unit, size, getResources().getDisplayMetrics());
        } else {
            super.setTextSize(unit, size);
        }
    }

    @Override
    public void setTextAppearance(Context context, int resId) {
        super.setTextAppearance(context, resId);
        if (mShowsLines) {
            mOneLineTextSize = getTextSize();
            applyLinesPlacement();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (mShowsLines && w != oldw) {
            // The names are shortened to the width of this view.
            post(() -> setTransformationMethod(
                    new CarrierTextTransformationMethod(mContext, mAllCaps, mShowsLines)));
        }
    }

    private void updateEllipsize() {
        // Only show marquee when visible
        setEllipsize(getVisibility() == VISIBLE && !mShowsLines
                ? TextUtils.TruncateAt.MARQUEE : TextUtils.TruncateAt.END);
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        // Only show marquee when visible
        if (visibility == VISIBLE && !mShowsLines) {
            setEllipsize(TextUtils.TruncateAt.MARQUEE);
        } else {
            setEllipsize(TextUtils.TruncateAt.END);
        }
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        // Clear selected state set by CarrierTextController so "selected" not announced by
        // accessibility but we can still marquee.
        info.setSelected(false);
    }

    public boolean getShowAirplaneMode() {
        return mShowAirplaneMode;
    }

    public boolean getShowMissingSim() {
        return mShowMissingSim;
    }

    public String getDebugLocation() {
        return mDebugLocation;
    }

    private static class CarrierTextTransformationMethod extends SingleLineTransformationMethod {
        private final Locale mLocale;
        private final boolean mAllCaps;
        private final boolean mLines;

        CarrierTextTransformationMethod(Context context, boolean allCaps, boolean lines) {
            mLines = lines;
            mLocale = context.getResources().getConfiguration().locale;
            mAllCaps = allCaps;
        }

        @Override
        public CharSequence getTransformation(CharSequence source, View view) {
            source = mLines ? shortenLines(source, (TextView) view)
                    : super.getTransformation(source, view);

            if (mAllCaps && source != null) {
                source = source.toString().toUpperCase(mLocale);
            }

            return source;
        }

        private static CharSequence shortenLines(CharSequence source, TextView view) {
            final int width = view.getWidth() - view.getTotalPaddingLeft()
                    - view.getTotalPaddingRight();
            if (source == null || width <= 0) return source;
            final StringBuilder result = new StringBuilder();
            for (String line : source.toString().split("\n")) {
                if (result.length() > 0) result.append('\n');
                result.append(TextUtils.ellipsize(
                        line, view.getPaint(), width, TextUtils.TruncateAt.END));
            }
            return result;
        }
    }
}
