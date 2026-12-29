/*
 * SPDX-License-Identifier: Apache-2.0
 */
#pragma once

#include <SkPath.h>
#include <SkRect.h>
#include <SkRefCnt.h>
#include <SkShader.h>

namespace android::uirenderer {

/**
 * Round rects whose corners start to bend early and gently, as on iOS, instead of jumping from a
 * straight edge into an arc. Shapes without room for that, such as pills and circles, keep their
 * arcs. SurfaceFlinger draws windows with the same curve (renderengine, ContinuousCornerEffect).
 *
 * Switch: debug.arkui.continuous_corners, read once per process.
 */
class ContinuousCorner {
public:
    /** Whether the corners of this round rect get the continuous curve. */
    static bool applies(const SkRect& rect, float rx, float ry);

    static SkPath makePath(const SkRect& rect, float radius);

    /** Coverage for SkCanvas::clipShader(). scale: device pixels per local unit. */
    static sk_sp<SkShader> makeClip(const SkRect& rect, float radius, float scale);
};

}  // namespace android::uirenderer
