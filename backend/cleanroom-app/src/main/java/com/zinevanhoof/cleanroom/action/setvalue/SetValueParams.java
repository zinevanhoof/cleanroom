package com.zinevanhoof.cleanroom.action.setvalue;

import java.util.List;

import com.zinevanhoof.cleanroom.action.ActionParams;
import com.zinevanhoof.cleanroom.action.Part;
import org.jspecify.annotations.Nullable;

/**
 * A SET_VALUE action: the cells its parts select get {@code newValue}. A draft may have no parts or no value yet.
 *
 * @param parts what it works on, each from its own source
 * @param newValue what the cells get; null while the draft has none
 */
public record SetValueParams(List<Part> parts, @Nullable NewValue newValue) implements ActionParams {

	public SetValueParams {
		parts = parts == null ? List.of() : List.copyOf(parts);
	}

	/**
	 * @param text the value, for {@link NewValueKind#TEXT}: written as is in VARCHAR columns, cast to the column's type in
	 *             the others
	 */
	public record NewValue(NewValueKind kind, @Nullable String text) {
	}

	public enum NewValueKind {
		/** No value (SQL NULL), shown as "Empty (null)". */
		NULL,
		/** Empty text ({@code ''}); only for VARCHAR columns. */
		BLANK,
		/** A value the user typed. */
		TEXT
	}

}
