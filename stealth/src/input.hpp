#pragma once

#include <cstdint>
#include <functional>

namespace stealth {

// Non-exclusive /dev/input observer. It never grabs the device, so touches
// keep reaching the app underneath; we only listen in.
class TouchReader {
public:
    // screenW/H map raw device coordinates to display pixels.
    bool start(const std::function<void(bool down, float x, float y)>& cb,
               uint32_t screenW, uint32_t screenH);
    void stop();

private:
    struct Impl;
    Impl* impl_ = nullptr;
};

}  // namespace stealth
