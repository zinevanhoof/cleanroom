/**
 * Message contracts shared between the API and the worker.
 * <p>
 * This module only holds plain message types (records) exchanged between the two apps.
 * It contains no JPA entities. Its only dependency is the annotations-only Spring Modulith events API
 * (non-transitive), so the API can mark events as {@code @Externalized}.
 */
package com.zinevanhoof.cleanroom.shared;
