#include "render.hpp"

#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <android/log.h>

#define STB_TRUETYPE_IMPLEMENTATION
#include "stb_truetype.h"

#include <cstdio>
#include <cmath>
#include <cstddef>
#include <cstring>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace stealth {
namespace {

struct Vertex {
    float x, y, u, v, r, g, b, a;
};

const char* kVs = R"(#version 300 es
in vec2 aPos; in vec2 aUV; in vec4 aColor;
out vec2 vUV; out vec4 vColor;
uniform float uW; uniform float uH;
void main() {
    float cx = aPos.x / uW * 2.0 - 1.0;
    float cy = 1.0 - aPos.y / uH * 2.0;
    gl_Position = vec4(cx, cy, 0.0, 1.0);
    vUV = aUV; vColor = aColor;
})";

const char* kFs = R"(#version 300 es
precision mediump float;
in vec2 vUV; in vec4 vColor;
out vec4 fragColor;
uniform sampler2D uTex;
uniform int uTextured;
void main() {
    if (uTextured == 1) {
        fragColor = vec4(vColor.rgb, vColor.a * texture(uTex, vUV).r);
    } else {
        fragColor = vColor;
    }
})";

struct PendingText {
    float x, y, size, maxW;
    Color color;
    std::string text;
};

}  // namespace

struct Renderer::Impl {
    EGLDisplay dpy = EGL_NO_DISPLAY;
    EGLSurface surf = EGL_NO_SURFACE;
    EGLContext ctx = EGL_NO_CONTEXT;
    GLuint program = 0, vao = 0, vbo = 0, atlasTex = 0;
    GLint uW = -1, uH = -1, uTextured = -1, uTex = -1;
    std::vector<Vertex> verts;
    int mode = -1;

    // Font state
    std::vector<unsigned char> fontData;
    stbtt_fontinfo info;
    bool fontOk = false;
    std::vector<unsigned char> atlas;
    int atlasW = 1024, atlasH = 1024;
    stbtt_pack_context pack;
    bool packOpen = false;
    std::vector<stbtt_packedchar> chars;
    std::unordered_map<uint32_t, uint32_t> cpToSlot;
    std::unordered_set<uint32_t> packedSet;
    float packPx = 0.0f;
    float ascent = 0.0f, descent = 0.0f, lineGap = 0.0f;

    std::vector<PendingText> pending;
    float dp = 3.0f;

    bool loadFont() {
        const char* candidates[] = {
            "/system/fonts/NotoSansCJK-Regular.ttc",
            "/system/fonts/NotoSansSC-Regular.otf",
            "/system/fonts/DroidSansFallback.ttf",
            "/system/fonts/Roboto-Regular.ttf",
        };
        for (const char* path : candidates) {
            FILE* f = fopen(path, "rb");
            if (!f) continue;
            fseek(f, 0, SEEK_END);
            long size = ftell(f);
            fseek(f, 0, SEEK_SET);
            if (size <= 0 || size > 64 * 1024 * 1024) {
                fclose(f);
                continue;
            }
            fontData.resize((size_t)size);
            if (fread(fontData.data(), 1, (size_t)size, f) == (size_t)size &&
                stbtt_InitFont(&info, fontData.data(), stbtt_GetFontOffsetForIndex(fontData.data(), 0))) {
                fclose(f);
                fontOk = true;
                int a = 0, d = 0, g = 0;
                stbtt_GetFontVMetrics(&info, &a, &d, &g);
                ascent = (float)a;
                descent = (float)d;
                lineGap = (float)g;
                __android_log_print(ANDROID_LOG_INFO, "StealthDaemon", "render: font loaded from %s", path);
                return true;
            }
            fclose(f);
        }
        __android_log_print(ANDROID_LOG_ERROR, "StealthDaemon", "render: no usable system font");
        return false;
    }

    void resetAtlas() {
        packOpen = false;
        chars.clear();
        cpToSlot.clear();
        packedSet.clear();
        if (atlas.empty()) atlas.resize((size_t)atlasW * atlasH);
        memset(atlas.data(), 0, atlas.size());
        if (stbtt_PackBegin(&pack, atlas.data(), atlasW, atlasH, 0, 1, nullptr)) packOpen = true;
    }

    uint32_t glyphSlot(uint32_t cp) {
        if (!fontOk) return UINT32_MAX;
        auto it = cpToSlot.find(cp);
        if (it != cpToSlot.end()) return it->second;
        if (!packOpen) resetAtlas();
        if (packPx <= 0.0f) packPx = 20.0f * dp;
        stbtt_packedchar pc;
        if (!stbtt_PackFontRange(&pack, fontData.data(), 0, packPx, (int)cp, 1, &pc)) {
            // Atlas full: grow once and restart.
            if (atlasW < 2048) {
                atlasW = atlasH = 2048;
                resetAtlas();
                if (stbtt_PackFontRange(&pack, fontData.data(), 0, packPx, (int)cp, 1, &pc)) {
                    chars.push_back(pc);
                    uint32_t slot = (uint32_t)chars.size() - 1;
                    cpToSlot[cp] = slot;
                    return slot;
                }
            }
            return UINT32_MAX;
        }
        chars.push_back(pc);
        uint32_t slot = (uint32_t)chars.size() - 1;
        cpToSlot[cp] = slot;
        return slot;
    }

