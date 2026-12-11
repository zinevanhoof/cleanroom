package com.zinevanhoof.cleanroom.action.setnull;

import com.zinevanhoof.cleanroom.action.ActionParams;
import com.zinevanhoof.cleanroom.action.Selection;

/** A SET_NULL action: the cells that become NULL. */
public record SetNullParams(Selection.Values selection) implements ActionParams {
}
