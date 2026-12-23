#pragma once

#include <functional>
#include <string>

namespace stealth {

// Tiny localhost line server. The app is the only expected client.
class LineServer {
public:
    struct Impl;
    bool start(int port, const std::function<void(const std::string&)>& onLine);
    void send(const std::string& line);
    void stop();

private:
    Impl* impl_ = nullptr;
};

}  // namespace stealth
