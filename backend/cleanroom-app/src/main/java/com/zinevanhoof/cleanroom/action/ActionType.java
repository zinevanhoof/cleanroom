package com.zinevanhoof.cleanroom.action;

public enum ActionType {
	/** The cells of its input get one value: NULL, blank text or a typed value. */
	SET_VALUE,
	/** An older version's data becomes the new version. */
	RESTORE
}
