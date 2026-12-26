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
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.transition.Transition;
import android.transition.TransitionListenerAdapter;
import android.transition.TransitionValues;
import android.transition.Visibility;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.LinearInterpolator;
import android.view.animation.PathInterpolator;

import com.android.internal.graphics.drawable.BackgroundBlurDrawable;

/**
 * Global popup reveal transition fusing miuix GlassPopup droplet-to-card
 * geometric morphing (compact squircle seed with luminous rim, live backdrop
 * blur & corner-radius morph, and decoupled content blur dissolve) with
 * Material 3 Expressive spring physics.
 *
 * @hide
 */
public class GlassPopupReveal extends Visibility {
    private static final long DEFAULT_ENTER_DURATION_MS = 380L;
    private static final long DEFAULT_EXIT_DURATION_MS = 250L;

    // Fused miuix Folme popup_transform (damping ~0.80) + Material 3 Expressive spring.
    private static final TimeInterpolator SPRING_MORPH_ENTER = createSpringInterpolator(0.80f, 11.8f);
    private static final TimeInterpolator MORPH_EXIT_EASE = new PathInterpolator(0.30f, 0f, 0.20f, 1f);
    private static final TimeInterpolator CONTAINER_FADE_IN_EASE = new PathInterpolator(0.05f, 0.75f, 0.15f, 1f);
    private static final TimeInterpolator CONTAINER_FADE_OUT_EASE = new PathInterpolator(0.40f, 0f, 1f, 1f);
    private static final TimeInterpolator CONTENT_FADE_IN_EASE = new PathInterpolator(0.05f, 0.70f, 0.10f, 1f);
    private static final TimeInterpolator CONTENT_FADE_OUT_EASE = new PathInterpolator(0.35f, 0f, 0.90f, 1f);
    private static final TimeInterpolator DROPLET_POP_EASE = new PathInterpolator(0.10f, 0.85f, 0.20f, 1f);

    // Enter choreography fractions: container blooms first as an empty luminous droplet,
    // then inner content materializes cleanly once the shell opens past the droplet phase.
    private static final float ENTER_CONTAINER_FADE_END = 0.16f;
    private static final float ENTER_DROPLET_POP_END = 0.22f;
    private static final float ENTER_CONTENT_START = 0.18f;
    private static final float ENTER_CONTENT_END = 0.64f;

    // Exit choreography fractions: content dissolves out first while the luminous shell
    // collapses back into the compact glass droplet, then the droplet vanishes cleanly.
    private static final float EXIT_CONTENT_END = 0.38f;
    private static final float EXIT_DROPLET_SHRINK_START = 0.62f;
    private static final float EXIT_CONTAINER_FADE_START = 0.66f;

    // Optical content blur dissolve (pixels).
    private static final float ENTER_CONTENT_BLUR_PX = 14f;
    private static final float EXIT_CONTENT_BLUR_PX = 12f;
    private static final float MIN_BLUR_PX = 0.75f;

    // Compact glass droplet seed dimensions (dp) and squircle roundness.
    private static final float MIN_DROPLET_DP = 44f;
    private static final float MAX_DROPLET_DP = 62f;
    private static final float DROPLET_CORNER_RATIO = 0.46f;
    private static final float DEFAULT_TARGET_CORNER_DP = 20f;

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
        final ViewOutlineProvider origOutlineProvider = view.getOutlineProvider();
        final boolean origClipToOutline = view.getClipToOutline();

