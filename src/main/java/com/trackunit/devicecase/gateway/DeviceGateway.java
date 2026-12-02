package com.trackunit.devicecase.gateway;

import java.util.Map;
import java.util.function.Consumer;

/**
 * The way your service talks to devices in the field.
 *
 * In production this sits on top of Kafka topics and the device connectivity layer.
 * Here it is an in-process simulator ({@link DeviceSimulator}).
 *
 * How real devices behave, and so how this gateway behaves:
 * <ul>
 *   <li>{@link #send} returns straight away. The device answers later, through the ack listener.</li>
 *   <li>Devices are slow. Some answer in a second, some take minutes.</li>
 *   <li>Devices can reject a change. The ack carries a reason.</li>
 *   <li>Some devices never answer (offline, out of coverage, battery dead).</li>
 *   <li>Delivery is at least once: the same ack can arrive more than once.</li>
 *   <li>The gateway itself is sometimes briefly unavailable.</li>
 * </ul>
 */
public interface DeviceGateway {

    /**
     * Ask one device to change one setting.
     *
     * @return a command id. The ack for this command carries the same id.
     * @throws GatewayUnavailableException when the gateway is briefly unavailable. Safe to retry.
     * @throws IllegalArgumentException when the serial number does not exist.
     */
    String send(String serialNumber, String settingKey, String value);

    /**
     * Register a listener for device acks. Acks are delivered on gateway threads,
     * possibly several at the same time. If a listener throws, that ack is lost for that listener.
     */
    void onAck(Consumer<DeviceAck> listener);

    /**
     * The settings the device last reported. A setting that is missing from the map is unknown:
     * the device has never reported it.
     */
    Map<String, String> reportedSettings(String serialNumber);
}
