/*
 * Copyright (C) 2023 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.shade.carrier;

import android.annotation.StyleRes;
import android.content.Context;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.android.systemui.Flags;
import com.android.systemui.res.R;

/**
 * Displays Carrier name and network status in the shade header
 */
public class ShadeCarrierGroup extends LinearLayout {

    private boolean mStacked;

    public ShadeCarrierGroup(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        if (Flags.fixShadeHeaderWrongIconSize()) {
            getNoSimTextView().setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        }
    }

    TextView getNoSimTextView() {
        return findViewById(R.id.no_carrier_text);
    }

    ShadeCarrier getCarrier1View() {
        return findViewById(R.id.carrier1);
    }

    ShadeCarrier getCarrier2View() {
        return findViewById(R.id.carrier2);
    }

    ShadeCarrier getCarrier3View() {
        return findViewById(R.id.carrier3);
    }

    View getCarrierDivider1() {
        return findViewById(R.id.shade_carrier_divider1);
    }

    View getCarrierDivider2() {
        return findViewById(R.id.shade_carrier_divider2);
    }

    /**
     * Shows one line per SIM, one below the other, for the narrow space next to the camera.
     */
    public void setStacked(boolean stacked) {
        final int orientation = stacked ? VERTICAL : HORIZONTAL;
        if (mStacked == stacked && getOrientation() == orientation) {
            return;
        }
        mStacked = stacked;
        setOrientation(orientation);
        setGravity(Gravity.CENTER_VERTICAL | (stacked ? Gravity.START : Gravity.END));
        for (ShadeCarrier carrier : new ShadeCarrier[] {
                getCarrier1View(), getCarrier2View(), getCarrier3View()}) {
            final LayoutParams lp = (LayoutParams) carrier.getLayoutParams();
            lp.height = stacked ? LayoutParams.WRAP_CONTENT : LayoutParams.MATCH_PARENT;
            lp.weight = stacked ? 0 : 1;
            carrier.setLayoutParams(lp);
            carrier.setStacked(stacked);
        }
        for (View divider : new View[] {getCarrierDivider1(), getCarrierDivider2()}) {
            final LayoutParams lp = (LayoutParams) divider.getLayoutParams();
            lp.height = stacked ? 0 : LayoutParams.MATCH_PARENT;
            lp.weight = stacked || divider == getCarrierDivider1() ? 0 : 1;
            divider.setLayoutParams(lp);
        }
    }

    /** Update the text appearance of the text and the tint of the icon */
    public void updateTextAppearanceAndTint(@StyleRes int resId, int fgColor, int bgColor) {
        getNoSimTextView().setTextAppearance(resId);
        getCarrier1View().updateTextAppearanceAndTint(resId, fgColor, bgColor);
        getCarrier2View().updateTextAppearanceAndTint(resId, fgColor, bgColor);
        getCarrier3View().updateTextAppearanceAndTint(resId, fgColor, bgColor);
    }
}
