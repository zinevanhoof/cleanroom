package com.zinevanhoof.cleanroom.action;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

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

}
