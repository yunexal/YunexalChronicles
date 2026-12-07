package com.yunexal.chronicles.protocol;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

public final class ChronicleWireCodec {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private ChronicleWireCodec() {}

    public static String toJson(Object payload) {
        return GSON.toJson(payload);
    }

    public static <T> T fromJson(String json, Class<T> type) {
        return GSON.fromJson(json, type);
    }
}
