#include "base64.hpp"
#include "input.hpp"
#include "net.hpp"
#include "render.hpp"
#include "surface.hpp"

#include <android/log.h>
#include <signal.h>
#include <sys/prctl.h>
#include <sys/system_properties.h>

#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <mutex>
#include <string>
#include <thread>
#include <unistd.h>
#include <vector>

namespace stealth {
namespace {

int systemSdk() {
    char buf[PROP_VALUE_MAX] = {0};
    if (__system_property_get("ro.build.version.sdk", buf) > 0) return atoi(buf);
    return 0;
}

bool parseWmSize(uint32_t& w, uint32_t& h) {
    FILE* p = popen("wm size 2>/dev/null", "r");
    if (!p) return false;
    char buf[128];
    bool ok = false;
    while (fgets(buf, sizeof(buf), p)) {
        uint32_t a = 0, b = 0;
        if (sscanf(buf, "%*[^0-9]%ux%u", &a, &b) == 2 && a > 0 && b > 0) {
            w = a;
            h = b;
            ok = true;
        }
    }
    pclose(p);
    return ok;
}

struct TouchEvent {
    bool down;
    float x, y;
};

struct State {
    std::mutex lock;
    std::deque<std::string> lines;
    std::deque<TouchEvent> touches;
    bool quit = false;
};

bool isBusyPhase(const std::string& phase) {
    return phase == "CAPTURING" || phase == "PREPARING" || phase == "REQUESTING";
}

}  // namespace
}  // namespace stealth