    void rebuildIfNeeded() {
        std::unordered_set<uint32_t> want;
        for (const auto& p : pending) {
            for (size_t i = 0; i < p.text.size();) {
                uint32_t cp = decodeUtf8(p.text, i);
                if (cp == 0 || cp == '\n' || cp == '\r' || cp == ' ') continue;
                want.insert(cp);
            }
        }
        if (want == packedSet && packOpen) return;
        resetAtlas();
        for (uint32_t cp : want) glyphSlot(cp);
        packedSet = want;
        if (atlasTex) {
            glBindTexture(GL_TEXTURE_2D, atlasTex);
            glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, atlasW, atlasH, 0, GL_RED, GL_UNSIGNED_BYTE, atlas.data());
        }
    }

    static uint32_t decodeUtf8(const std::string& s, size_t& i) {
        if (i >= s.size()) return 0;
        unsigned char c = (unsigned char)s[i++];
        if (c < 0x80) return c;
        int extra;
        uint32_t cp;
        if ((c & 0xE0) == 0xC0) { extra = 1; cp = c & 0x1F; }
        else if ((c & 0xF0) == 0xE0) { extra = 2; cp = c & 0x0F; }
        else if ((c & 0xF8) == 0xF0) { extra = 3; cp = c & 0x07; }
        else return 0xFFFD;
        if (i + extra > s.size()) return 0xFFFD;
        for (int k = 0; k < extra; ++k) {
            unsigned char cc = (unsigned char)s[i++];
            if ((cc & 0xC0) != 0x80) return 0xFFFD;
            cp = (cp << 6) | (cc & 0x3F);
        }
        return cp;
    }
};

bool Renderer::init(void* nativeWindow, int width, int height) {
    width_ = width;
    height_ = height;
    impl_ = new Impl();
    Impl& g = *impl_;
    g.dp = 3.0f;

    g.dpy = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    EGLint major = 0, minor = 0;
    if (g.dpy == EGL_NO_DISPLAY || !eglInitialize(g.dpy, &major, &minor)) {
        __android_log_print(ANDROID_LOG_ERROR, "StealthDaemon", "render: eglInitialize failed");
        return false;
    }
    const EGLint cfgAttrs[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
        EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
        EGL_NONE};
    EGLConfig cfg;
    EGLint num = 0;
    if (!eglChooseConfig(g.dpy, cfgAttrs, &cfg, 1, &num) || num < 1) {
        __android_log_print(ANDROID_LOG_ERROR, "StealthDaemon", "render: no RGBA8888 EGL config");
        return false;
    }
    const EGLint ctxAttrs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    g.ctx = eglCreateContext(g.dpy, cfg, EGL_NO_CONTEXT, ctxAttrs);
    g.surf = eglCreateWindowSurface(g.dpy, cfg, (EGLNativeWindowType)nativeWindow, nullptr);
    if (g.ctx == EGL_NO_CONTEXT || g.surf == EGL_NO_SURFACE ||
        !eglMakeCurrent(g.dpy, g.surf, g.surf, g.ctx)) {
        __android_log_print(ANDROID_LOG_ERROR, "StealthDaemon", "render: EGL context/surface failed");
        return false;
    }

    auto compile = [](GLenum type, const char* src) {
        GLuint sh = glCreateShader(type);
        glShaderSource(sh, 1, &src, nullptr);
        glCompileShader(sh);
        GLint ok = 0;
        glGetShaderiv(sh, GL_COMPILE_STATUS, &ok);
        if (!ok) {
            char log[512] = {};
            glGetShaderInfoLog(sh, sizeof(log), nullptr, log);
            __android_log_print(ANDROID_LOG_ERROR, "StealthDaemon", "render: shader compile failed: %s", log);
        }
        return sh;
    };
    GLuint vs = compile(GL_VERTEX_SHADER, kVs);
    GLuint fs = compile(GL_FRAGMENT_SHADER, kFs);
    g.program = glCreateProgram();
    glBindAttribLocation(g.program, 0, "aPos");
    glBindAttribLocation(g.program, 1, "aUV");
    glBindAttribLocation(g.program, 2, "aColor");
    glAttachShader(g.program, vs);
    glAttachShader(g.program, fs);
    glLinkProgram(g.program);
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLint linked = 0;
    glGetProgramiv(g.program, GL_LINK_STATUS, &linked);
    if (!linked) {
        __android_log_print(ANDROID_LOG_ERROR, "StealthDaemon", "render: program link failed");
        return false;
    }
    g.uW = glGetUniformLocation(g.program, "uW");
    g.uH = glGetUniformLocation(g.program, "uH");
    g.uTex = glGetUniformLocation(g.program, "uTex");
    g.uTextured = glGetUniformLocation(g.program, "uTextured");

    glGenVertexArrays(1, &g.vao);
    glGenBuffers(1, &g.vbo);
    glGenTextures(1, &g.atlasTex);
    glBindTexture(GL_TEXTURE_2D, g.atlasTex);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    glDisable(GL_DEPTH_TEST);
    glDisable(GL_CULL_FACE);

    g.loadFont();
    g.resetAtlas();
    g.packPx = 20.0f * g.dp;
    return true;
}

