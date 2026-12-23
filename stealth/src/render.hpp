#pragma once

#include <cstdint>
#include <string>

namespace stealth {

struct Color {
    float r, g, b, a;
    Color(float r_, float g_, float b_, float a_ = 1.0f) : r(r_), g(g_), b(b_), a(a_) {}
};

class Renderer {
public:
    bool init(void* nativeWindow, int width, int height);
    void resize(int width, int height);

    void frameBegin();
    void frameEnd();  // draws queued text, then swaps buffers

    void drawRect(float x, float y, float w, float h, const Color& color, float radius = 0.0f);
    void drawCircle(float cx, float cy, float r, const Color& color);

    // Queues wrapped text; drawn on frameEnd. Returns consumed height
    // (computed with the current atlas; may be approximate on the first frame).
    float drawText(float x, float y, const std::string& utf8, float sizePx,
                   const Color& color, float maxWidth);
    // Height used by a block of text; used for layout/scroll math.
    float measureText(const std::string& utf8, float sizePx, float maxWidth);
    float textLineHeight(float sizePx);

    void shutdown();
    int width() const { return width_; }
    int height() const { return height_; }

private:
    void flush(int mode);
    void pushQuad(float x0, float y0, float x1, float y1, const Color& c);
    void pushVertex(float x, float y, const Color& c);
    void pushGlyph(float x0, float y0, float x1, float y1,
                   float s0, float t0, float s1, float t1, const Color& c);
    struct Impl;
    Impl* impl_ = nullptr;
    int width_ = 0, height_ = 0;
};

}  // namespace stealth
