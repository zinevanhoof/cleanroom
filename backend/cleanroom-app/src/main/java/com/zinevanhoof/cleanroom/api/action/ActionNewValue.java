package com.zinevanhoof.cleanroom.api.action;

import com.zinevanhoof.cleanroom.action.setvalue.SetValueParams;
import org.jspecify.annotations.Nullable;

/**
 * What a SET_VALUE action sets the cells to.
 *
 * @param text the value, for {@code TEXT}
 */
public record ActionNewValue(SetValueParams.NewValueKind kind, @Nullable String text) {

	SetValueParams.NewValue toNewValue() {
		return new SetValueParams.NewValue(kind, text);
	}

	public static @Nullable ActionNewValue from(SetValueParams.@Nullable NewValue value) {
		return value == null ? null : new ActionNewValue(value.kind(), value.text());
	}

}
