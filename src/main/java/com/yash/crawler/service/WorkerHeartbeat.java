package com.yash.crawler.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("worker")
@EnableScheduling
public class WorkerHeartbeat {

    private static final Logger log = LoggerFactory.getLogger(WorkerHeartbeat.class);

    private final WorkerRegistry workerRegistry;
    private final WorkerIdentity workerIdentity;

    public WorkerHeartbeat(WorkerRegistry workerRegistry, WorkerIdentity workerIdentity) {
        this.workerRegistry = workerRegistry;
        this.workerIdentity = workerIdentity;
    }

    @Scheduled(fixedDelay = 2000)
    public void beat() {
        try {
            workerRegistry.heartbeat(workerIdentity.id());
        } catch (DataAccessException e) {
            log.warn("Could not send heartbeat: {}", e.getMessage());
        }
    }
}
