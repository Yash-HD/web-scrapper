package com.yash.crawler.service;

import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.UnknownHostException;

/** Name of this process in logs and on the dashboard: the hostname, set per worker in Docker Compose. */
@Component
public class WorkerIdentity {

    private final String id = resolve();

    public String id() {
        return id;
    }

    private static String resolve() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return "worker-" + ProcessHandle.current().pid();
        }
    }
}
