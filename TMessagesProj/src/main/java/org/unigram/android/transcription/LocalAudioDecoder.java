package org.unigram.android.transcription;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaDataSource;
import android.media.MediaFormat;
import android.os.Build;
import android.os.SystemClock;

import org.telegram.messenger.R;
import org.telegram.messenger.video.AudioBufferConverter;

import java.io.IOException;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.telegram.messenger.LocaleController.getString;

final class LocalAudioDecoder {
    static final class Audio {
        short[] samples = new short[16000 * 30];
        int count;

        void append(ShortBuffer input, int maxSamples) {
            int size = input.remaining();
            if (size > maxSamples - count) {
                throw new IllegalArgumentException(getString(R.string.LocalTranscriptionAudioTooLong));
            }
            if (count + size > samples.length) {
                samples = Arrays.copyOf(samples, Math.min(maxSamples,
                        Math.max(count + size, samples.length + samples.length / 2)));
            }
            input.get(samples, count, size);
            count += size;
        }
    }

    static Audio decode(String path, int maxSeconds, AtomicBoolean cancelled) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        boolean started = false;
        org.unigram.android.security.UnigramEncryptedMedia.Reader protectedInput = null;
        try {
            if (path.endsWith(".enc")) {
                File file = new File(path);
                protectedInput = new org.unigram.android.security.UnigramEncryptedMedia.Reader(file,
                        org.unigram.android.security.UnigramEncryptedMedia.keyFile(file));
                final org.unigram.android.security.UnigramEncryptedMedia.Reader input = protectedInput;
                extractor.setDataSource(new MediaDataSource() {
                    @Override public int readAt(long position, byte[] buffer, int offset, int size) throws IOException {
                        return input.readAt(position, buffer, offset, size);
                    }
                    @Override public long getSize() { return input.size(); }
                    @Override public void close() { }
                });
            } else { extractor.setDataSource(path); }
            MediaFormat input = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    extractor.selectTrack(i);
                    input = format;
                    break;
                }
            }
            if (input == null) throw new IOException(getString(R.string.LocalTranscriptionAudioDecodeError));
            if (input.containsKey(MediaFormat.KEY_DURATION)
                    && input.getLong(MediaFormat.KEY_DURATION) > maxSeconds * 1000000L) {
                throw new IllegalArgumentException(getString(R.string.LocalTranscriptionAudioTooLong));
            }
            codec = MediaCodec.createDecoderByType(input.getString(MediaFormat.KEY_MIME));
            if (Build.VERSION.SDK_INT >= 24) input.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
            codec.configure(input, null, null, 0);
            codec.start();
            started = true;
            MediaFormat outputFormat = input;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            AudioBufferConverter converter = new AudioBufferConverter();
            Audio audio = new Audio();
            boolean inputDone = false;
            long lastProgress = SystemClock.elapsedRealtime();
            while (true) {
                if (cancelled.get()) throw new CancellationException();
                if (SystemClock.elapsedRealtime() - lastProgress > 30000) {
                    throw new IOException(getString(R.string.LocalTranscriptionAudioDecodeError));
                }
                if (!inputDone) {
                    int index = codec.dequeueInputBuffer(10000);
                    if (index >= 0) {
                        ByteBuffer buffer = codec.getInputBuffer(index);
                        if (buffer == null) throw new IOException("Missing decoder buffer");
                        int size = extractor.readSampleData(buffer, 0);
                        inputDone = size < 0;
                        codec.queueInputBuffer(index, 0, Math.max(0, size), inputDone ? 0 : extractor.getSampleTime(),
                                inputDone ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                        if (!inputDone) extractor.advance();
                        lastProgress = SystemClock.elapsedRealtime();
                    }
                }
                int index = codec.dequeueOutputBuffer(info, 10000);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    outputFormat = codec.getOutputFormat();
                } else if (index >= 0) {
                    try {
                        ByteBuffer buffer = codec.getOutputBuffer(index);
                        if (info.size > 0 && buffer != null) {
                            if (Build.VERSION.SDK_INT >= 24 && outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
                                    && outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT) {
                                throw new IOException("Unsupported PCM encoding");
                            }
                            int rate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                            int channels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                            if (rate <= 0 || (channels != 1 && channels != 2) || (info.size & 1) != 0) {
                                throw new IOException("Unsupported PCM format");
                            }
                            buffer.position(info.offset);
                            buffer.limit(info.offset + info.size);
                            audio.append(converter.convert(buffer.slice().order(ByteOrder.nativeOrder()).asShortBuffer(),
                                    rate, channels, 16000, 1), 16000 * maxSeconds);
                        }
                        lastProgress = SystemClock.elapsedRealtime();
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                    } finally {
                        codec.releaseOutputBuffer(index, false);
                    }
                }
            }
            if (audio.count == 0) throw new IOException(getString(R.string.LocalTranscriptionAudioDecodeError));
            return audio;
        } finally {
            try {
                if (codec != null) {
                    try {
                        if (started) codec.stop();
                    } finally {
                        codec.release();
                    }
                }
            } finally {
                try { extractor.release(); }
                finally { if (protectedInput != null) protectedInput.close(); }
            }
        }
    }

    private LocalAudioDecoder() {}
}
