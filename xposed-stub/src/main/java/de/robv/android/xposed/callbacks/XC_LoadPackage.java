package de.robv.android.xposed.callbacks;

public abstract class XC_LoadPackage extends XCallback {
    protected XC_LoadPackage() {}

    public static final class LoadPackageParam extends XCallback.Param {
        public String packageName;
        public String processName;
        public ClassLoader classLoader;
    }
}
