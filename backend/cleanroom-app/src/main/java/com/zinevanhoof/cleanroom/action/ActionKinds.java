package com.zinevanhoof.cleanroom.action;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import com.zinevanhoof.cleanroom.version.DatasetVersion;
import com.zinevanhoof.cleanroom.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Every {@link ActionKind} bean by its type; startup fails when a type has none or two. */
@Component
class ActionKinds {

	private final Map<ActionType, ActionKind<?>> kinds = new EnumMap<>(ActionType.class);

	ActionKinds(List<ActionKind<?>> kinds) {
		for (ActionKind<?> kind : kinds)
			if (this.kinds.put(kind.type(), kind) != null)
				throw new IllegalStateException("Two kinds for " + kind.type() + " actions");
		for (ActionType type : ActionType.values())
			if (!this.kinds.containsKey(type))
				throw new IllegalStateException("No kind for " + type + " actions");
	}

	ActionKind<?> get(ActionType type) {
		return kinds.get(type);
	}

	/**
	 * Checks the action's params on {@code base}: that they are its type's (400 otherwise), then whatever its kind
	 * checks ({@link ActionKind#validate}).
	 */
	void validate(Action action, DatasetVersion base) {
		validate(get(action.getType()), action, base);
	}

	private static <P extends ActionParams> void validate(ActionKind<P> kind, Action action, DatasetVersion base) {
		ActionParams params = action.getParams();
		if (!kind.paramsType().isInstance(params))
			throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_request",
					"These parameters are not for a %s action".formatted(kind.type()));
		kind.validate(action, base, kind.paramsType().cast(params));
	}

}
