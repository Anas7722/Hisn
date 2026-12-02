# ProGuard / R8 rules for :app

# Preserve Fortress Device Owner receiver referenced by AndroidManifest & dpm set-device-owner
-keep public class org.hisn.core.engine.fortress.HisnDeviceAdminReceiver {
    public <init>();
    public *;
}
