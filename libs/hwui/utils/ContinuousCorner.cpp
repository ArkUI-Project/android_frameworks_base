/*
 * SPDX-License-Identifier: Apache-2.0
 */
#include "ContinuousCorner.h"

#include <SkM44.h>
#include <SkPathBuilder.h>
#include <SkRuntimeEffect.h>
#include <android-base/properties.h>
#include <log/log.h>

#include <algorithm>
#include <array>
#include <cmath>

namespace android::uirenderer {

namespace {

// How far the curve reaches along an edge, in radii.
constexpr float kReach = 1.528665f;
// Below this size the difference to an arc is a fraction of a pixel.
constexpr float kMinRadius = 20.f;

// Three cubics per corner, as distances from the corner in radii: along the edge the curve comes
// from, and along the edge it goes to.
using Corner = std::array<SkPoint, 10>;
constexpr Corner kContinuous = {{{1.528665f, 0.f},
                                 {1.08849296f, 0.f},
                                 {.86840694f, 0.f},
                                 {.63149379f, .07491139f},
                                 {.37282383f, .16905956f},
                                 {.16905956f, .37282383f},
                                 {.07491139f, .63149379f},
                                 {0.f, .86840694f},
                                 {0.f, 1.08849296f},
                                 {0.f, 1.528665f}}};

// The same three pieces of a plain arc, to blend with where there is little room.
const Corner& arc() {
    static const Corner corner = [] {
        const float a = std::atan2(1.f - .63149379f, 1.f - .07491139f);
        const float cuts[] = {0.f, a, float(M_PI_2) - a, float(M_PI_2)};
        Corner c;
        c[0] = {1.f, 0.f};
        for (int i = 0; i < 3; i++) {
            const float t0 = cuts[i], t1 = cuts[i + 1], k = 4.f / 3.f * std::tan((t1 - t0) / 4.f);
            const SkPoint p0 = {1 - std::sin(t0), 1 - std::cos(t0)};
            const SkPoint p1 = {1 - std::sin(t1), 1 - std::cos(t1)};
            c[i * 3 + 1] = {p0.fX - k * std::cos(t0), p0.fY + k * std::sin(t0)};
            c[i * 3 + 2] = {p1.fX + k * std::cos(t1), p1.fY - k * std::sin(t1)};
            c[i * 3 + 3] = p1;
        }
        return c;
    }();
    return corner;
}

// 0: only an arc fits, 1: the whole curve fits.
float smoothness(const SkRect& rect, float radius) {
    const float room = std::min(rect.width(), rect.height()) / 2 / radius;
    return std::clamp((room - 1) / (kReach - 1), 0.f, 1.f);
}

}  // namespace

bool ContinuousCorner::applies(const SkRect& rect, float rx, float ry) {
    static const bool enabled =
            base::GetBoolProperty("debug.arkui.continuous_corners", false);
    return enabled && rx == ry && rx >= kMinRadius && rect.isSorted() &&
           smoothness(rect, rx) > .02f;
}

SkPath ContinuousCorner::makePath(const SkRect& rect, float radius) {
    const float k = smoothness(rect, radius);
    Corner c;
    for (size_t i = 0; i < c.size(); i++) {
        c[i] = (arc()[i] + (kContinuous[i] - arc()[i]) * k) * radius;
    }
    const float l = rect.fLeft, t = rect.fTop, r = rect.fRight, b = rect.fBottom;
    // Clockwise. Every corner is entered along one edge (fX) and left along the next one (fY).
    const auto topRight = [&](int i) { return SkPoint{r - c[i].fX, t + c[i].fY}; };
    const auto bottomRight = [&](int i) { return SkPoint{r - c[i].fY, b - c[i].fX}; };
    const auto bottomLeft = [&](int i) { return SkPoint{l + c[i].fX, b - c[i].fY}; };
    const auto topLeft = [&](int i) { return SkPoint{l + c[i].fY, t + c[i].fX}; };

    SkPathBuilder path;
    const auto add = [&](const auto& corner) {
        path.lineTo(corner(0));
        for (int i = 1; i < 10; i += 3) path.cubicTo(corner(i), corner(i + 1), corner(i + 2));
    };
    path.moveTo(topLeft(9));
    add(topRight);
    add(bottomRight);
    add(bottomLeft);
    add(topLeft);
    path.close();
    return path.detach();
}

sk_sp<SkShader> ContinuousCorner::makeClip(const SkRect& rect, float radius, float scale) {
    // The closed form stays within 0.4 % of the radius of the cubics above.
    static const sk_sp<SkRuntimeEffect> effect = [] {
        auto [result, error] = SkRuntimeEffect::MakeForShader(SkString(R"(
            uniform float2 center;
            uniform float2 halfSize;
            uniform float reach;
            uniform float exponent;
            uniform float scale;
            half4 main(float2 xy) {
                float2 u = 1.0 - (halfSize - abs(xy - center)) / reach;
                if (u.x <= 0.0 || u.y <= 0.0) return half4(1.0);
                float f = pow(pow(u.x, exponent) + pow(u.y, exponent), 1.0 / exponent);
                float slope = length(pow(u / f, float2(exponent - 1.0)));
                return half4(clamp((1.0 - f) * reach / slope * scale + 0.5, 0.0, 1.0));
            }
        )"));
        LOG_ALWAYS_FATAL_IF(!result, "continuous corner: %s", error.c_str());
        return result;
    }();
    const float k = smoothness(rect, radius);
    SkRuntimeShaderBuilder builder(effect);
    builder.uniform("center") = SkV2{rect.centerX(), rect.centerY()};
    builder.uniform("halfSize") = SkV2{rect.width() / 2, rect.height() / 2};
    builder.uniform("reach") = radius * (1 + .22f * k);
    builder.uniform("exponent") = 2 + .56f * k;
    builder.uniform("scale") = scale;
    return builder.makeShader();
}

}  // namespace android::uirenderer
