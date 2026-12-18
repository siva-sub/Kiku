package com.kiku.app.platform.shizuku;

import android.os.ParcelFileDescriptor;

/**
 * The shell-side capture contract. It is implemented in the shell process Shizuku starts, so the app never
 * holds CAPTURE_AUDIO_OUTPUT itself and the user can revoke the grant by stopping Shizuku.
 */
interface IRemoteAudioCapture {
    /** Start writing PCM16 mono to [sink]. Returns false and sets lastError() when the source cannot open. */
    boolean start(in ParcelFileDescriptor sink, int audioSource, int sampleRate, int channelCount) = 1;

    /** Stop the read loop and close the pipe. Safe to call when idle. */
    void stop() = 2;

    /** True when the audio framework has silenced this capture (privacy/concurrency). */
    boolean isSilenced() = 3;

    /** Last failure message, empty when none. Content-free. */
    String lastError() = 4;

    /** Shizuku transaction that terminates the shell process. */
    void destroy() = 16777114;
}
