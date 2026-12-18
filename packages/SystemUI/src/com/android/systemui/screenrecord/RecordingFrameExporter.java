// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.screenrecord;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Surface;

import com.android.internal.util.lunaris.ScreenshotFrames;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Post-process a completed recording on the save worker. Never write to the source file. */
final class RecordingFrameExporter {
    private static final String TAG = "RecordingFrameExporter";
    private static final int EOS = MediaCodec.BUFFER_FLAG_END_OF_STREAM;
    private static final long TIMEOUT_US = 10_000;

    private final MediaExtractor mVideo = new MediaExtractor();
    private final MediaExtractor mAudio = new MediaExtractor();
    private final MediaCodec.BufferInfo mSample = new MediaCodec.BufferInfo();
    private final MediaCodec.BufferInfo mEncoded = new MediaCodec.BufferInfo();
    private final ByteBuffer mAudioData = ByteBuffer.allocateDirect(256 * 1024);
    private MediaMuxer mMuxer;
    private int mAudioTrack = -1;
    private int mVideoTrack = -1;
    private int mFrames;

    // Serialize optional exports to avoid competing for codec instances and graphics memory.
    static File export(Context context, File original) {
        File result = null;
        try {
            if (Settings.Secure.getIntForUser(context.getContentResolver(),
                    ScreenshotFrames.RECORDINGS, 0, context.getUserId()) != 1) return original;
            synchronized (RecordingFrameExporter.class) {
                File cache = context.getCacheDir();
                // Leave space for the MediaStore copy even if the re-encode is larger.
                if (cache.getUsableSpace() < original.length() * 3 + (64L << 20)) return original;
                result = File.createTempFile("framed-", ".mp4", cache);
                new RecordingFrameExporter().run(context, original, result);
                if (cache.getUsableSpace() < result.length() + (16L << 20)) {
                    throw new IOException("Insufficient space for framed copy");
                }
            }
            return result;
        } catch (InterruptedException e) {
            // A lingering interrupt would close the file channel while copying
            // the unmodified source to MediaStore.
            Log.w(TAG, "Frame export interrupted, saving original", e);
        } catch (IOException | RuntimeException | LinkageError | OutOfMemoryError e) {
            Log.w(TAG, "Frame export failed, keeping original recording", e);
        }
        if (result != null) result.delete();
        return original;
    }

    private void run(Context context, File source, File destination)
            throws IOException, InterruptedException {
        try {
            mVideo.setDataSource(source.getPath());
            mAudio.setDataSource(source.getPath());
            MediaFormat input = null;
            MediaFormat audio = null;
            for (int i = 0; i < mVideo.getTrackCount(); i++) {
                MediaFormat format = mVideo.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime.startsWith("video/") && input == null) {
                    input = format;
                    mVideo.selectTrack(i);
                } else if (mime.startsWith("audio/") && audio == null) {
                    audio = format;
                    mAudio.selectTrack(i);
                } else {
                    throw new IOException("Unexpected recording track " + mime);
                }
            }
            if (input == null || input.getInteger(MediaFormat.KEY_ROTATION, 0) != 0) {
                throw new IOException("Unsupported recording orientation or missing video");
            }
            mMuxer = new MediaMuxer(destination.getPath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            if (audio != null) mAudioTrack = mMuxer.addTrack(audio);
            transcode(context, input, source.length());
            writeAudioThrough(Long.MAX_VALUE);
            mMuxer.stop();
        } finally {
            mVideo.release();
            mAudio.release();
            if (mMuxer != null) mMuxer.release();
        }
    }

