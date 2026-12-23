#include "net.hpp"

#include <android/log.h>

#include <arpa/inet.h>
#include <errno.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <pthread.h>
#include <signal.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

#include <cstdio>
#include <mutex>

namespace stealth {

struct LineServer::Impl {
    std::function<void(const std::string&)> onLine;
    int listenFd = -1;
    int clientFd = -1;
    pthread_t thread = 0;
    volatile bool running = false;
    std::mutex sendMutex;
    std::string buffer;
};

namespace {

void* runServer(void* arg) {
    auto* d = (LineServer::Impl*)arg;
    while (d->running) {
        int fd = accept(d->listenFd, nullptr, nullptr);
        if (fd < 0) {
            if (d->running) usleep(100000);
            continue;
        }
        int one = 1;
        setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
        struct timeval tv = {1, 0};
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
        d->clientFd = fd;
        d->buffer.clear();
        char buf[2048];
        while (d->running) {
            ssize_t got = recv(fd, buf, sizeof(buf), 0);
            if (got <= 0) break;
            d->buffer.append(buf, (size_t)got);
            size_t pos;
            while ((pos = d->buffer.find('\n')) != std::string::npos) {
                std::string line = d->buffer.substr(0, pos);
                d->buffer.erase(0, pos + 1);
                if (!line.empty() && line.back() == '\r') line.pop_back();
                if (!line.empty()) d->onLine(line);
            }
            if (d->buffer.size() > 1 << 20) d->buffer.clear();
        }
        close(fd);
        if (d->clientFd == fd) d->clientFd = -1;
        __android_log_print(ANDROID_LOG_INFO, "StealthDaemon", "net: client disconnected");
    }
    return nullptr;
}

}  // namespace

bool LineServer::start(int port, const std::function<void(const std::string&)>& onLine) {
    stop();
    impl_ = new Impl();
    impl_->onLine = onLine;
    impl_->listenFd = socket(AF_INET, SOCK_STREAM, 0);
    if (impl_->listenFd < 0) {
        delete impl_;
        impl_ = nullptr;
        return false;
    }
    int one = 1;
    setsockopt(impl_->listenFd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    addr.sin_port = htons((uint16_t)port);
    if (bind(impl_->listenFd, (struct sockaddr*)&addr, sizeof(addr)) != 0 ||
        listen(impl_->listenFd, 1) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, "StealthDaemon", "net: bind/listen on %d failed: %s", port, strerror(errno));
        close(impl_->listenFd);
        delete impl_;
        impl_ = nullptr;
        return false;
    }
    impl_->running = true;
    pthread_create(&impl_->thread, nullptr, runServer, impl_);
    pthread_setname_np(impl_->thread, "ss_socket");
    __android_log_print(ANDROID_LOG_INFO, "StealthDaemon", "net: listening on 127.0.0.1:%d", port);
    return true;
}

void LineServer::send(const std::string& line) {
    if (!impl_) return;
    std::lock_guard<std::mutex> lock(impl_->sendMutex);
    int fd = impl_->clientFd;
    if (fd < 0) return;
    std::string data = line + "\n";
    ::send(fd, data.data(), data.size(), MSG_NOSIGNAL);
}

void LineServer::stop() {
    if (!impl_) return;
    impl_->running = false;
    if (impl_->listenFd >= 0) {
        shutdown(impl_->listenFd, SHUT_RDWR);
        close(impl_->listenFd);
    }
    if (impl_->clientFd >= 0) {
        shutdown(impl_->clientFd, SHUT_RDWR);
        close(impl_->clientFd);
    }
    if (impl_->thread) {
        pthread_join(impl_->thread, nullptr);
        impl_->thread = 0;
    }
    delete impl_;
    impl_ = nullptr;
}

}  // namespace stealth
