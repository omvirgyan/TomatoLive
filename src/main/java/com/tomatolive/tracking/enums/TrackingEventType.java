package com.tomatolive.tracking.enums;

public enum TrackingEventType {
	STATUS("status"),
	LOCATION("location"),
	ETA("eta"),
	HEARTBEAT("heartbeat");

	private final String eventName;

	TrackingEventType(String eventName) {
		this.eventName = eventName;
	}

	public String eventName() {
		return eventName;
	}
}
