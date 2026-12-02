package com.trackunit.devicecase.gateway;

/** The gateway is briefly unavailable. The command was not sent. Safe to retry. */
public class GatewayUnavailableException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public GatewayUnavailableException(String message) {
        super(message);
    }
}
