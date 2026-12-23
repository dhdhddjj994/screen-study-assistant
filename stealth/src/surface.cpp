#include "surface.hpp"

#include <android/log.h>
#include <android/native_window.h>
#include <dlfcn.h>
#include <sys/system_properties.h>

#include <cinttypes>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>

#define ST_LOG(fmt, ...) __android_log_print(ANDROID_LOG_INFO, "StealthDaemon", fmt, ##__VA_ARGS__)
#define ST_ERR(fmt, ...) __android_log_print(ANDROID_LOG_ERROR, "StealthDaemon", fmt, ##__VA_ARGS__)

namespace stealth {
namespace {

// Mimics android::sp<T> at the ABI level. A user-provided copy constructor
// makes the type non-trivial, which forces the arm64 calling convention to
// pass/return it through memory (sret) exactly like the real sp<T>.
template <typename T>
struct SP {
    union {
        T* ptr;
        char pad[16];
    };
    SP() : ptr(nullptr) {}
    SP(const SP& o) : ptr(o.ptr) {}
    SP& operator=(const SP& o) { ptr = o.ptr; return *this; }
    ~SP() {}
    T* get() const { return ptr; }
    explicit operator bool() const { return ptr != nullptr; }
};

// Unified shape across Android 10..17. createSurface returns sp<SurfaceControl>
// through sret, so the compiler supplies the hidden result pointer itself.
using SccCreateSurface = SP<void> (*)(void* thiz, void* name, uint32_t w, uint32_t h,
                                      int32_t format, uint32_t flags, void* parent,
                                      void* meta, uint32_t* transformHint);

// Layer ordering value used for the overlay. If Transaction::setLayer is not
// exported by a vendor libgui, an invisible 1x1 anchor surface is created and
// the overlay is ordered relative to it instead.
constexpr int32_t kTopLayerZ = INT32_MAX - 100;

struct Symbols {
    void* libgui = nullptr;
    void* libutils = nullptr;

    void (*String8C2)(void*, const char*) = nullptr;
    void (*String8D2)(void*) = nullptr;
    void (*RefBaseInc)(void*, const void*) = nullptr;
    void (*RefBaseDec)(void*, const void*) = nullptr;

    void (*SccC2)(void*) = nullptr;
    void (*SccD2)(void*) = nullptr;
    int32_t (*SccInitCheck)(void*) = nullptr;
    SccCreateSurface create = nullptr;

    void (*LayerMetaC2)(void*) = nullptr;

    void (*TrxC2)(void*) = nullptr;
    void (*TrxD2)(void*) = nullptr;
    void* (*TrxSetLayer)(void*, const void*, int32_t) = nullptr;
    void* (*TrxSetRelativeLayer)(void*, const void*, const void*, int32_t) = nullptr;
    void* (*TrxSetTrustedOverlay)(void*, const void*, bool) = nullptr;
    void* (*TrxSetPosition)(void*, const void*, float, float) = nullptr;
    void* (*TrxShow)(void*, const void*) = nullptr;
    int32_t (*TrxApply)(void*, bool, bool) = nullptr;
    SP<void> (*ScGetSurface)(void*) = nullptr;

    int sdk = 0;

    // Resolves a symbol and logs an error when it is missing; callers decide
    // whether a missing symbol is fatal.
#define RESOLVE(store, handle, symbol)                                       \
    do {                                                                     \
        *(void**)&(store) = dlsym((handle), (symbol));                       \
        if ((store) == nullptr) ST_ERR("surface: missing symbol " symbol);   \
    } while (0)

