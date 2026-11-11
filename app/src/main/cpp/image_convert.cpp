#include "image_convert.h"

namespace convert {
namespace {

inline uint8_t clamp8(int v) {
    return static_cast<uint8_t>(v < 0 ? 0 : (v > 255 ? 255 : v));
}

// BT.601 limited range, fixed point (x1024).
inline void yuvToRgba(int y, int u, int v, uint8_t *out) {
    const int c = (y - 16) * 1192;
    const int d = u - 128;
    const int e = v - 128;
    out[0] = clamp8((c + 1634 * e + 512) >> 10);
    out[1] = clamp8((c - 401 * d - 832 * e + 512) >> 10);
    out[2] = clamp8((c + 2066 * d + 512) >> 10);
    out[3] = 255;
}

void packed422ToRgba(const uint8_t *src, size_t srcStride, uint8_t *dst,
                     int width, int height, int y0, int y1, int uo, int vo) {
    for (int row = 0; row < height; ++row) {
        const uint8_t *s = src + row * srcStride;
        uint8_t *d = dst + static_cast<size_t>(row) * width * 4;
        for (int x = 0; x + 1 < width; x += 2, s += 4, d += 8) {
            yuvToRgba(s[y0], s[uo], s[vo], d);
            yuvToRgba(s[y1], s[uo], s[vo], d + 4);
        }
    }
}

}  // namespace

void yuyvToRgba(const uint8_t *src, size_t srcStride, uint8_t *dst, int width, int height) {
    packed422ToRgba(src, srcStride, dst, width, height, 0, 2, 1, 3);
}

void uyvyToRgba(const uint8_t *src, size_t srcStride, uint8_t *dst, int width, int height) {
    packed422ToRgba(src, srcStride, dst, width, height, 1, 3, 0, 2);
}

void nv12ToRgba(const uint8_t *src, uint8_t *dst, int width, int height) {
    const uint8_t *uv = src + static_cast<size_t>(width) * height;
    for (int row = 0; row < height; ++row) {
        const uint8_t *yRow = src + static_cast<size_t>(row) * width;
        const uint8_t *uvRow = uv + static_cast<size_t>(row / 2) * width;
        uint8_t *d = dst + static_cast<size_t>(row) * width * 4;
        for (int x = 0; x < width; ++x, d += 4) {
            const int ux = x & ~1;
            yuvToRgba(yRow[x], uvRow[ux], uvRow[ux + 1], d);
        }
    }
}

void zoomRgba(const uint8_t *src, uint8_t *dst, int width, int height, float zoom, float cx, float cy) {
    const float cw = width / zoom, ch = height / zoom;
    float x0 = cx * width - cw / 2.f, y0 = cy * height - ch / 2.f;
    if (x0 < 0) x0 = 0;
    if (y0 < 0) y0 = 0;
    if (x0 > width - cw) x0 = width - cw;
    if (y0 > height - ch) y0 = height - ch;
    const float sx = cw / width, sy = ch / height;
    for (int y = 0; y < height; ++y) {
        float fy = y0 + (y + 0.5f) * sy - 0.5f;
        if (fy < 0) fy = 0;
        int iy = static_cast<int>(fy);
        if (iy > height - 2) iy = height - 2;
        const int wy = static_cast<int>((fy - iy) * 256);
        const uint8_t *r0 = src + static_cast<size_t>(iy) * width * 4;
        const uint8_t *r1 = r0 + static_cast<size_t>(width) * 4;
        uint8_t *d = dst + static_cast<size_t>(y) * width * 4;
        for (int x = 0; x < width; ++x, d += 4) {
            float fx = x0 + (x + 0.5f) * sx - 0.5f;
            if (fx < 0) fx = 0;
            int ix = static_cast<int>(fx);
            if (ix > width - 2) ix = width - 2;
            const int wx = static_cast<int>((fx - ix) * 256);
            const uint8_t *a = r0 + ix * 4, *b = a + 4, *c = r1 + ix * 4, *e = c + 4;
            for (int k = 0; k < 3; ++k) {
                const int top = a[k] * (256 - wx) + b[k] * wx;
                const int bot = c[k] * (256 - wx) + e[k] * wx;
                d[k] = static_cast<uint8_t>((top * (256 - wy) + bot * wy) >> 16);
            }
            d[3] = 255;
        }
    }
}

void rgbaToI420(const uint8_t *src, uint8_t *dst, int width, int height,
                bool mirrorH, bool mirrorV) {
    uint8_t *yPlane = dst;
    uint8_t *uPlane = dst + static_cast<size_t>(width) * height;
    uint8_t *vPlane = uPlane + static_cast<size_t>(width / 2) * (height / 2);

    auto px = [&](int x, int y) -> const uint8_t * {
        const int sx = mirrorH ? width - 1 - x : x;
        const int sy = mirrorV ? height - 1 - y : y;
        return src + (static_cast<size_t>(sy) * width + sx) * 4;
    };

    for (int y = 0; y < height; ++y) {
        uint8_t *yRow = yPlane + static_cast<size_t>(y) * width;
        for (int x = 0; x < width; ++x) {
            const uint8_t *p = px(x, y);
            yRow[x] = static_cast<uint8_t>(((66 * p[0] + 129 * p[1] + 25 * p[2] + 128) >> 8) + 16);
        }
    }
    for (int y = 0; y + 1 < height; y += 2) {
        uint8_t *uRow = uPlane + static_cast<size_t>(y / 2) * (width / 2);
        uint8_t *vRow = vPlane + static_cast<size_t>(y / 2) * (width / 2);
        for (int x = 0; x + 1 < width; x += 2) {
            int r = 0, g = 0, b = 0;
            for (int dy = 0; dy < 2; ++dy) {
                for (int dx = 0; dx < 2; ++dx) {
                    const uint8_t *p = px(x + dx, y + dy);
                    r += p[0];
                    g += p[1];
                    b += p[2];
                }
            }
            r >>= 2;
            g >>= 2;
            b >>= 2;
            uRow[x / 2] = clamp8(((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128);
            vRow[x / 2] = clamp8(((112 * r - 94 * g - 18 * b + 128) >> 8) + 128);
        }
    }
}

}  // namespace convert
