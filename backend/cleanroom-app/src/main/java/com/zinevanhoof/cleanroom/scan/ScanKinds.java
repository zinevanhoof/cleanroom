package com.zinevanhoof.cleanroom.scan;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

/** Every {@link ScanKind} bean by its type; startup fails when a type has none or two. */
@Component
class ScanKinds {

	private final Map<ScanType, ScanKind<?>> kinds = new EnumMap<>(ScanType.class);

	ScanKinds(List<ScanKind<?>> kinds) {
		for (ScanKind<?> kind : kinds)
			if (this.kinds.put(kind.type(), kind) != null)
				throw new IllegalStateException("Two kinds for " + kind.type() + " scans");
		for (ScanType type : ScanType.values())
			if (!this.kinds.containsKey(type))
				throw new IllegalStateException("No kind for " + type + " scans");
	}

	ScanKind<?> get(ScanType type) {
		return kinds.get(type);
	}

}
