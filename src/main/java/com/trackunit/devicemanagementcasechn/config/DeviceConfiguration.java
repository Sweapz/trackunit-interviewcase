package com.trackunit.devicemanagementcasechn.config;

import com.trackunit.devicecase.gateway.DeviceSimulator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class DeviceConfiguration {

    @Bean(destroyMethod = "close")
    public DeviceSimulator deviceSimulator() {
        return DeviceSimulator.builder().build();
    }
}