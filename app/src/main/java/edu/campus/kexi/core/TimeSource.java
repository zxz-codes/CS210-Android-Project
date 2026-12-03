package edu.campus.kexi.core;

/** 可注入的时间来源：日历时间用于排课，单调时间用于计算专注时长。 */
public interface TimeSource {
    long nowMillis();
    long elapsedMillis();
}
