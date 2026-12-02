package com.trackunit.devicemanagementcasechn.service;

public class BulkUpdateRequestValidationException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    private final Code code;

    BulkUpdateRequestValidationException(Code code, String message) {
        this(code, message, null);
    }

    BulkUpdateRequestValidationException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Code getCode() {
        return code;
    }

    public enum Code {
        ACCOUNT_ID_REQUIRED,
        SERIAL_NUMBERS_REQUIRED,
        INVALID_SERIAL_NUMBERS,
        INVALID_SETTING_KEY,
        INVALID_SETTING_VALUE
    }
}
