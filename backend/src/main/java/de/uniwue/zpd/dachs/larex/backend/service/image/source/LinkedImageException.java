package de.uniwue.zpd.dachs.larex.backend.service.image.source;

public class LinkedImageException extends RuntimeException {

    public enum Reason {
        DISABLED(403),
        HOST_NOT_ALLOWED(403),
        SOURCE_CHANGED(409),
        FETCH_FAILED(502),
        BUSY(503);

        private final int status;

        Reason(int status) {
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    private final Reason reason;

    public LinkedImageException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public LinkedImageException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public int status() {
        return reason.status();
    }
}
