package com.yash.crawler.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.UnknownHostException;

/** Name of this process in logs and on the dashboard: the configured name, or else the hostname. */
@Component
public class WorkerIdentity {

    private final String id;

    public WorkerIdentity(@Value("${crawler.worker-name:}") String configuredName) {
        this.id = configuredName.isBlank() ? hostname() : configuredName;
    }

    public String id() {
        return id;
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return "worker-" + ProcessHandle.current().pid();
        }
    }
}
