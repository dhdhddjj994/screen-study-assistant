#include "input.hpp"

#include <android/log.h>

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <pthread.h>
#include <string.h>
#include <sys/epoll.h>
#include <sys/ioctl.h>
#include <unistd.h>

#include <algorithm>
#include <cstdio>
#include <string>
#include <vector>

namespace stealth {

struct TouchReader::Impl {
    std::function<void(bool, float, float)> cb;
    std::vector<int> fds;
    int epollFd = -1;
    pthread_t thread = 0;
    volatile bool running = false;
    uint32_t screenW = 1, screenH = 1;
    float maxX = 1.0f, maxY = 1.0f;
    int slots[16][2] = {};
    int curSlot = 0;
    bool down = false;
};

namespace {

bool hasAbsBit(int fd, int bit) {
    unsigned long bits[6] = {};
    if (ioctl(fd, EVIOCGBIT(EV_ABS, sizeof(bits)), bits) < 0) return false;
    return (bits[bit / (int)(sizeof(unsigned long) * 8)] & (1UL << (bit % (sizeof(unsigned long) * 8)))) != 0;
}

float absMax(int fd, int code) {
    struct input_absinfo info;
    if (ioctl(fd, EVIOCGABS(code), &info) == 0 && info.maximum > 0) return (float)info.maximum;
    return 0.0f;
}

void* runThread(void* arg) {
    auto* d = (TouchReader::Impl*)arg;
    struct epoll_event events[8];
    while (d->running) {
        int n = epoll_wait(d->epollFd, events, 8, 200);
        for (int i = 0; i < n; ++i) {
            int fd = (int)(intptr_t)events[i].data.ptr;
            struct input_event evs[64];
            ssize_t got;
            while (d->running && (got = read(fd, evs, sizeof(evs))) > 0) {
                size_t count = (size_t)got / sizeof(struct input_event);
                for (size_t j = 0; j < count; ++j) {
                    const struct input_event& e = evs[j];
                    if (e.type == EV_ABS) {
                        switch (e.code) {
                            case ABS_MT_SLOT:
                                d->curSlot = e.value < 16 ? e.value : 0;
                                break;
                            case ABS_MT_POSITION_X:
                                if (d->curSlot < 16) {
                                    d->slots[d->curSlot][0] = e.value;
                                    if (d->curSlot == 0 && d->down) {
                                        float x = (float)e.value * d->screenW / d->maxX;
                                        float y = (float)d->slots[0][1] * d->screenH / d->maxY;
                                        d->cb(true, x, y);
                                    }
                                }
                                break;
                            case ABS_MT_POSITION_Y:
                                if (d->curSlot < 16) {
                                    d->slots[d->curSlot][1] = e.value;
                                    if (d->curSlot == 0 && d->down) {
                                        float x = (float)d->slots[0][0] * d->screenW / d->maxX;
                                        float y = (float)e.value * d->screenH / d->maxY;
                                        d->cb(true, x, y);
                                    }
                                }
                                break;
                            case ABS_MT_TRACKING_ID:
                                if (e.value >= 0) {
                                    d->down = true;
                                    float x = (float)d->slots[0][0] * d->screenW / d->maxX;
                                    float y = (float)d->slots[0][1] * d->screenH / d->maxY;
                                    d->cb(true, x, y);
                                } else if (d->down) {
                                    d->down = false;
                                    float x = (float)d->slots[0][0] * d->screenW / d->maxX;
                                    float y = (float)d->slots[0][1] * d->screenH / d->maxY;
                                    d->cb(false, x, y);
                                }
                                break;
                            case ABS_X:
                            case ABS_Y:
                                if (d->curSlot == 0) {
                                    if (e.code == ABS_X) d->slots[0][0] = e.value;
                                    else d->slots[0][1] = e.value;
                                }
                                break;
                            default:
                                break;
                        }
                    } else if (e.type == EV_KEY && e.code == BTN_TOUCH) {
                        float x = (float)d->slots[0][0] * d->screenW / d->maxX;
                        float y = (float)d->slots[0][1] * d->screenH / d->maxY;
                        if (e.value == 1 && !d->down) {
                            d->down = true;
                            d->cb(true, x, y);
                        } else if (e.value == 0 && d->down) {
                            d->down = false;
                            d->cb(false, x, y);
                        }
                    }
                }
            }
        }
    }
    return nullptr;
}

}  // namespace

bool TouchReader::start(const std::function<void(bool, float, float)>& cb,
                        uint32_t screenW, uint32_t screenH) {
    stop();
    impl_ = new Impl();
    impl_->cb = cb;
    impl_->screenW = std::max<uint32_t>(1, screenW);
    impl_->screenH = std::max<uint32_t>(1, screenH);

    DIR* dir = opendir("/dev/input");
    if (!dir) {
        __android_log_print(ANDROID_LOG_ERROR, "StealthDaemon", "input: opendir /dev/input failed: %s", strerror(errno));
        return false;
    }
    struct dirent* ent;
    while ((ent = readdir(dir)) != nullptr && impl_->fds.size() < 8) {
        if (strncmp(ent->d_name, "event", 5) != 0) continue;
        std::string path = std::string("/dev/input/") + ent->d_name;
        int fd = open(path.c_str(), O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (fd < 0) continue;
        if (!hasAbsBit(fd, ABS_MT_POSITION_X) && !hasAbsBit(fd, ABS_X)) {
            close(fd);
            continue;
        }
        float mx = absMax(fd, ABS_MT_POSITION_X);
        float my = absMax(fd, ABS_MT_POSITION_Y);
        if (mx <= 0) mx = absMax(fd, ABS_X);
        if (my <= 0) my = absMax(fd, ABS_Y);
        if (mx > 0 && my > 0) {
            impl_->maxX = mx;
            impl_->maxY = my;
        }
        impl_->fds.push_back(fd);
        __android_log_print(ANDROID_LOG_INFO, "StealthDaemon", "input: observing %s (max %.0fx%.0f)", path.c_str(), mx, my);
    }
    closedir(dir);
    if (impl_->fds.empty()) {
        __android_log_print(ANDROID_LOG_ERROR, "StealthDaemon", "input: no touch devices found");
        delete impl_;
        impl_ = nullptr;
        return false;
    }
    impl_->epollFd = epoll_create1(EPOLL_CLOEXEC);
    for (int fd : impl_->fds) {
        struct epoll_event ev;
        memset(&ev, 0, sizeof(ev));
        ev.events = EPOLLIN;
        ev.data.ptr = (void*)(intptr_t)fd;
        epoll_ctl(impl_->epollFd, EPOLL_CTL_ADD, fd, &ev);
    }
    impl_->running = true;
    pthread_create(&impl_->thread, nullptr, runThread, impl_);
    pthread_setname_np(impl_->thread, "ss_input");
    return true;
}

void TouchReader::stop() {
    if (!impl_) return;
    impl_->running = false;
    if (impl_->thread) {
        pthread_join(impl_->thread, nullptr);
        impl_->thread = 0;
    }
    if (impl_->epollFd >= 0) close(impl_->epollFd);
    for (int fd : impl_->fds) close(fd);
    delete impl_;
    impl_ = nullptr;
}

}  // namespace stealth
