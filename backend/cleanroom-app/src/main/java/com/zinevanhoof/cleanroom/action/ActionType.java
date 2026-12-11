package com.zinevanhoof.cleanroom.action;

public enum ActionType {
	/** Chosen values become NULL. */
	SET_NULL,
	/** Chosen values become one other value. */
	REPLACE,
	/** An older version's data becomes the new version. */
	RESTORE
}