    bool load(int apiLevel) {
        sdk = apiLevel;
#ifdef __LP64__
        libgui = dlopen("/system/lib64/libgui.so", RTLD_LAZY | RTLD_LOCAL);
        libutils = dlopen("/system/lib64/libutils.so", RTLD_LAZY | RTLD_LOCAL);
#else
        libgui = dlopen("/system/lib/libgui.so", RTLD_LAZY | RTLD_LOCAL);
        libutils = dlopen("/system/lib/libutils.so", RTLD_LAZY | RTLD_LOCAL);
#endif
        if (!libgui || !libutils) {
            ST_ERR("surface: private libs unavailable: %s", dlerror());
            return false;
        }

        RESOLVE(String8C2, libutils, "_ZN7android7String8C2EPKc");
        RESOLVE(String8D2, libutils, "_ZN7android7String8D2Ev");
        RefBaseInc = (void (*)(void*, const void*))dlsym(libutils, "_ZNK7android7RefBase9incStrongEPKv");
        if (!RefBaseInc)
            RefBaseInc = (void (*)(void*, const void*))dlsym(libutils, "_ZN7android7RefBase9incStrongEPKv");
        if (!RefBaseInc) ST_ERR("surface: missing RefBase::incStrong");
        RefBaseDec = (void (*)(void*, const void*))dlsym(libutils, "_ZN7android7RefBase9decStrongEPKv");
        if (!RefBaseDec)
            RefBaseDec = (void (*)(void*, const void*))dlsym(libutils, "_ZNK7android7RefBase9decStrongEPKv");
        if (!RefBaseDec) ST_ERR("surface: missing RefBase::decStrong");

        RESOLVE(SccC2, libgui, "_ZN7android21SurfaceComposerClientC2Ev");
        RESOLVE(SccD2, libgui, "_ZN7android21SurfaceComposerClientD2Ev");
        SccInitCheck = (int32_t(*)(void*))dlsym(libgui, "_ZNK7android21SurfaceComposerClient9initCheckEv");
        if (!SccInitCheck)
            SccInitCheck = (int32_t(*)(void*))dlsym(libgui, "_ZN7android21SurfaceComposerClient9initCheckEv");
        if (!SccInitCheck) ST_ERR("surface: missing SurfaceComposerClient::initCheck");

        const char* createSymbol = nullptr;
        if (sdk <= 28) {
            ST_ERR("surface: Android 9 and below is not supported");
            return false;
        } else if (sdk == 29) {
            createSymbol = "_ZN7android21SurfaceComposerClient13createSurfaceERKNS_7String8EjjijPNS_14SurfaceControlENS_13LayerMetadataE";
        } else if (sdk == 30) {
            createSymbol = "_ZN7android21SurfaceComposerClient13createSurfaceERKNS_7String8EjjijPNS_14SurfaceControlENS_13LayerMetadataEPj";
        } else if (sdk == 31 || sdk == 32 || sdk == 33) {
            createSymbol = "_ZN7android21SurfaceComposerClient13createSurfaceERKNS_7String8EjjijRKNS_2spINS_7IBinderEEENS_13LayerMetadataEPj";
        } else {
            // Android 14-16 pass LayerMetadata by value; Android 17 (API 37)
            // changed it to a const reference, which alters the mangled name.
            // Prefer the SDK-matched symbol and fall back to the other one for
            // vendor builds that keep the older ABI.
            const char* kByValue =
                "_ZN7android21SurfaceComposerClient13createSurfaceERKNS_7String8EjjiiRKNS_2spINS_7IBinderEEENS_3gui13LayerMetadataEPj";
            const char* kByRef =
                "_ZN7android21SurfaceComposerClient13createSurfaceERKNS_7String8EjjiiRKNS_2spINS_7IBinderEEERKNS_3gui13LayerMetadataEPj";
            const char* primary = (sdk >= 37) ? kByRef : kByValue;
            const char* fallback = (sdk >= 37) ? kByValue : kByRef;
            create = (SccCreateSurface)dlsym(libgui, primary);
            if (!create) {
                create = (SccCreateSurface)dlsym(libgui, fallback);
                if (create) ST_LOG("surface: used fallback createSurface ABI for SDK %d", sdk);
            }
            if (!create) ST_ERR("surface: missing createSurface for SDK %d", sdk);
        }
        if (!create && createSymbol) create = (SccCreateSurface)dlsym(libgui, createSymbol);
        if (!create) {
            ST_ERR("surface: missing createSurface for SDK %d", sdk);
            return false;
        }
        if (sdk >= 29 && sdk <= 33) {
            RESOLVE(LayerMetaC2, libgui, "_ZN7android13LayerMetadataC2Ev");
        } else {
            RESOLVE(LayerMetaC2, libgui, "_ZN7android3gui13LayerMetadataC2Ev");
        }

        // Transaction pieces. The destructor became an inline defaulted member
        // on Android 17, so D2Ev is simply absent from some libgui builds; it
        // is safe to skip because the daemon creates one transaction for the
        // lifetime of the overlay.
        RESOLVE(TrxC2, libgui, "_ZN7android21SurfaceComposerClient11TransactionC2Ev");
        RESOLVE(TrxD2, libgui, "_ZN7android21SurfaceComposerClient11TransactionD2Ev");
        RESOLVE(TrxSetLayer, libgui, "_ZN7android21SurfaceComposerClient11Transaction8setLayerERKNS_2spINS_14SurfaceControlEEEi");
        RESOLVE(TrxSetRelativeLayer, libgui, "_ZN7android21SurfaceComposerClient11Transaction16setRelativeLayerERKNS_2spINS_14SurfaceControlEEES6_i");
        RESOLVE(TrxSetPosition, libgui, "_ZN7android21SurfaceComposerClient11Transaction11setPositionERKNS_2spINS_14SurfaceControlEEEff");
        RESOLVE(TrxShow, libgui, "_ZN7android21SurfaceComposerClient11Transaction4showERKNS_2spINS_14SurfaceControlEEE");
        TrxApply = (int32_t(*)(void*, bool, bool))dlsym(libgui, "_ZN7android21SurfaceComposerClient11Transaction5applyEbb");
        if (!TrxApply)
            TrxApply = (int32_t(*)(void*, bool, bool))dlsym(libgui, "_ZN7android21SurfaceComposerClient11Transaction5applyEb");
        if (!TrxApply) ST_ERR("surface: missing Transaction::apply");
        if (sdk >= 31) {
            TrxSetTrustedOverlay = (void* (*)(void*, const void*, bool))dlsym(
                libgui, "_ZN7android21SurfaceComposerClient11Transaction17setTrustedOverlayERKNS_2spINS_14SurfaceControlEEEb");
            if (!TrxSetTrustedOverlay) ST_ERR("surface: missing setTrustedOverlay (SDK %d)", sdk);
        }
        ScGetSurface = (SP<void> (*)(void*))dlsym(libgui, "_ZNK7android14SurfaceControl10getSurfaceEv");
        if (!ScGetSurface)
            ScGetSurface = (SP<void> (*)(void*))dlsym(libgui, "_ZN7android14SurfaceControl10getSurfaceEv");
        if (!ScGetSurface) ST_ERR("surface: missing SurfaceControl::getSurface");

        const bool ok = create && SccC2 && SccInitCheck && String8C2 && RefBaseInc &&
                        LayerMetaC2 &&
                        TrxC2 && TrxApply && ScGetSurface;
        if (!ok) {
            ST_ERR("surface: required symbols unavailable for SDK %d", sdk);
            return false;
        }
        if (!TrxSetLayer && !TrxSetRelativeLayer)
            ST_ERR("surface: no layer-ordering API available; the layer may render below other windows");
        if (!TrxD2) ST_LOG("surface: Transaction destructor unavailable; skipping cleanup");
        return true;
    }

#undef RESOLVE