int main(int argc, char** argv) {
    using namespace stealth;
    prctl(PR_SET_NAME, "surface_renderer", 0, 0, 0);
    signal(SIGPIPE, SIG_IGN);

    int port = 42077;
    std::string token = "screenstudy";
    std::string layerName = "ss_render";
    uint32_t screenW = 0, screenH = 0;
    float density = 3.0f;
    for (int i = 1; i + 1 < argc; i += 2) {
        std::string key = argv[i], val = argv[i + 1];
        if (key == "--port") port = atoi(val.c_str());
        else if (key == "--token") token = val;
        else if (key == "--layer") layerName = val;
        else if (key == "--w") screenW = (uint32_t)atoi(val.c_str());
        else if (key == "--h") screenH = (uint32_t)atoi(val.c_str());
        else if (key == "--density") density = (float)atof(val.c_str());
    }
    if (screenW == 0 || screenH == 0) {
        if (!parseWmSize(screenW, screenH)) {
            screenW = 1080;
            screenH = 2400;
        }
    }
    const int sdk = systemSdk();
    FILE* pidFile = fopen((std::string(argv[0]) + ".pid").c_str(), "w");
    if (pidFile) {
        fprintf(pidFile, "%d", (int)getpid());
        fclose(pidFile);
    }
    __android_log_print(ANDROID_LOG_INFO, "StealthDaemon",
                        "starting: %ux%u density %.1f sdk %d port %d", screenW, screenH, density, sdk, port);

    State shared;
    TouchReader touch;
    LineServer net;
    Renderer renderer;
    ANativeWindow* anw = surface_create(sdk, layerName.c_str(), screenW, screenH);
    if (!anw) {
        __android_log_print(ANDROID_LOG_ERROR, "StealthDaemon", "surface_create failed");
        return 1;
    }
    if (!renderer.init(anw, (int)screenW, (int)screenH)) {
        surface_release(anw);
        return 1;
    }
    float dp = density / 160.0f;

    bool authed = false;
    net.start(port, [&](const std::string& line) {
        std::lock_guard<std::mutex> lock(shared.lock);
        shared.lines.push_back(line);
    });
    touch.start([&](bool down, float x, float y) {
        std::lock_guard<std::mutex> lock(shared.lock);
        shared.touches.push_back({down, x, y});
    }, screenW, screenH);

    // UI state
    bool panelOpen = false;
    bool appHidden = false;
    bool busy = false;
    float orbX = (float)screenW - 34.0f * dp;
    float orbY = (float)screenH * 0.45f;
    const float orbR = 26.0f * dp;
    std::vector<std::string> answers;
    std::string status = "无痕模式已就绪";
    std::string copyMsg;

    bool dragOrb = false;
    float dragOffX = 0.0f, dragOffY = 0.0f;
    float downX = 0.0f, downY = 0.0f;
    int pressedButton = -1;  // 0 截屏 1 发送 2 复制 3 收起
    bool pressedClose = false;
    int frame = 0;

    auto send = [&](const std::string& line) { net.send(line); };

    auto onLine = [&](const std::string& line) {
        if (line.rfind("AUTH ", 0) == 0) {
            authed = (line.substr(5) == token);
            if (authed) send("READY");
            else __android_log_print(ANDROID_LOG_ERROR, "StealthDaemon", "auth failed");
            return;
        }
        if (!authed) return;
        if (line.rfind("SIZE ", 0) == 0) {
            uint32_t w = 0, h = 0;
            float d = 0.0f;
            if (sscanf(line.c_str(), "SIZE %u %u %f", &w, &h, &d) == 3 && w > 0 && h > 0 && d > 0) {
                screenW = w;
                screenH = h;
                density = d;
                dp = d / 160.0f;
                renderer.resize((int)w, (int)h);
                orbX = std::min(orbX, (float)w - orbR);
                orbY = std::min(orbY, (float)h - orbR);
            }
        } else if (line.rfind("PHASE ", 0) == 0) {
            busy = isBusyPhase(line.substr(6));
        } else if (line.rfind("MSG ", 0) == 0) {
            status = b64decode(line.substr(4));
        } else if (line.rfind("ANSWER ", 0) == 0) {
            answers.push_back(b64decode(line.substr(7)));
            panelOpen = true;
        } else if (line.rfind("COPY ", 0) == 0) {
            copyMsg = b64decode(line.substr(5));
        } else if (line == "CLEAR") {
            answers.clear();
            copyMsg.clear();
        } else if (line == "SHOW") {
            appHidden = false;
        } else if (line == "HIDE") {
            appHidden = true;
            panelOpen = false;
        } else if (line == "QUIT") {
            // onLine runs under shared.lock; do not lock again.
            shared.quit = true;
        }
    };

    const Color accent(1.0f, 0.71f, 0.42f);
    const Color ink(0.16f, 0.09f, 0.05f);
    const Color panelBg(0.17f, 0.16f, 0.14f, 0.97f);
    const Color btnBg(0.22f, 0.21f, 0.19f);
    const Color text(0.945f, 0.929f, 0.902f);
    const Color muted(0.72f, 0.69f, 0.65f);

    auto panelLayout = [&](float& px, float& py, float& pw, float& ph, float& btnH, float& btnW) {
        pw = std::min((float)screenW - 12.0f * dp, 460.0f * dp);
        ph = std::min((float)screenH - 16.0f * dp, (float)screenH * 0.62f);
        px = ((float)screenW - pw) / 2.0f;
        py = std::max(8.0f * dp, std::min(orbY - ph - 10.0f * dp, (float)screenH - ph - 8.0f * dp));
        btnH = 38.0f * dp;
        float pad = 10.0f * dp;
        btnW = (pw - pad * 2.0f - 3.0f * 6.0f * dp) / 4.0f;
    };

    auto drawFrame = [&]() {
        renderer.frameBegin();
        if (appHidden) {
            renderer.frameEnd();
            return;
        }
        // Orb
        renderer.drawCircle(orbX, orbY, orbR + 2.0f * dp, Color(0, 0, 0, 0.25f));
        renderer.drawCircle(orbX, orbY, orbR, accent);
        renderer.drawText(orbX - 10.0f * dp, orbY - 7.0f * dp, "扫", 12.0f * dp, ink, 40.0f * dp);

        if (!panelOpen) {
            renderer.frameEnd();
            return;
        }
        float px, py, pw, ph, btnH, btnW;
        panelLayout(px, py, pw, ph, btnH, btnW);
        renderer.drawRect(px, py, pw, ph, panelBg, 14.0f * dp);
        const float pad = 10.0f * dp;
        renderer.drawText(px + pad, py + 7.0f * dp, "屏幕助手 · 无痕", 11.0f * dp, muted, pw - 2 * pad);
        // Close X at top-right of panel
        float cx = px + pw - 17.0f * dp, cy = py + 17.0f * dp;
        renderer.drawCircle(cx, cy, 11.0f * dp, pressedClose ? accent : btnBg);
        renderer.drawText(cx - 3.0f * dp, cy - 6.0f * dp, "×", 11.0f * dp, text, 20.0f * dp);

        // Buttons
        const char* labels[4] = {"截屏", "发送", "复制", "收起"};
        float by = py + ph - btnH - pad;
        for (int i = 0; i < 4; ++i) {
            float bx = px + pad + (float)i * (btnW + 6.0f * dp);
            renderer.drawRect(bx, by, btnW, btnH, (pressedButton == i) ? accent : (i == 1 ? Color(0.45f, 0.32f, 0.2f) : btnBg), 8.0f * dp);
            renderer.drawText(bx + (btnW - 26.0f * dp) / 2.0f, by + btnH / 2.0f - 6.0f * dp, labels[i], 12.0f * dp,
                              (pressedButton == i) ? ink : text, btnW - 4.0f * dp);
        }

        // Status + chat area
        float chatY = py + 30.0f * dp;
        float chatH = by - pad - chatY;
        float lineH = renderer.textLineHeight(13.0f * dp);
        if (busy) {
            float dotR = 2.2f * dp;
            float dx = px + pad;
            for (int i = 0; i < 3; ++i) {
                if ((frame / 10 + i) % 3 != 0)
                    renderer.drawCircle(dx + dotR + (float)i * 8.0f * dp, chatY + 6.0f * dp, dotR, accent);
            }
            renderer.drawText(px + pad + 26.0f * dp, chatY, status.empty() ? "思考中…" : status, 12.0f * dp, muted, pw - 3 * pad);
        } else if (!status.empty() || !copyMsg.empty()) {
            std::string s = status;
            if (!copyMsg.empty()) s += " · " + copyMsg;
            renderer.drawText(px + pad, chatY, s, 12.0f * dp, muted, pw - 3 * pad);
            chatY += lineH + 2.0f * dp;
            chatH -= lineH + 2.0f * dp;
        }
        // Answers (auto-scroll to bottom)
        float totalH = 0.0f;
        for (const auto& a : answers) totalH += renderer.measureText(a, 13.0f * dp, pw - 2 * pad) + 6.0f * dp;
        float offset = std::max(0.0f, totalH - chatH);
        float y = chatY - offset;
        for (const auto& a : answers) {
            float h = renderer.drawText(px + pad, y, a, 13.0f * dp, text, pw - 2 * pad);
            y += h + 6.0f * dp;
        }
        renderer.frameEnd();
    };

    auto handleTouch = [&](const TouchEvent& e) {
        if (e.down) {
            if (dragOrb) {
                orbX = std::max(orbR, std::min(e.x - dragOffX, (float)screenW - orbR));
                orbY = std::max(orbR, std::min(e.y - dragOffY, (float)screenH - orbR));
                return;
            }
            downX = e.x;
            downY = e.y;
            pressedButton = -1;
            pressedClose = false;
            if (!panelOpen) {
                float dx = e.x - orbX, dy = e.y - orbY;
                if (sqrtf(dx * dx + dy * dy) <= orbR + 10.0f * dp) {
                    dragOrb = true;
                    dragOffX = e.x - orbX;
                    dragOffY = e.y - orbY;
                }
            } else {
                float px, py, pw, ph, btnH, btnW;
                panelLayout(px, py, pw, ph, btnH, btnW);
                const float pad = 10.0f * dp;
                float cx = px + pw - 17.0f * dp, cy = py + 17.0f * dp;
                float dxc = e.x - cx, dyc = e.y - cy;
                if (dxc * dxc + dyc * dyc <= (13.0f * dp) * (13.0f * dp)) {
                    pressedClose = true;
                } else {
                    float by = py + ph - btnH - pad;
                    for (int i = 0; i < 4; ++i) {
                        float bx = px + pad + (float)i * (btnW + 6.0f * dp);
                        if (e.x >= bx && e.x <= bx + btnW && e.y >= by && e.y <= by + btnH) {
                            pressedButton = i;
                            break;
                        }
                    }
                }
            }
        } else if (dragOrb) {
            dragOrb = false;
            if (fabsf(e.x - downX) < 6.0f * dp && fabsf(e.y - downY) < 6.0f * dp && !panelOpen) {
                panelOpen = true;
                send("ORB_TAP");
            }
        } else if (pressedButton >= 0) {
            const char* names[4] = {"capture", "send", "copy", "close"};
            send(std::string("BTN ") + names[pressedButton]);
            if (pressedButton == 3) {
                panelOpen = false;
                send("PANEL_CLOSED");
            }
            pressedButton = -1;
        } else if (pressedClose) {
            panelOpen = false;
            send("PANEL_CLOSED");
            pressedClose = false;
        }
        if (!e.down && !dragOrb) {
            pressedButton = -1;
            pressedClose = false;
        }
    };

    auto lastFrame = std::chrono::steady_clock::now();
    while (true) {
        {
            std::lock_guard<std::mutex> lock(shared.lock);
            while (!shared.lines.empty()) {
                std::string line = shared.lines.front();
                shared.lines.pop_front();
                onLine(line);
            }
            while (!shared.touches.empty()) {
                TouchEvent e = shared.touches.front();
                shared.touches.pop_front();
                handleTouch(e);
            }
            if (shared.quit) break;
        }
        drawFrame();
        frame++;
        auto now = std::chrono::steady_clock::now();
        auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(now - lastFrame).count();
        if (elapsed < 33) std::this_thread::sleep_for(std::chrono::milliseconds(33 - elapsed));
        lastFrame = std::chrono::steady_clock::now();
    }

    net.stop();
    touch.stop();
    renderer.shutdown();
    surface_release(anw);
    remove((std::string(argv[0]) + ".pid").c_str());
    __android_log_print(ANDROID_LOG_INFO, "StealthDaemon", "exiting");
    return 0;
}
