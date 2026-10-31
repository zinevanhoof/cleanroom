package com.zinevanhoof.cleanroom.worker.config;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.UUID;

import org.springframework.stereotype.Component;

/** This worker process's id, written to {@code job.claimed_by} when it claims a job. Unique per process start. */
@Component
public class WorkerInstance {

	private final String id;

	WorkerInstance(WorkerProperties properties) {
		this.id = properties.instanceId() != null ? properties.instanceId()
				: "%s-%d-%s".formatted(hostname(), ProcessHandle.current().pid(), UUID.randomUUID().toString().substring(0, 8));
	}

	public String id() {
		return id;
	}

	private static String hostname() {
		try {
			return InetAddress.getLocalHost().getHostName();
		}
		catch (UnknownHostException e) {
			return "worker";
		}
	}

}
