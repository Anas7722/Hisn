# Fortress-flavor-only consumer ProGuard / R8 rules for :core-engine.
# Preserves HisnDeviceAdminReceiver referenced by AndroidManifest & `dpm set-device-owner`.
-keep public class org.hisn.core.engine.fortress.HisnDeviceAdminReceiver {
    public <init>();
    public *;
}