    private void transcode(Context context, MediaFormat input, long bytes)
            throws IOException, InterruptedException {
        int width = input.getInteger(MediaFormat.KEY_WIDTH);
        int height = input.getInteger(MediaFormat.KEY_HEIGHT);
        int fps = Math.max(1, input.getInteger(MediaFormat.KEY_FRAME_RATE, 30));
        String mime = input.getString(MediaFormat.KEY_MIME);
        MediaFormat output = MediaFormat.createVideoFormat(mime, width, height);
        output.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        output.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        output.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        long duration = input.getLong(MediaFormat.KEY_DURATION, 0);
        long rate = duration > 0 ? bytes * 8_000_000L / duration : (long) width * height * fps / 6;
        output.setInteger(MediaFormat.KEY_BIT_RATE,
                (int) Math.max(1_000_000, Math.min(60_000_000, rate)));

        Rect screen = new Rect();
        Bitmap frame = ScreenshotFrames.recordingOverlay(context.getContentResolver(),
                context.getUserId(), width, height, screen);
        if (frame == null) throw new IOException("No recording frame");
        MediaCodec encoder = null;
        Surface target = null;
        try (RecordingFrameSurface compositor = new RecordingFrameSurface()) {
            encoder = MediaCodec.createEncoderByType(mime);
            encoder.configure(output, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            target = encoder.createInputSurface();
            encoder.start();
            Surface source = compositor.connect(target, frame, screen, width, height);
            frame.recycle();
            MediaCodec decoder = MediaCodec.createDecoderByType(mime);
            try {
                input.setInteger(MediaFormat.KEY_ALLOW_FRAME_DROP, 0);
                decoder.configure(input, source, null, 0);
                decoder.start();
                pump(decoder, encoder, compositor, duration);
            } finally {
                decoder.release();
            }
        } finally {
            if (!frame.isRecycled()) frame.recycle();
            if (target != null) target.release();
            if (encoder != null) encoder.release();
        }
    }

    private void pump(MediaCodec decoder, MediaCodec encoder, RecordingFrameSurface compositor,
            long durationUs) throws IOException, InterruptedException {
        boolean inputDone = false;
        boolean decoded = false;
        int submitted = 0;
        int rendered = 0;
        long firstUs = -1;
        long lastUs = -1;
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long progress = SystemClock.elapsedRealtime();
        while (true) {
            if (Thread.interrupted()) throw new InterruptedException();
            if (SystemClock.elapsedRealtime() - progress > 15_000) {
                throw new IOException("Frame export stalled");
            }
            int out = encoder.dequeueOutputBuffer(mEncoded, decoded ? TIMEOUT_US : 0);
            if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                mVideoTrack = mMuxer.addTrack(encoder.getOutputFormat());
                mMuxer.start();
                continue;
            }
            if (out >= 0) {
                try {
                    if (mEncoded.size > 0
                            && (mEncoded.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        if (mFrames == 0) firstUs = mEncoded.presentationTimeUs;
                        lastUs = Math.max(lastUs, mEncoded.presentationTimeUs);
                        writeAudioThrough(mEncoded.presentationTimeUs);
                        mMuxer.writeSampleData(mVideoTrack, encoder.getOutputBuffer(out), mEncoded);
                        mFrames++;
                        progress = SystemClock.elapsedRealtime();
                    }
                } finally {
                    encoder.releaseOutputBuffer(out, false);
                }
                if ((mEncoded.flags & EOS) != 0) break;
                continue;
            }
            if (decoded) continue;
            if (!inputDone) {
                int slot = decoder.dequeueInputBuffer(0);
                if (slot >= 0) {
                    int size = mVideo.readSampleData(decoder.getInputBuffer(slot), 0);
                    if (size < 0) {
                        decoder.queueInputBuffer(slot, 0, 0, 0, EOS);
                        inputDone = true;
                    } else {
                        decoder.queueInputBuffer(slot, 0, size, mVideo.getSampleTime(), 0);
                        submitted++;
                        mVideo.advance();
                    }
                }
            }
            int slot = decoder.dequeueOutputBuffer(info, TIMEOUT_US);
            if (slot < 0) continue;
            boolean render = info.size > 0;
            decoder.releaseOutputBuffer(slot, render);
            if (render) {
                compositor.draw(info.presentationTimeUs);
                rendered++;
                progress = SystemClock.elapsedRealtime();
            }
            if ((info.flags & EOS) != 0) {
                decoded = true;
                encoder.signalEndOfInputStream();
            }
        }
        if (mFrames == 0 || submitted != rendered || mFrames != rendered) {
            throw new IOException("Incomplete frame export");
        }
        // Static screens can leave the final frame on screen for an irregular interval.
        if (durationUs > 0 && firstUs + durationUs > lastUs) {
            mEncoded.set(0, 0, firstUs + durationUs, EOS);
            mMuxer.writeSampleData(mVideoTrack, ByteBuffer.allocateDirect(0), mEncoded);
        }
    }

    // Preserve the compressed audio and its original timeline, including any microphone offset.
    private void writeAudioThrough(long untilUs) throws IOException {
        if (mAudioTrack < 0) return;
        while (mAudio.getSampleTime() >= 0 && mAudio.getSampleTime() <= untilUs) {
            if (mAudio.getSampleSize() > mAudioData.capacity()) {
                throw new IOException("Audio sample too large");
            }
            mAudioData.clear();
            int size = mAudio.readSampleData(mAudioData, 0);
            if (size < 0) throw new IOException("Missing audio sample");
            mSample.set(0, size, mAudio.getSampleTime(),
                    mAudio.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC);
            mMuxer.writeSampleData(mAudioTrack, mAudioData, mSample);
            mAudio.advance();
        }
    }
}
