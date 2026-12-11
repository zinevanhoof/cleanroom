package com.zinevanhoof.cleanroom.action.restore;

import com.zinevanhoof.cleanroom.action.ActionParams;

/** A RESTORE action: the version whose data becomes the new version. */
public record RestoreParams(int targetVersion) implements ActionParams {
}
