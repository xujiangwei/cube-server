/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2023-2026 Ambrose Xu.
 */

package cube.dispatcher.aigc;

import cube.common.state.AIGCStateCode;

/**
 * A routing failure, distinct from invalid credentials or service business errors.
 */
public final class CapabilityUnavailableException extends RuntimeException {
    public final AIGCStateCode stateCode;

    public CapabilityUnavailableException(String message) {
        this(AIGCStateCode.UnitNoReady, message);
    }

    public CapabilityUnavailableException(AIGCStateCode stateCode, String message) {
        super(message);
        this.stateCode = stateCode;
    }
}
