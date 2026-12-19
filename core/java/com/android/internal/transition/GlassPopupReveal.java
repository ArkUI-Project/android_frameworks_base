/*
 * Copyright (C) 2026 The ArkUI Project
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

package com.android.internal.transition;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.annotation.Nullable;
import android.content.Context;
import android.graphics.Rect;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.LayerDrawable;
import android.transition.Transition;
import android.transition.TransitionListenerAdapter;
import android.transition.TransitionValues;
import android.transition.Visibility;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
import android.view.animation.PathInterpolator;

import com.android.internal.graphics.drawable.BackgroundBlurDrawable;

/**
 * Global popup reveal transition fusing miuix GlassPopup motion physics
 * (anchor-directed aspect morph, optical content blur dissolve, fast-legible
 * opacity curve, and damped spring settle) with Material 3 Expressive spatial
 * transitions.
 *
 * @hide
 */
public class GlassPopupReveal extends Visibility {
    private static final long DEFAULT_ENTER_DURATION_MS = 320L;
    private static final long DEFAULT_EXIT_DURATION_MS = 200L;

    // Fused miuix GlassMotion.popupMorph (damping ~0.82) + Material Expressive settle.
    private static final TimeInterpolator SPRING_ENTER = createSpringInterpolator(0.82f, 11.8f);
    private static final TimeInterpolator ALPHA_IN_EASE = new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);
    private static final TimeInterpolator EXIT_EASE = new PathInterpolator(0.32f, 0f, 0.85f, 1f);

    // Directional aspect-ratio start/exit scales: opens slightly wider/flatter
    // from the anchor corner and leaves larger than it arrived.
    private static final float ENTER_START_SCALE_X = 0.78f;
    private static final float ENTER_START_SCALE_Y = 0.58f;
    private static final float EXIT_END_SCALE_X = 0.82f;
    private static final float EXIT_END_SCALE_Y = 0.70f;

    // Optical content blur dissolve (pixels, matching miuix GlassMotion blur philosophy).
    private static final float ENTER_BLUR_PX = 18f;
    private static final float EXIT_BLUR_PX = 16f;
    private static final float MIN_BLUR_PX = 0.75f;

    private static final float ALPHA_IN_END_FRACTION = 0.54f;
    private static final float BLUR_IN_END_FRACTION = 0.62f;

    public GlassPopupReveal() {
        super();
    }

    public GlassPopupReveal(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    private static TimeInterpolator createSpringInterpolator(float dampingRatio, float omega) {
        final float wd = omega * (float) Math.sqrt(Math.max(0.01f, 1f - dampingRatio * dampingRatio));
        final float endDecay = (float) Math.exp(-dampingRatio * omega);
        final float endValue = 1f - endDecay * ((float) Math.cos(wd)
                + (dampingRatio * omega / wd) * (float) Math.sin(wd));
        return t -> {
            if (t <= 0f) return 0f;
            if (t >= 1f) return 1f;
            final float decay = (float) Math.exp(-dampingRatio * omega * t);
            final float val = 1f - decay * ((float) Math.cos(wd * t)
                    + (dampingRatio * omega / wd) * (float) Math.sin(wd * t));
            return val / endValue;
        };
    }

    @Override
    public Animator onAppear(ViewGroup sceneRoot, View view,
            TransitionValues startValues, TransitionValues endValues) {
        if (view == null) {
            return null;
        }
        return createMorphAnimator(view, true);
    }

    @Override
    public Animator onDisappear(ViewGroup sceneRoot, View view,
            TransitionValues startValues, TransitionValues endValues) {
        if (view == null) {
            return null;
        }
        return createMorphAnimator(view, false);
    }

    private Animator createMorphAnimator(final View view, final boolean entering) {
        final float baseScaleX = view.getScaleX();
        final float baseScaleY = view.getScaleY();
        final float baseTx = view.getTranslationX();
        final float baseTy = view.getTranslationY();
        final float baseAlpha = view.getAlpha() > 0f ? view.getAlpha() : 1f;
        final boolean hadCustomPivot = view.isPivotSet();
        final float origPivotX = view.getPivotX();
        final float origPivotY = view.getPivotY();

        final float w = Math.max(1f, view.getWidth());
        final float h = Math.max(1f, view.getHeight());
        final float[] pivot = resolvePivot(w, h, getEpicenter());
        final float px = pivot[0];
        final float py = pivot[1];

        final float density = view.getResources().getDisplayMetrics().density;
        final float driftX = px <= w * 0.35f ? -4f * density
                : (px >= w * 0.65f ? 4f * density : 0f);
        final float driftY = py <= h * 0.35f ? -6f * density
                : (py >= h * 0.65f ? 6f * density : 0f);

        final BackgroundBlurDrawable blurDrawable = findBackgroundBlurDrawable(view.getBackground());
        final View blurTarget = findBlurTarget(view, blurDrawable != null);

        view.setPivotX(px);
        view.setPivotY(py);
        view.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_HIGH);

        if (entering) {
            view.setScaleX(baseScaleX * ENTER_START_SCALE_X);
            view.setScaleY(baseScaleY * ENTER_START_SCALE_Y);
            view.setTranslationX(baseTx + driftX);
            view.setTranslationY(baseTy + driftY);
            view.setAlpha(0f);
            if (blurDrawable != null) {
                blurDrawable.setAlpha(0);
            }
        }

        final ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        final long configuredDuration = getDuration();
        animator.setDuration(configuredDuration >= 0L
                ? configuredDuration
                : (entering ? DEFAULT_ENTER_DURATION_MS : DEFAULT_EXIT_DURATION_MS));
        animator.setInterpolator(new LinearInterpolator());

        final float[] lastBlurPx = { -1f };
        animator.addUpdateListener(a -> {
            final float t = (float) a.getAnimatedValue();
            final float alphaRatio;
            final float blurPx;

            if (entering) {
                final float springT = SPRING_ENTER.getInterpolation(t);
                view.setScaleX(baseScaleX * (ENTER_START_SCALE_X + (1f - ENTER_START_SCALE_X) * springT));
                view.setScaleY(baseScaleY * (ENTER_START_SCALE_Y + (1f - ENTER_START_SCALE_Y) * springT));
                view.setTranslationX(baseTx + driftX * (1f - springT));
                view.setTranslationY(baseTy + driftY * (1f - springT));

                final float alphaT = Math.max(0f, Math.min(1f, t / ALPHA_IN_END_FRACTION));
                alphaRatio = ALPHA_IN_EASE.getInterpolation(alphaT);
                view.setAlpha(baseAlpha * alphaRatio);

                final float blurT = Math.max(0f, Math.min(1f, t / BLUR_IN_END_FRACTION));
                blurPx = (1f - blurT) * ENTER_BLUR_PX;
            } else {
                final float eased = EXIT_EASE.getInterpolation(t);
                view.setScaleX(baseScaleX * (1f - (1f - EXIT_END_SCALE_X) * eased));
                view.setScaleY(baseScaleY * (1f - (1f - EXIT_END_SCALE_Y) * eased));
                view.setTranslationX(baseTx + driftX * 0.65f * eased);
                view.setTranslationY(baseTy + driftY * 0.65f * eased);

                alphaRatio = Math.max(0f, Math.min(1f, 1f - t));
                view.setAlpha(baseAlpha * alphaRatio);

                blurPx = eased * EXIT_BLUR_PX;
            }

            if (blurDrawable != null) {
                blurDrawable.setAlpha(Math.round(255f * alphaRatio));
            }

            if (blurTarget != null && blurTarget.isHardwareAccelerated()) {
                final float quantized = blurPx >= MIN_BLUR_PX
                        ? Math.round(blurPx * 2f) * 0.5f
                        : 0f;
                if (quantized != lastBlurPx[0]) {
                    lastBlurPx[0] = quantized;
                    blurTarget.setRenderEffect(quantized >= MIN_BLUR_PX
                            ? RenderEffect.createBlurEffect(quantized, quantized, Shader.TileMode.DECAL)
                            : null);
                }
            }
        });

        if (!entering) {
            addListener(new TransitionListenerAdapter() {
                @Override
                public void onTransitionEnd(Transition transition) {
                    view.setAlpha(baseAlpha);
                    transition.removeListener(this);
                }
            });
        }

        animator.addListener(new AnimatorListenerAdapter() {
            private boolean mCancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                mCancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                view.setScaleX(baseScaleX);
                view.setScaleY(baseScaleY);
                view.setTranslationX(baseTx);
                view.setTranslationY(baseTy);
                if (entering || mCancelled) {
                    view.setAlpha(baseAlpha);
                } else {
                    view.setAlpha(0f);
                }
                if (hadCustomPivot) {
                    view.setPivotX(origPivotX);
                    view.setPivotY(origPivotY);
                } else {
                    view.resetPivot();
                }
                if (blurTarget != null) {
                    blurTarget.setRenderEffect(null);
                }
                if (blurDrawable != null && (entering || mCancelled)) {
                    blurDrawable.setAlpha(255);
                }
                view.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT);
            }
        });

        return animator;
    }

    private static float[] resolvePivot(float w, float h, @Nullable Rect epicenter) {
        if (epicenter == null) {
            return new float[] { w * 0.5f, 0f };
        }
        final float cx = Math.max(0f, Math.min(w, epicenter.centerX()));
        final float cy = Math.max(0f, Math.min(h, epicenter.centerY()));
        final float px = cx <= w * 0.35f ? 0f : (cx >= w * 0.65f ? w : cx);
        final float py = cy <= h * 0.35f ? 0f : (cy >= h * 0.65f ? h : cy);
        return new float[] { px, py };
    }

    @Nullable
    private static BackgroundBlurDrawable findBackgroundBlurDrawable(@Nullable Drawable bg) {
        if (bg instanceof BackgroundBlurDrawable) {
            return (BackgroundBlurDrawable) bg;
        }
        if (bg instanceof DrawableWrapper) {
            return findBackgroundBlurDrawable(((DrawableWrapper) bg).getDrawable());
        }
        if (bg instanceof LayerDrawable) {
            final LayerDrawable layers = (LayerDrawable) bg;
            for (int i = 0; i < layers.getNumberOfLayers(); i++) {
                final Drawable layer = layers.getDrawable(i);
                if (layer instanceof BackgroundBlurDrawable) {
                    return (BackgroundBlurDrawable) layer;
                }
            }
        }
        return null;
    }

    @Nullable
    private static View findBlurTarget(View view, boolean hasBackgroundBlur) {
        if (!hasBackgroundBlur) {
            return view;
        }
        // Keep the SurfaceFlinger glass backdrop and specular rim crisp while
        // dissolving only the foreground content layer (miuix GlassPopup behavior).
        if (view instanceof ViewGroup) {
            final ViewGroup group = (ViewGroup) view;
            if (group.getChildCount() == 1) {
                return group.getChildAt(0);
            }
        }
        return null;
    }
}
