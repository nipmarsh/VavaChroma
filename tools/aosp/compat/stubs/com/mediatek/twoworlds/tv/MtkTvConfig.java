package com.mediatek.twoworlds.tv;

/** Compile-time stand-in for MediaTek's MtkTvConfig, bundled in VAVA's apps (only the calls HdmiBridge makes). */
public class MtkTvConfig {
    public static MtkTvConfig getInstance() { return null; }
    public int getConfigValue(String id) { return 0; }
    public int setConfigValue(String id, int value) { return 0; }
}
