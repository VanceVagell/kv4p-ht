/*
kv4p HT (see http://kv4p.com)
Copyright (C) 2026 Vance Vagell

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with this program.  If not, see <http://www.gnu.org/licenses/>.
*/
package com.vagell.kv4pht.radio;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Sends a firmware image to the radio over the protocol link (see the
 * firmware's otaUpdate.h): QUERY, BEGIN(size, SHA-256), DATA chunks in order,
 * each acknowledged with the next offset, then FINISH. The radio only accepts
 * this from a paired phone or over USB, checks the image and its
 * hash before switching to it, restarts, and rolls back if the new firmware
 * keeps crashing. Runs on the service's main handler.
 */
final class FirmwareOtaController {
    static final int OP_QUERY = 0;
    static final int OP_BEGIN = 1;
    static final int OP_DATA = 2;
    static final int OP_FINISH = 3;
    static final int OP_ABORT = 4;

    static final int STATUS_OK = 0;
    static final int STATUS_NOT_AUTHORIZED = 1;
    static final int STATUS_BUSY = 2;
    static final int STATUS_BAD_REQUEST = 3;
    static final int STATUS_TOO_LARGE = 4;
    static final int STATUS_OUT_OF_ORDER = 5;
    static final int STATUS_FLASH_ERROR = 6;
    static final int STATUS_VERIFY_FAILED = 7;
    static final int STATUS_TIMEOUT = 8;

    static final long REPLY_TIMEOUT_MS = 5000;
    /** Finishing checks the whole image on the radio, which takes a moment. */
    static final long FINISH_TIMEOUT_MS = 15000;
    static final int MAX_RETRIES = 3;

    enum Problem {
        /** The radio's firmware doesn't support updates over the link. */
        UNSUPPORTED,
        /** This phone isn't paired with the radio: pair it first. */
        NOT_AUTHORIZED,
        /** The radio is transmitting or another phone is updating it. */
        BUSY,
        TOO_LARGE,
        /** The radio rejected the image (wrong file, or it was corrupted on the way). */
        VERIFY_FAILED,
        FLASH_ERROR,
        /** The radio stopped answering. */
        TIMEOUT,
        DISCONNECTED,
    }

    interface Host {
        Protocol.Sender sender();
        void postDelayed(Runnable task, long delayMs);
        void cancel(Runnable task);
        void onProgress(int percent);
        /** The radio accepted the image and is restarting into it. */
        void onFinished();
        void onFailed(Problem problem);
    }

    private enum Stage { QUERY, BEGIN, DATA, FINISH }

    private final Host host;
    private final Runnable timeout = this::onTimeout;
    private byte[] image;
    private Stage stage;
    private int offset;
    private int chunk;
    private int retries;
    private int lastPercent = -1;

    FirmwareOtaController(Host host) {
        this.host = host;
    }

    boolean isActive() {
        return image != null;
    }

    void start(byte[] firmware) {
        if (firmware == null || firmware.length == 0) {
            host.onFailed(Problem.VERIFY_FAILED);
            return;
        }
        image = firmware;
        offset = 0;
        retries = 0;
        lastPercent = -1;
        stage = Stage.QUERY;
        send(new byte[] {OP_QUERY}, REPLY_TIMEOUT_MS);
    }

    void abort() {
        if (image == null) {
            return;
        }
        Protocol.Sender sender = host.sender();
        if (sender != null) {
            sender.sendOta(new byte[] {OP_ABORT});
        }
        clear();
    }

    /** The link went away mid-update. */
    void onDisconnected() {
        if (image != null) {
            clear();
            host.onFailed(Problem.DISCONNECTED);
        }
    }

    void onReply(ByteBuffer buffer, int off, int len) {
        if (image == null || len < 2) {
            return;
        }
        int op = buffer.get(off) & 0xFF;
        int status = buffer.get(off + 1) & 0xFF;
        if (status == STATUS_TIMEOUT && stage == Stage.DATA) {
            fail(Problem.TIMEOUT);
            return;
        }
        switch (stage) {
            case QUERY:
                if (op != OP_QUERY) return;
                if (status != STATUS_OK || len < 8) {
                    fail(problemFor(status));
                    return;
                }
                ByteBuffer q = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                chunk = q.getShort(off + 2) & 0xFFFF;
                long slot = q.getInt(off + 4) & 0xFFFFFFFFL;
                if (chunk <= 0 || image.length > slot) {
                    fail(chunk <= 0 ? Problem.UNSUPPORTED : Problem.TOO_LARGE);
                    return;
                }
                stage = Stage.BEGIN;
                byte[] begin = new byte[1 + 4 + 32];
                ByteBuffer.wrap(begin).order(ByteOrder.LITTLE_ENDIAN)
                    .put((byte) OP_BEGIN).putInt(image.length).put(sha256(image));
                send(begin, REPLY_TIMEOUT_MS);
                break;
            case BEGIN:
                if (op != OP_BEGIN) return;
                if (status != STATUS_OK) {
                    fail(problemFor(status));
                    return;
                }
                stage = Stage.DATA;
                sendChunk();
                break;
            case DATA:
                if (op != OP_DATA || len < 6) return;
                int next = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).getInt(off + 2);
                if (status == STATUS_OUT_OF_ORDER && next >= 0 && next <= image.length) {
                    offset = next;  // the radio says where to continue from
                    sendChunk();
                    return;
                }
                if (status != STATUS_OK || next <= offset || next > image.length) {
                    fail(problemFor(status));
                    return;
                }
                offset = next;
                retries = 0;
                reportProgress();
                if (offset == image.length) {
                    stage = Stage.FINISH;
                    send(new byte[] {OP_FINISH}, FINISH_TIMEOUT_MS);
                } else {
                    sendChunk();
                }
                break;
            case FINISH:
                if (op != OP_FINISH) return;
                if (status != STATUS_OK) {
                    fail(problemFor(status));
                    return;
                }
                clear();
                host.onFinished();
                break;
        }
    }

    private void sendChunk() {
        int n = Math.min(chunk, image.length - offset);
        byte[] payload = new byte[1 + 4 + n];
        ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).put((byte) OP_DATA).putInt(offset);
        System.arraycopy(image, offset, payload, 5, n);
        send(payload, REPLY_TIMEOUT_MS);
    }

    private byte[] lastPayload;
    private long lastTimeout;

    private void send(byte[] payload, long timeoutMs) {
        Protocol.Sender sender = host.sender();
        if (sender == null) {
            fail(Problem.DISCONNECTED);
            return;
        }
        lastPayload = payload;
        lastTimeout = timeoutMs;
        host.cancel(timeout);
        host.postDelayed(timeout, timeoutMs);
        sender.sendOta(payload);
    }

    private void onTimeout() {
        if (image == null) {
            return;
        }
        if (stage == Stage.QUERY) {
            fail(Problem.UNSUPPORTED);  // old firmware ignores the command
            return;
        }
        if (++retries > MAX_RETRIES) {
            fail(Problem.TIMEOUT);
            return;
        }
        send(lastPayload, lastTimeout);  // a dropped frame: send it again
    }

    private void reportProgress() {
        int percent = (int) (100L * offset / image.length);
        if (percent != lastPercent) {
            lastPercent = percent;
            host.onProgress(percent);
        }
    }

    private void fail(Problem problem) {
        boolean wasActive = image != null;
        abort();
        if (wasActive) {
            host.onFailed(problem);
        }
    }

    private void clear() {
        host.cancel(timeout);
        image = null;
        lastPayload = null;
        stage = null;
    }

    private static Problem problemFor(int status) {
        switch (status) {
            case STATUS_NOT_AUTHORIZED: return Problem.NOT_AUTHORIZED;
            case STATUS_BUSY: return Problem.BUSY;
            case STATUS_TOO_LARGE: return Problem.TOO_LARGE;
            case STATUS_FLASH_ERROR: return Problem.FLASH_ERROR;
            case STATUS_TIMEOUT: return Problem.TIMEOUT;
            default: return Problem.VERIFY_FAILED;
        }
    }

    static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