void Renderer::resize(int width, int height) {
    width_ = width;
    height_ = height;
}

void Renderer::frameBegin() {
    Impl& g = *impl_;
    glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
    glClear(GL_COLOR_BUFFER_BIT);
    g.mode = -1;
    g.verts.clear();
}

void Renderer::frameEnd() {
    Impl& g = *impl_;
    g.rebuildIfNeeded();
    if (!g.pending.empty()) {
        if (g.mode != 1) flush(1);
        glBindTexture(GL_TEXTURE_2D, g.atlasTex);
        for (const auto& p : g.pending) {
            float xpos = p.x, ypos = p.y;
            if (g.fontOk) {
                float scale = stbtt_ScaleForPixelHeight(&g.info, p.size);
                ypos = p.y + g.ascent * scale;
            }
            for (size_t i = 0; i < p.text.size();) {
                uint32_t cp = Impl::decodeUtf8(p.text, i);
                if (cp == 0) continue;
                if (cp == '\n') {
                    xpos = p.x;
                    ypos += textLineHeight(p.size);
                    continue;
                }
                if (cp == '\r') continue;
                if (cp == ' ') {
                    xpos += 0.32f * p.size;
                    continue;
                }
                uint32_t slot = g.glyphSlot(cp);
                if (slot == UINT32_MAX) {
                    xpos += 0.55f * p.size;
                    continue;
                }
                const stbtt_packedchar& pc = g.chars[slot];
                float advance = pc.xadvance * (p.size / g.packPx);
                if (p.maxW > 0.0f && xpos + advance > p.x + p.maxW) {
                    xpos = p.x;
                    ypos += textLineHeight(p.size);
                }
                stbtt_aligned_quad q;
                float probeX = xpos / (p.size / g.packPx);
                float probeY = ypos / (p.size / g.packPx);
                stbtt_GetPackedQuad(&pc, g.atlasW, g.atlasH, 0, &probeX, &probeY, &q, 0);
                float f = p.size / g.packPx;
                float x0 = xpos + (q.x0 - xpos / f) * f;
                float x1 = xpos + (q.x1 - xpos / f) * f;
                float y0 = ypos + (q.y0 - ypos / f) * f;
                float y1 = ypos + (q.y1 - ypos / f) * f;
                pushGlyph(x0, y0, x1, y1, q.s0, q.t0, q.s1, q.t1, p.color);
                xpos += advance;
            }
        }
        flush(1);
        g.pending.clear();
    }
    eglSwapBuffers(g.dpy, g.surf);
}

void Renderer::drawRect(float x, float y, float w, float h, const Color& c, float radius) {
    Impl& g = *impl_;
    if (g.mode != 0) flush(0);
    if (radius <= 0.0f) {
        pushQuad(x, y, x + w, y + h, c);
        return;
    }
    float r = radius;
    pushQuad(x + r, y, x + w - r, y + h, c);
    pushQuad(x, y + r, x + r, y + h - r, c);
    pushQuad(x + w - r, y + r, x + w, y + h - r, c);
    drawCircle(x + r, y + r, r, c);
    drawCircle(x + w - r, y + r, r, c);
    drawCircle(x + r, y + h - r, r, c);
    drawCircle(x + w - r, y + h - r, r, c);
}

void Renderer::drawCircle(float cx, float cy, float r, const Color& c) {
    Impl& g = *impl_;
    if (g.mode != 0) flush(0);
    const int kSeg = 24;
    for (int i = 0; i < kSeg; ++i) {
        float a0 = (float)i / kSeg * 6.2831853f;
        float a1 = (float)(i + 1) / kSeg * 6.2831853f;
        pushVertex(cx, cy, c);
        pushVertex(cx + cosf(a0) * r, cy + sinf(a0) * r, c);
        pushVertex(cx + cosf(a1) * r, cy + sinf(a1) * r, c);
    }
}

