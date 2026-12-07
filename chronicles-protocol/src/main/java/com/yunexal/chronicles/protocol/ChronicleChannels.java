package com.yunexal.chronicles.protocol;

public final class ChronicleChannels {
    public static final String NODE_ID_DEFAULT = "kingdoms-1";
    public static final String HUB_ID_DEFAULT = "hub1";

    public static final String HEARTBEAT = "yunexal:chronicles:heartbeat";
    public static final String HEARTBEAT_STATE_KEY_PREFIX = "yunexal:chronicles:state:";
    public static final String MILESTONE = "yunexal:chronicles:milestone";
    public static final String ROUTE_REQ = "yunexal:chronicles:route_request";
    public static final String ADMIN_CMD = "yunexal:chronicles:admin_cmd";

    private ChronicleChannels() {}
}
