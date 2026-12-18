// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.screenrecord;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLUtils;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import static android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES;
import static android.opengl.GLES20.*;

/** One decoder texture and one premultiplied frame bitmap, composited on the encoder surface. */
final class RecordingFrameSurface implements AutoCloseable {
    private static final String VERTEX =
            "attribute vec2 position; varying vec2 uv;"
            + "void main() { gl_Position=vec4(position,0.,1.);"
            + " uv=vec2(position.x,-position.y)*.5+.5; }";
    private static final String FRAGMENT =
            "#extension GL_OES_EGL_image_external : require\n"
            + "precision highp float; varying vec2 uv;"
            + "uniform samplerExternalOES video; uniform sampler2D bezel;"
            + "uniform mat4 transform; uniform vec4 screen;"
            + "void main() {"
            + " vec4 frame=texture2D(bezel,uv);"
            + " vec2 p=clamp((uv-screen.xy)/screen.zw,0.,1.);"
            + " vec2 v=(transform*vec4(p.x,1.-p.y,0.,1.)).xy;"
            + " gl_FragColor=vec4(frame.rgb+(1.-frame.a)*texture2D(video,v).rgb,1.); }";

    private final HandlerThread mEvents = new HandlerThread("RecordingFrameEvents");
    private final Semaphore mReady = new Semaphore(0);
    private final float[] mMatrix = new float[16];
    private final FloatBuffer mVertices = ByteBuffer.allocateDirect(8 * Float.BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private EGLDisplay mDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext mContext = EGL14.EGL_NO_CONTEXT;
    private EGLSurface mWindow = EGL14.EGL_NO_SURFACE;
    private SurfaceTexture mTexture;
    private Surface mDecoderSurface;
    private int mTransform;

    Surface connect(Surface target, Bitmap frame, Rect screen, int width, int height)
            throws IOException {
        mDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        check(mDisplay != EGL14.EGL_NO_DISPLAY
                && EGL14.eglInitialize(mDisplay, version, 0, version, 1));
        int[] config = {
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        check(EGL14.eglChooseConfig(mDisplay, config, 0, configs, 0, 1, count, 0) && count[0] > 0);
        mContext = EGL14.eglCreateContext(mDisplay, configs[0], EGL14.EGL_NO_CONTEXT,
                new int[] {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        check(mContext != EGL14.EGL_NO_CONTEXT);
        mWindow = EGL14.eglCreateWindowSurface(mDisplay, configs[0], target,
                new int[] {EGL14.EGL_NONE}, 0);
        check(mWindow != EGL14.EGL_NO_SURFACE
                && EGL14.eglMakeCurrent(mDisplay, mWindow, mWindow, mContext));

        int program = glCreateProgram();
        attach(program, GL_VERTEX_SHADER, VERTEX);
        attach(program, GL_FRAGMENT_SHADER, FRAGMENT);
        glLinkProgram(program);
        glGetProgramiv(program, GL_LINK_STATUS, count, 0);
        if (count[0] == 0) throw new IOException(glGetProgramInfoLog(program));
        glUseProgram(program);
        int position = glGetAttribLocation(program, "position");
        mVertices.put(new float[] {-1, -1, 1, -1, -1, 1, 1, 1}).rewind();
        glEnableVertexAttribArray(position);
        glVertexAttribPointer(position, 2, GL_FLOAT, false, 0, mVertices);
        mTransform = glGetUniformLocation(program, "transform");
        float fw = frame.getWidth();
        float fh = frame.getHeight();
        glUniform4f(glGetUniformLocation(program, "screen"),
                screen.left / fw, screen.top / fh, screen.width() / fw, screen.height() / fh);
        glUniform1i(glGetUniformLocation(program, "video"), 0);
        glUniform1i(glGetUniformLocation(program, "bezel"), 1);
        glActiveTexture(GL_TEXTURE1);
        texture(GL_TEXTURE_2D);
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, frame, 0);
        glActiveTexture(GL_TEXTURE0);
        mTexture = new SurfaceTexture(texture(GL_TEXTURE_EXTERNAL_OES));
        mEvents.start();
        mTexture.setOnFrameAvailableListener(t -> mReady.release(), new Handler(mEvents.getLooper()));
        mDecoderSurface = new Surface(mTexture);

        // Fit the complete frame in the original encoder dimensions, without stretching it.
        float scale = Math.min(width / fw, height / fh);
        int w = Math.round(fw * scale);
        int h = Math.round(fh * scale);
        glViewport((width - w) / 2, (height - h) / 2, w, h);
        float fill = (frame.getPixel(0, 0) & 0xffffff) == 0xffffff ? 1f : 0f;
        glClearColor(fill, fill, fill, 1f);
        check(glGetError() == GL_NO_ERROR);
        return mDecoderSurface;
    }

    private static void attach(int program, int type, String source) throws IOException {
        int shader = glCreateShader(type);
        glShaderSource(shader, source);
        glCompileShader(shader);
        int[] result = new int[1];
        glGetShaderiv(shader, GL_COMPILE_STATUS, result, 0);
        if (result[0] == 0) throw new IOException(glGetShaderInfoLog(shader));
        glAttachShader(program, shader);
        glDeleteShader(shader);
    }

    private static int texture(int target) {
        int[] id = new int[1];
        glGenTextures(1, id, 0);
        glBindTexture(target, id[0]);
        glTexParameteri(target, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return id[0];
    }

    void draw(long timeUs) throws IOException, InterruptedException {
        if (!mReady.tryAcquire(5, TimeUnit.SECONDS)) throw new IOException("Decoder frame timeout");
        mTexture.updateTexImage();
        mTexture.getTransformMatrix(mMatrix);
        glUniformMatrix4fv(mTransform, 1, false, mMatrix, 0);
        glClear(GL_COLOR_BUFFER_BIT);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        check(glGetError() == GL_NO_ERROR
                && EGLExt.eglPresentationTimeANDROID(mDisplay, mWindow, timeUs * 1000L)
                && EGL14.eglSwapBuffers(mDisplay, mWindow));
    }

    private static void check(boolean ok) throws IOException {
        if (!ok) throw new IOException("Recording compositor failed, EGL " + EGL14.eglGetError());
    }

    @Override
    public void close() {
        if (mDecoderSurface != null) mDecoderSurface.release();
        if (mTexture != null) mTexture.release();
        if (mEvents.isAlive()) mEvents.quitSafely();
        if (mDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(mDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT);
            if (mWindow != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(mDisplay, mWindow);
            if (mContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(mDisplay, mContext);
            EGL14.eglReleaseThread();
            EGL14.eglTerminate(mDisplay);
        }
    }
}