    void close() {
        if (libgui) dlclose(libgui);
        if (libutils) dlclose(libutils);
        libgui = libutils = nullptr;
    }
};

struct Handle {
    Symbols sym;
    // Generous buffers: SurfaceComposerClient and Transaction objects grew
    // well past a few hundred bytes on newer releases.
    char client[1024];
    char name8[24];
    char anchorName8[24];
    char meta[256];
    SP<void> sc;
    SP<void> anchor;
    SP<void> surface;
    bool created = false;
};

Handle* g_handle = nullptr;

int systemSdk() {
    char buf[PROP_VALUE_MAX] = {0};
    if (__system_property_get("ro.build.version.sdk", buf) > 0) return atoi(buf);
    return 0;
}

}  // namespace

ANativeWindow* surface_create(int sdk, const char* layerName, uint32_t width, uint32_t height) {
    if (g_handle) {
        ST_ERR("surface: already created");
        return nullptr;
    }
    if (sdk <= 0) sdk = systemSdk();
    auto* h = new Handle();
    memset(h->client, 0, sizeof(h->client));
    memset(h->name8, 0, sizeof(h->name8));
    memset(h->anchorName8, 0, sizeof(h->anchorName8));
    memset(h->meta, 0, sizeof(h->meta));
    if (!h->sym.load(sdk)) {
        delete h;
        return nullptr;
    }
    h->sym.SccC2(h->client);
    // The binder connection is established in onFirstRef(), which only runs
    // when the strong reference count moves from zero to one. The constructor
    // alone leaves mStatus == NO_INIT, so raise the refcount like sp<T> does.
    h->sym.RefBaseInc(h->client, nullptr);
    const int32_t initStatus = h->sym.SccInitCheck(h->client);
    if (initStatus != 0) {
        ST_ERR("surface: SurfaceComposerClient init failed (status %d)", initStatus);
        if (h->sym.SccD2) h->sym.SccD2(h->client);
        h->sym.close();
        delete h;
        return nullptr;
    }
    h->sym.String8C2(h->name8, layerName);
    if (h->sym.LayerMetaC2) h->sym.LayerMetaC2(h->meta);
    uint32_t transformHint = 0;
    h->sc = h->sym.create(h->client, h->name8, width, height,
                          /*PIXEL_FORMAT_RGBA_8888*/ 1, /*flags*/ 0,
                          /*parent*/ nullptr, h->meta,
                          h->sym.sdk >= 30 ? &transformHint : nullptr);
    if (!h->sc) {
        ST_ERR("surface: createSurface failed");
        if (h->sym.String8D2) h->sym.String8D2(h->name8);
        if (h->sym.SccD2) h->sym.SccD2(h->client);
        h->sym.close();
        delete h;
        return nullptr;
    }
    h->surface = h->sym.ScGetSurface(h->sc.get());
    if (!h->surface) {
        ST_ERR("surface: getSurface failed");
        if (h->sym.RefBaseDec) h->sym.RefBaseDec(h->sc.get(), nullptr);
        if (h->sym.String8D2) h->sym.String8D2(h->name8);
        if (h->sym.SccD2) h->sym.SccD2(h->client);
        h->sym.close();
        delete h;
        return nullptr;
    }

    char trx[2048];
    memset(trx, 0, sizeof(trx));
    h->sym.TrxC2(trx);

    bool ordered = false;
    if (h->sym.TrxSetLayer) {
        h->sym.TrxSetLayer(trx, &h->sc, kTopLayerZ);
        ordered = true;
    } else if (h->sym.TrxSetRelativeLayer) {
        // Fallback for libgui builds that do not export setLayer: order the
        // overlay relative to a hidden 1x1 anchor surface at z=0, which lands
        // the overlay at the same effective Z as a direct setLayer call.
        h->sym.String8C2(h->anchorName8, "ss_anchor");
        h->anchor = h->sym.create(h->client, h->anchorName8, 1, 1,
                                  /*PIXEL_FORMAT_RGBA_8888*/ 1,
                                  /*ISurfaceComposerClient::eHidden*/ 0x4,
                                  /*parent*/ nullptr, h->meta,
                                  h->sym.sdk >= 30 ? &transformHint : nullptr);
        if (h->anchor) {
            h->sym.TrxSetRelativeLayer(trx, &h->sc, &h->anchor, kTopLayerZ);
            ordered = true;
            ST_LOG("surface: layer ordered via setRelativeLayer + hidden anchor");
        }
    }
    if (!ordered) {
        ST_ERR("surface: no layer-ordering call succeeded; the overlay may be invisible");
    }
    if (h->sym.TrxSetPosition) h->sym.TrxSetPosition(trx, &h->sc, 0.0f, 0.0f);
    if (h->sym.sdk >= 31 && h->sym.TrxSetTrustedOverlay) {
        h->sym.TrxSetTrustedOverlay(trx, &h->sc, true);
        ST_LOG("surface: trusted overlay enabled");
    } else if (h->sym.sdk < 31) {
        ST_ERR("surface: SDK %d has no trusted overlay; the layer will appear in screenshots", h->sym.sdk);
    } else {
        ST_ERR("surface: trusted overlay API unavailable on SDK %d", h->sym.sdk);
    }
    if (h->sym.TrxShow) h->sym.TrxShow(trx, &h->sc);
    h->sym.TrxApply(trx, true, false);
    if (h->sym.TrxD2) h->sym.TrxD2(trx);

    ANativeWindow* anw = reinterpret_cast<ANativeWindow*>(h->surface.get());
    if (anw) ANativeWindow_setBuffersGeometry(anw, width, height, WINDOW_FORMAT_RGBA_8888);
    h->created = true;
    g_handle = h;
    ST_LOG("surface: layer '%s' created %ux%u", layerName, width, height);
    return anw;
}

void surface_release(ANativeWindow*) {
    Handle* h = g_handle;
    g_handle = nullptr;
    if (!h) return;
    if (h->created && h->sym.RefBaseDec) {
        if (h->surface) h->sym.RefBaseDec(h->surface.get(), nullptr);
        if (h->anchor) h->sym.RefBaseDec(h->anchor.get(), nullptr);
        if (h->sc) h->sym.RefBaseDec(h->sc.get(), nullptr);
    }
    if (h->sym.String8D2) {
        h->sym.String8D2(h->name8);
        h->sym.String8D2(h->anchorName8);
    }
    if (h->sym.SccD2) h->sym.SccD2(h->client);
    h->sym.close();
    delete h;
}

}  // namespace stealth
