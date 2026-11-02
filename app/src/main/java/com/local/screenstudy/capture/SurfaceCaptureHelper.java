package com.local.screenstudy.capture;

import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.Rect;
import android.os.Build;
import android.os.IBinder;
import java.lang.reflect.Method;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;

/** Fixed-purpose Android 10 app_process entry point. Not an exported Android component. */
public final class SurfaceCaptureHelper {
    // Invoked only by app_process as system UID on API29, never in the targetSdk35 app VM.
    @android.annotation.SuppressLint("BlockedPrivateApi")
    public static void main(String[] args) {
        Bitmap hardware = null;
        Bitmap pixels = null;
        Object buffer = null;
        try {
            if (Build.VERSION.SDK_INT != 29 || android.os.Process.myUid() != 1000)
                throw new IllegalStateException("Requires Android 10 and system UID");
            boolean stream = args.length == 4 && "--stream".equals(args[3]);
            if (args.length != 3 && !stream) throw new IllegalArgumentException("width height rotation [--stream]");
            int width = Integer.parseInt(args[0]), height = Integer.parseInt(args[1]);
            int rotation = Integer.parseInt(args[2]);
            if (width < 1 || height < 1 || (long) width * height > 24000000L || rotation < 0 || rotation > 3)
                throw new IllegalArgumentException("Invalid display geometry");
            Class<?> surface = Class.forName("android.view.SurfaceControl");
            IBinder display = (IBinder) surface.getDeclaredMethod("getInternalDisplayToken").invoke(null);
            Method capture = surface.getDeclaredMethod("screenshotToBufferWithSecureLayersUnsafe",
                    IBinder.class, Rect.class, int.class, int.class, boolean.class, int.class);
            int sfRotation = rotation == 1 ? 3 : rotation == 3 ? 1 : rotation;
            DataOutputStream output = new DataOutputStream(System.out);
            // A single fixed request byte; no shell commands, paths, or model text are accepted.
            // EOF closes the process when the app/session ends. Bound even a misbehaving caller.
            for (int frames = 0; frames < 800; frames++) {
            if (stream && System.in.read() != 1) break;
            Object result = capture.invoke(null, display, new Rect(), width, height, false, sfRotation);
            if (result == null) throw new IllegalStateException("SurfaceFlinger returned no buffer");
            buffer = result.getClass().getMethod("getGraphicBuffer").invoke(result);
            ColorSpace color = (ColorSpace) result.getClass().getMethod("getColorSpace").invoke(result);
            Method wrap = Bitmap.class.getDeclaredMethod("wrapHardwareBuffer", buffer.getClass(), ColorSpace.class);
            hardware = (Bitmap) wrap.invoke(null, buffer, color);
            pixels = hardware.copy(Bitmap.Config.ARGB_8888, false);
            ByteArrayOutputStream frame = stream ? new ByteArrayOutputStream() : null;
            if (!pixels.compress(Bitmap.CompressFormat.PNG, 100, stream ? frame : System.out))
                throw new IllegalStateException("PNG encode failed");
            if (stream) {
                output.writeInt(frame.size());
                frame.writeTo(output);
            }
            System.out.flush();
            pixels.recycle(); pixels = null;
            hardware.recycle(); hardware = null;
            buffer.getClass().getMethod("destroy").invoke(buffer); buffer = null;
            if (!stream) break;
            }
        } catch (Throwable error) {
            error.printStackTrace(System.err);
            System.exit(1);
        } finally {
            if (pixels != null) pixels.recycle();
            if (hardware != null) hardware.recycle();
            if (buffer != null) try { buffer.getClass().getMethod("destroy").invoke(buffer); } catch (Exception ignored) {}
        }
        System.exit(0);
    }
}