float Renderer::drawText(float x, float y, const std::string& utf8, float sizePx,
                         const Color& color, float maxWidth) {
    impl_->pending.push_back({x, y, sizePx, maxWidth, color, utf8});
    return measureText(utf8, sizePx, maxWidth);
}

float Renderer::measureText(const std::string& utf8, float sizePx, float maxWidth) {
    Impl& g = *impl_;
    float lineH = textLineHeight(sizePx);
    if (!g.fontOk) return lineH;
    float x = 0.0f;
    int lines = 1;
    for (size_t i = 0; i < utf8.size();) {
        uint32_t cp = Impl::decodeUtf8(utf8, i);
        if (cp == 0) continue;
        if (cp == '\n') {
            lines++;
            x = 0.0f;
            continue;
        }
        if (cp == '\r') continue;
        float advance;
        auto it = g.cpToSlot.find(cp);
        if (cp == ' ') advance = 0.32f * sizePx;
        else if (it != g.cpToSlot.end())
            advance = g.chars[it->second].xadvance * (sizePx / g.packPx);
        else advance = 0.55f * sizePx;
        if (maxWidth > 0.0f && x + advance > maxWidth) {
            lines++;
            x = advance;
        } else {
            x += advance;
        }
    }
    return lines * lineH;
}

float Renderer::textLineHeight(float sizePx) {
    Impl& g = *impl_;
    if (!g.fontOk) return sizePx * 1.35f;
    return (g.ascent - g.descent + g.lineGap) * stbtt_ScaleForPixelHeight(&g.info, sizePx);
}

void Renderer::shutdown() {
    if (!impl_) return;
    Impl& g = *impl_;
    if (g.program) glDeleteProgram(g.program);
    if (g.vbo) glDeleteBuffers(1, &g.vbo);
    if (g.vao) glDeleteVertexArrays(1, &g.vao);
    if (g.atlasTex) glDeleteTextures(1, &g.atlasTex);
    if (g.dpy != EGL_NO_DISPLAY) {
        eglMakeCurrent(g.dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (g.surf != EGL_NO_SURFACE) eglDestroySurface(g.dpy, g.surf);
        if (g.ctx != EGL_NO_CONTEXT) eglDestroyContext(g.dpy, g.ctx);
        eglTerminate(g.dpy);
    }
    delete impl_;
    impl_ = nullptr;
}

// Private helpers implemented as free functions at file scope because they are
// referenced from frameEnd above before their definition here.
void Renderer::flush(int mode) {
    Impl& g = *impl_;
    if (g.verts.empty()) {
        g.mode = mode;
        return;
    }
    glUseProgram(g.program);
    glUniform1f(g.uW, (float)width_);
    glUniform1f(g.uH, (float)height_);
    glUniform1i(g.uTextured, mode == 1 ? 1 : 0);
    glUniform1i(g.uTex, 0);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, g.atlasTex);
    glBindVertexArray(g.vao);
    glBindBuffer(GL_ARRAY_BUFFER, g.vbo);
    glBufferData(GL_ARRAY_BUFFER, (GLsizeiptr)(g.verts.size() * sizeof(Vertex)),
                 g.verts.data(), GL_DYNAMIC_DRAW);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, sizeof(Vertex), (void*)0);
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, sizeof(Vertex), (void*)offsetof(Vertex, u));
    glEnableVertexAttribArray(2);
    glVertexAttribPointer(2, 4, GL_FLOAT, GL_FALSE, sizeof(Vertex), (void*)offsetof(Vertex, r));
    glDrawArrays(GL_TRIANGLES, 0, (GLsizei)g.verts.size());
    glBindVertexArray(0);
    g.verts.clear();
    g.mode = mode;
}

void Renderer::pushQuad(float x0, float y0, float x1, float y1, const Color& c) {
    Impl& g = *impl_;
    pushVertex(x0, y0, c);
    pushVertex(x1, y0, c);
    pushVertex(x1, y1, c);
    pushVertex(x0, y0, c);
    pushVertex(x1, y1, c);
    pushVertex(x0, y1, c);
}

void Renderer::pushVertex(float x, float y, const Color& c) {
    Impl& g = *impl_;
    g.verts.push_back({x, y, 0.0f, 0.0f, c.r, c.g, c.b, c.a});
}

void Renderer::pushGlyph(float x0, float y0, float x1, float y1,
                         float s0, float t0, float s1, float t1, const Color& c) {
    Impl& g = *impl_;
    auto v = [&](float x, float y, float u, float t) {
        g.verts.push_back({x, y, u, t, c.r, c.g, c.b, c.a});
    };
    v(x0, y0, s0, t0);
    v(x1, y0, s1, t0);
    v(x1, y1, s1, t1);
    v(x0, y0, s0, t0);
    v(x1, y1, s1, t1);
    v(x0, y1, s0, t1);
}

}  // namespace stealth