        final float density = view.getResources().getDisplayMetrics().density;
        final boolean darkTheme = (view.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;

        final Drawable background = view.getBackground();
        final BackgroundBlurDrawable blurDrawable = findBackgroundBlurDrawable(background);
        final GradientDrawable surfaceDrawable = findSurfaceGradientDrawable(background);

        final Rect fullBounds = resolveFullBounds(view, background, blurDrawable, surfaceDrawable);
        final float fullW = Math.max(1f, fullBounds.width());
        final float fullH = Math.max(1f, fullBounds.height());

        final Rect origBlurBounds = blurDrawable != null ? new Rect(blurDrawable.getBounds()) : null;
        final Rect origSurfaceBounds = surfaceDrawable != null ? new Rect(surfaceDrawable.getBounds()) : null;
        final float origSurfaceRadius = surfaceDrawable != null ? surfaceDrawable.getCornerRadius() : 0f;
        final float[] origSurfaceRadii = surfaceDrawable != null && surfaceDrawable.getCornerRadii() != null
                ? surfaceDrawable.getCornerRadii().clone()
                : null;

        final float targetRadius = resolveTargetCornerRadius(
                origSurfaceRadius, origSurfaceRadii, fullW, fullH, density);
        if (surfaceDrawable != null) {
            surfaceDrawable.mutate();
        }

        final float[] anchorFractions = resolveAnchorFractions(fullBounds, getEpicenter());
        final float fx = anchorFractions[0];
        final float fy = anchorFractions[1];

        final float minDim = Math.min(fullW, fullH);
        final float idealDroplet = clamp(minDim * 0.36f, MIN_DROPLET_DP * density, MAX_DROPLET_DP * density);
        final float seedW = Math.min(fullW, idealDroplet * 1.04f);
        final float seedH = Math.min(fullH, idealDroplet);
        final float seedRadius = Math.min(seedW, seedH) * DROPLET_CORNER_RATIO;

        final float pivotX = fullBounds.left + fullW * fx;
        final float pivotY = fullBounds.top + fullH * fy;
        final float driftX = fx <= 0.30f ? -4f * density : (fx >= 0.70f ? 4f * density : 0f);
        final float driftY = fy <= 0.30f ? -6f * density : (fy >= 0.70f ? 6f * density : 0f);

        // Decouple inner content children so the luminous glass droplet shell morphs cleanly
        // before text/items appear (on enter) and after text/items dissolve (on exit).
        final ChildState[] children = captureChildren(view);
        final boolean hasSeparateContent = children.length > 0;

        final Rect morphRect = new Rect(fullBounds);
        final float[] morphRadius = { targetRadius };
        final ViewOutlineProvider morphOutlineProvider = new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setRoundRect(
                        morphRect.left,
                        morphRect.top,
                        Math.max(morphRect.left, morphRect.right),
                        Math.max(morphRect.top, morphRect.bottom),
                        morphRadius[0]);
            }
        };

        // Transient luminous specular rim synced to the morphing droplet silhouette.
        final GradientDrawable morphRimDrawable = new GradientDrawable();
        morphRimDrawable.setShape(GradientDrawable.RECTANGLE);
        morphRimDrawable.setColor(Color.TRANSPARENT);
        view.getOverlay().add(morphRimDrawable);

        view.setOutlineProvider(morphOutlineProvider);
        view.setClipToOutline(true);
        view.setPivotX(pivotX);
        view.setPivotY(pivotY);
        view.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_HIGH);

        final float[] lastBlurPx = { -1f };
        final int maxRimAlpha = darkTheme ? 148 : 228;

        final FrameApplier applyFrame = t -> {
            final float morphT;
            final float boundsT;
            final float widthT;
            final float heightT;
            final float containerAlpha;
            final float viewScale;
            final float contentAlpha;
            final float contentBlurPx;
            final float contentScale;

            if (entering) {
                morphT = SPRING_MORPH_ENTER.getInterpolation(t);
                boundsT = clamp(morphT, 0f, 1f);
                // Width leads slightly so the droplet blossoms organically into the card.
                widthT = clamp((float) Math.pow(boundsT, 0.88), 0f, 1f);
                heightT = boundsT;

                final float fadeT = clamp(t / ENTER_CONTAINER_FADE_END, 0f, 1f);
                containerAlpha = CONTAINER_FADE_IN_EASE.getInterpolation(fadeT);

                final float popT = clamp(t / ENTER_DROPLET_POP_END, 0f, 1f);
                final float popScale = 0.84f + 0.16f * DROPLET_POP_EASE.getInterpolation(popT);
                final float springBounce = 1f + Math.max(0f, morphT - 1f) * 0.45f;
                viewScale = popScale * springBounce;

                if (t <= ENTER_CONTENT_START) {
                    contentAlpha = 0f;
                    contentBlurPx = 0f;
                    contentScale = 0.93f;
                } else {
                    final float cT = clamp(
                            (t - ENTER_CONTENT_START) / (ENTER_CONTENT_END - ENTER_CONTENT_START),
                            0f, 1f);
                    contentAlpha = CONTENT_FADE_IN_EASE.getInterpolation(cT);
                    contentBlurPx = (1f - cT) * ENTER_CONTENT_BLUR_PX;
                    contentScale = 0.93f + 0.07f * contentAlpha;
                }
            } else {
                final float collapse = MORPH_EXIT_EASE.getInterpolation(t);
                morphT = 1f - collapse;
                boundsT = clamp(morphT, 0f, 1f);
                // Height tucks slightly faster so the card condenses into a round droplet.
                widthT = boundsT;
                heightT = clamp((float) Math.pow(boundsT, 1.12), 0f, 1f);

                if (t <= EXIT_CONTAINER_FADE_START) {
                    containerAlpha = 1f;
                } else {
                    final float fadeOutT = clamp(
                            (t - EXIT_CONTAINER_FADE_START) / (1f - EXIT_CONTAINER_FADE_START),
                            0f, 1f);
                    containerAlpha = 1f - CONTAINER_FADE_OUT_EASE.getInterpolation(fadeOutT);
                }

                if (t <= EXIT_DROPLET_SHRINK_START) {
                    viewScale = 1f;
                } else {
                    final float shrinkT = clamp(
                            (t - EXIT_DROPLET_SHRINK_START) / (1f - EXIT_DROPLET_SHRINK_START),
                            0f, 1f);
                    viewScale = 1f - 0.18f * CONTAINER_FADE_OUT_EASE.getInterpolation(shrinkT);
                }

                if (t >= EXIT_CONTENT_END) {
                    contentAlpha = 0f;
                    contentBlurPx = 0f;
                    contentScale = 0.94f;
                } else {
                    final float cT = clamp(t / EXIT_CONTENT_END, 0f, 1f);
                    contentAlpha = 1f - CONTENT_FADE_OUT_EASE.getInterpolation(cT);
                    contentBlurPx = cT * EXIT_CONTENT_BLUR_PX;
                    contentScale = 1f - 0.06f * cT;
                }
            }

            final float curW = Math.max(4f, seedW + (fullW - seedW) * widthT);
            final float curH = Math.max(4f, seedH + (fullH - seedH) * heightT);
            final float curL = fullBounds.left + (fullW - curW) * fx;
            final float curT = fullBounds.top + (fullH - curH) * fy;
            final int iL = Math.round(curL);
            final int iT = Math.round(curT);
            final int iR = Math.max(iL + 2, Math.round(curL + curW));
            final int iB = Math.max(iT + 2, Math.round(curT + curH));

            // Smoothstep corner morph keeps the silhouette liquid-rounded during the droplet
            // phase before crisp settlement into the Material popup corner radius.
            final float radiusT = boundsT * boundsT * (3f - 2f * boundsT);
            final float curRadius = Math.min(
                    seedRadius + (targetRadius - seedRadius) * radiusT,
                    Math.min(iR - iL, iB - iT) * 0.5f);

            morphRect.set(iL, iT, iR, iB);
            morphRadius[0] = curRadius;

            view.setScaleX(baseScaleX * viewScale);
            view.setScaleY(baseScaleY * viewScale);
            view.setTranslationX(baseTx + driftX * (1f - boundsT));
            view.setTranslationY(baseTy + driftY * (1f - boundsT));
            view.setAlpha(baseAlpha * containerAlpha);

            if (blurDrawable != null) {
                blurDrawable.setBounds(iL, iT, iR, iB);
                blurDrawable.setCornerRadius(curRadius);
                blurDrawable.setAlpha(Math.round(255f * containerAlpha));
                blurDrawable.invalidateSelf();
            }

            if (surfaceDrawable != null) {
                surfaceDrawable.setBounds(iL, iT, iR, iB);
                surfaceDrawable.setCornerRadius(curRadius);
            }

            // Luminous specular highlight around the morphing droplet contour; fades out
            // cleanly as the popup reaches its resting geometry.
            final float dropletWeight = 1f - boundsT;
            final float rimAlphaFactor = dropletWeight * containerAlpha;
            if (rimAlphaFactor > 0.01f) {
                final int strokePx = Math.max(1,
                        Math.round((0.6f + 0.85f * dropletWeight) * density));
                final int rimAlpha = Math.round(maxRimAlpha * rimAlphaFactor);
                morphRimDrawable.setBounds(iL, iT, iR, iB);
                morphRimDrawable.setCornerRadius(curRadius);
                morphRimDrawable.setStroke(strokePx, Color.argb(rimAlpha, 255, 255, 255));
                morphRimDrawable.setAlpha(255);
            } else {
                morphRimDrawable.setAlpha(0);
            }

            final float effectiveBlur = (hasSeparateContent && contentAlpha <= 0.01f)
                    ? 0f
                    : contentBlurPx;
            final float quantizedBlur = effectiveBlur >= MIN_BLUR_PX
                    ? Math.round(effectiveBlur * 2f) * 0.5f
                    : 0f;
            final boolean blurChanged = quantizedBlur != lastBlurPx[0];
            if (blurChanged) {
                lastBlurPx[0] = quantizedBlur;
            }
            final RenderEffect blurEffect = blurChanged
                    ? (quantizedBlur >= MIN_BLUR_PX
                            ? RenderEffect.createBlurEffect(
                                    quantizedBlur, quantizedBlur, Shader.TileMode.DECAL)
                            : null)
                    : null;

            if (hasSeparateContent) {
                for (ChildState child : children) {
                    final View childView = child.view;
                    childView.setAlpha(child.alpha * contentAlpha);
                    childView.setPivotX(childView.getWidth() * fx);
                    childView.setPivotY(childView.getHeight() * fy);
                    childView.setScaleX(child.scaleX * contentScale);
                    childView.setScaleY(child.scaleY * contentScale);
                    childView.setTranslationX(child.tx + driftX * 0.5f * (1f - contentAlpha));
                    childView.setTranslationY(child.ty + driftY * 0.5f * (1f - contentAlpha));
                    if (blurChanged && childView.isHardwareAccelerated()) {
                        childView.setRenderEffect(blurEffect);
                    }
                }
            } else if (blurChanged && view.isHardwareAccelerated()) {
                view.setRenderEffect(blurEffect);
            }

            view.invalidateOutline();
            view.invalidate();
        };

        // Apply initial frame immediately so the first drawn frame is already the droplet seed
        // with zero full-rect flash before the first animation tick.
        if (entering) {
            applyFrame.apply(0f);
        }

        final ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        final long configuredDuration = getDuration();
        animator.setDuration(configuredDuration >= 0L
                ? configuredDuration
                : (entering ? DEFAULT_ENTER_DURATION_MS : DEFAULT_EXIT_DURATION_MS));
        animator.setInterpolator(new LinearInterpolator());

        animator.addUpdateListener(a -> applyFrame.apply((float) a.getAnimatedValue()));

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
                view.getOverlay().remove(morphRimDrawable);
                view.setOutlineProvider(origOutlineProvider);
                view.setClipToOutline(origClipToOutline);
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

                if (blurDrawable != null) {
                    if (origBlurBounds != null && !origBlurBounds.isEmpty()) {
                        blurDrawable.setBounds(origBlurBounds);
                    } else {
                        blurDrawable.setBounds(fullBounds);
                    }
                    blurDrawable.setCornerRadius(targetRadius);
                    blurDrawable.setAlpha((entering || mCancelled) ? 255 : 0);
                    blurDrawable.invalidateSelf();
                }

                if (surfaceDrawable != null) {
                    if (origSurfaceBounds != null && !origSurfaceBounds.isEmpty()) {
                        surfaceDrawable.setBounds(origSurfaceBounds);
                    } else {
                        surfaceDrawable.setBounds(fullBounds);
                    }
                    if (origSurfaceRadii != null) {
                        surfaceDrawable.setCornerRadii(origSurfaceRadii);
                    } else {
                        surfaceDrawable.setCornerRadius(origSurfaceRadius);
                    }
                }

                if (hasSeparateContent) {
                    for (ChildState child : children) {
                        child.restore();
                    }
                } else {
                    view.setRenderEffect(null);
                }

                view.invalidateOutline();
                view.invalidate();
                view.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT);
            }
        });

        return animator;
    }

    @FunctionalInterface
    private interface FrameApplier {
        void apply(float t);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static Rect resolveFullBounds(View view, @Nullable Drawable background,
            @Nullable BackgroundBlurDrawable blurDrawable,
            @Nullable GradientDrawable surfaceDrawable) {
        if (blurDrawable != null && !blurDrawable.getBounds().isEmpty()) {
            return new Rect(blurDrawable.getBounds());
        }
        if (surfaceDrawable != null && !surfaceDrawable.getBounds().isEmpty()) {
            return new Rect(surfaceDrawable.getBounds());
        }
        final int w = Math.max(1, view.getWidth());
        final int h = Math.max(1, view.getHeight());
        final Rect bounds = new Rect(0, 0, w, h);
        if (background != null) {
            final Rect pad = new Rect();
            if (background.getPadding(pad)
                    && (pad.left > 0 || pad.top > 0 || pad.right > 0 || pad.bottom > 0)
                    && pad.left + pad.right < w - 8 && pad.top + pad.bottom < h - 8) {
                // Only inset when the background itself wraps an inset drawable; otherwise
                // keep full view bounds so solid backgrounds aren't clipped inward.
                if (background instanceof DrawableWrapper) {
                    bounds.set(pad.left, pad.top, w - pad.right, h - pad.bottom);
                }
            }
        }
        return bounds;
    }

    private static float resolveTargetCornerRadius(float origRadius, @Nullable float[] origRadii,
            float fullW, float fullH, float density) {
        float radius = origRadius;
        if (radius <= 0f && origRadii != null && origRadii.length > 0) {
            radius = origRadii[0];
        }
        if (radius <= 0f) {
            radius = DEFAULT_TARGET_CORNER_DP * density;
        }
        return Math.min(radius, Math.min(fullW, fullH) * 0.5f);
    }

    private static float[] resolveAnchorFractions(Rect fullBounds, @Nullable Rect epicenter) {
        if (epicenter == null) {
            return new float[] { 0.5f, 0f };
        }
        final float w = Math.max(1f, fullBounds.width());
        final float h = Math.max(1f, fullBounds.height());
        final float relX = clamp((epicenter.centerX() - fullBounds.left) / w, 0f, 1f);
        final float relY = clamp((epicenter.centerY() - fullBounds.top) / h, 0f, 1f);
        final float fx = relX <= 0.30f ? 0f : (relX >= 0.70f ? 1f : relX);
        final float fy = relY <= 0.30f ? 0f : (relY >= 0.70f ? 1f : relY);
        return new float[] { fx, fy };
    }

    private static ChildState[] captureChildren(View view) {
        if (!(view instanceof ViewGroup)) {
            return new ChildState[0];
        }
        final ViewGroup group = (ViewGroup) view;
        final int count = group.getChildCount();
        if (count == 0) {
            return new ChildState[0];
        }
        final ChildState[] states = new ChildState[count];
        for (int i = 0; i < count; i++) {
            states[i] = new ChildState(group.getChildAt(i));
        }
        return states;
    }

    private static final class ChildState {
        final View view;
        final float alpha;
        final float scaleX;
        final float scaleY;
        final float tx;
        final float ty;
        final boolean hadCustomPivot;
        final float pivotX;
        final float pivotY;

        ChildState(View view) {
            this.view = view;
            this.alpha = view.getAlpha() > 0f ? view.getAlpha() : 1f;
            this.scaleX = view.getScaleX();
            this.scaleY = view.getScaleY();
            this.tx = view.getTranslationX();
            this.ty = view.getTranslationY();
            this.hadCustomPivot = view.isPivotSet();
            this.pivotX = view.getPivotX();
            this.pivotY = view.getPivotY();
        }

        void restore() {
            view.setAlpha(alpha);
            view.setScaleX(scaleX);
            view.setScaleY(scaleY);
            view.setTranslationX(tx);
            view.setTranslationY(ty);
            if (hadCustomPivot) {
                view.setPivotX(pivotX);
                view.setPivotY(pivotY);
            } else {
                view.resetPivot();
            }
            view.setRenderEffect(null);
        }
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
                final BackgroundBlurDrawable found = findBackgroundBlurDrawable(layers.getDrawable(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    @Nullable
    private static GradientDrawable findSurfaceGradientDrawable(@Nullable Drawable bg) {
        if (bg instanceof GradientDrawable) {
            return (GradientDrawable) bg;
        }
        if (bg instanceof DrawableWrapper) {
            return findSurfaceGradientDrawable(((DrawableWrapper) bg).getDrawable());
        }
        if (bg instanceof LayerDrawable) {
            final LayerDrawable layers = (LayerDrawable) bg;
            for (int i = layers.getNumberOfLayers() - 1; i >= 0; i--) {
                final GradientDrawable found = findSurfaceGradientDrawable(layers.getDrawable(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
