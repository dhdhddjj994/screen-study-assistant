#pragma once

#include <cstdint>

struct ANativeWindow;

namespace stealth {

// Creates a SurfaceComposerClient-backed layer that is never registered with
// WindowManager. On Android 12+ the layer is marked as a trusted overlay, so
// SurfaceFlinger excludes it from screenshot and screen-record pipelines.
// Returns an ANativeWindow for EGL, or nullptr on failure (reason is logged).
ANativeWindow* surface_create(int sdk, const char* layerName, uint32_t width, uint32_t height);

// Destroys the layer and releases every reference taken by surface_create.
void surface_release(ANativeWindow* window);

}  // namespace stealth
