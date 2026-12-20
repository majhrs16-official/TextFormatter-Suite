package me.majhrs16.suite.syncvelocity;

/** Frame types of protocol {@code velocity-sync/1}, values fixed on the wire. */
public enum VelocityFrameType {
    REGISTER(1),
    REGISTER_ACK(2),
    WORLD_CATALOG(3),
    WORLD_QUERY(4),
    WORLD_REPORT(5),
    ROUTE(6),
    DELIVER(7),
    ACK(8),
    NACK(9),
    RESULT(10),
    RESULT_ACK(11);

    private final int wireValue;

    VelocityFrameType(int wireValue) {
        this.wireValue = wireValue;
    }

    public int wireValue() {
        return wireValue;
    }

    public static VelocityFrameType fromWire(int value) {
        for (VelocityFrameType type : values()) {
            if (type.wireValue == value) {
                return type;
            }
        }
        return null;
    }
}
