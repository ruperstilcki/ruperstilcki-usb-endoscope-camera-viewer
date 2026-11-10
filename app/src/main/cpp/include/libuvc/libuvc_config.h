#ifndef LIBUVC_CONFIG_H
#define LIBUVC_CONFIG_H

/* Hand-written replacement for libuvc_config.h.in (we don't use libuvc's CMake). */
#define LIBUVC_VERSION_MAJOR 0
#define LIBUVC_VERSION_MINOR 0
#define LIBUVC_VERSION_PATCH 9
#define LIBUVC_VERSION_STR "0.0.9"
#define LIBUVC_VERSION_INT \
  ((LIBUVC_VERSION_MAJOR << 16) | (LIBUVC_VERSION_MINOR << 8) | (LIBUVC_VERSION_PATCH))

#define LIBUVC_VERSION_GTE(major, minor, patch) \
  (LIBUVC_VERSION_INT >= (((major) << 16) | ((minor) << 8) | (patch)))

/* LIBUVC_HAS_JPEG intentionally undefined: MJPEG is decoded with TurboJPEG. */

#endif
