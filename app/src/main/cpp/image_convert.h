#pragma once

#include <cstddef>
#include <cstdint>

namespace convert {

// Packed 4:2:2 formats -> RGBA8888 (dst pitch = width * 4).
void yuyvToRgba(const uint8_t *src, size_t srcStride, uint8_t *dst, int width, int height);
void uyvyToRgba(const uint8_t *src, size_t srcStride, uint8_t *dst, int width, int height);
// Semi-planar 4:2:0 (Y plane followed by interleaved UV) -> RGBA8888.
void nv12ToRgba(const uint8_t *src, uint8_t *dst, int width, int height);

// Centered digital zoom: scales the central (1/zoom) region of src up to the full size (bilinear).
void zoomRgba(const uint8_t *src, uint8_t *dst, int width, int height, float zoom);

// RGBA8888 -> planar I420 (Y, then U, then V). dst must hold width*height*3/2 bytes.
void rgbaToI420(const uint8_t *src, uint8_t *dst, int width, int height,
                bool mirrorH, bool mirrorV);

}  // namespace convert
