package de.robv.android.xposed.callbacks;

public abstract class XCallback implements Comparable<XCallback> {
    protected XCallback() {}

    protected XCallback(int priority) {}

    @Override
    public int compareTo(XCallback other) {
        return 0;
    }

    public static abstract class Param {
        protected Param() {}
    }
}
