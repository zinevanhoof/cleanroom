package com.zinevanhoof.cleanroom.action.replace;

import com.zinevanhoof.cleanroom.action.ActionParams;
import com.zinevanhoof.cleanroom.action.Selection;

/**
 * A REPLACE action: the cells that get a new value, and that value.
 *
 * @param replacement written as is; cast to the column's type for columns that are not VARCHAR
 */
public record ReplaceParams(Selection.Values selection, String replacement) implements ActionParams {
}
