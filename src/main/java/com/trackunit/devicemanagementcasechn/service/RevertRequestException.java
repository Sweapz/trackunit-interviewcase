package com.trackunit.devicemanagementcasechn.service;

public class RevertRequestException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    private final Code code;

    RevertRequestException(Code code) {
        super(code.getMessage());
        this.code = code;
    }

    public Code getCode() {
        return code;
    }

    public enum Code {
        ACCOUNT_ID_REQUIRED("Account ID is required"),
        BULK_UPDATE_NOT_FOUND("Bulk update not found"),
        ORIGINAL_IN_PROGRESS("Bulk update is still in progress"),
        REVERT_OF_REVERT("A revert operation cannot be reverted");

        private final String message;

        Code(String message) {
            this.message = message;
        }

        public String getMessage() {
            return message;
        }
    }
}
