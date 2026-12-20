package com.popeye.queue;

public class QueueFailure extends RuntimeException {
    final int status;
    final String code;
    public QueueFailure(int status, String code) { super(code); this.status = status; this.code = code; }
    public static QueueFailure busy() { return new QueueFailure(503, "SERVICE_BUSY"); }
    public static QueueFailure busy(Throwable cause) {
        var failure = busy();
        failure.initCause(cause);
        return failure;
    }
}
