use std::fmt;
use std::path::Path;
use std::process::Command;

pub const MIN_SUPPORTED_API: u32 = 26;
pub const MAX_SUPPORTED_API: u32 = 35;
pub const FORTRESS_ADMIN_COMPONENT: &str =
    "org.hisn.app.fortress/org.hisn.core.engine.fortress.HisnDeviceAdminReceiver";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AdbOutput {
    pub status_code: i32,
    pub stdout: String,
    pub stderr: String,
}

impl AdbOutput {
    pub fn success(&self) -> bool {
        self.status_code == 0
    }
}

pub trait AdbRunner {
    fn run(&self, args: &[&str]) -> Result<AdbOutput, ProvisionError>;
}

#[derive(Debug, Default, Clone)]
pub struct SystemAdbRunner {
    pub adb_binary: String,
}

impl SystemAdbRunner {
    pub fn new() -> Self {
        Self {
            adb_binary: "adb".to_string(),
        }
    }
}

impl AdbRunner for SystemAdbRunner {
    fn run(&self, args: &[&str]) -> Result<AdbOutput, ProvisionError> {
        let output = Command::new(&self.adb_binary)
            .args(args)
            .output()
            .map_err(|err| ProvisionError::AdbUnavailable(err.to_string()))?;

        Ok(AdbOutput {
            status_code: output.status.code().unwrap_or(-1),
            stdout: String::from_utf8_lossy(&output.stdout).into_owned(),
            stderr: String::from_utf8_lossy(&output.stderr).into_owned(),
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ProvisionError {
    AdbUnavailable(String),
    NoDeviceConnected,
    SerialNotFound { serial: String, available: Vec<String> },
    MultipleDevicesRequireSerial(Vec<String>),
    DeviceNotReady { serial: String, state: String },
    UnsupportedApiLevel { serial: String, sdk_int: u32 },
    CommandFailed { command: String, details: String },
    InvalidArguments(String),
}

impl fmt::Display for ProvisionError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            ProvisionError::AdbUnavailable(msg) => write!(f, "ADB unavailable: {msg}"),
            ProvisionError::NoDeviceConnected => {
                write!(f, "No Android device detected via ADB. Enable USB debugging and connect a device.")
            }
            ProvisionError::SerialNotFound { serial, available } => {
                write!(
                    f,
                    "Requested device serial '{serial}' was not found among connected devices ({}).",
                    available.join(", ")
                )
            }
            ProvisionError::MultipleDevicesRequireSerial(serials) => {
                write!(
                    f,
                    "Multiple Android devices detected ({}). Pass --serial <id> to choose one.",
                    serials.join(", ")
                )
            }
            ProvisionError::DeviceNotReady { serial, state } => {
                write!(f, "Device '{serial}' is not ready (state: {state}). Accept USB debugging prompt.")
            }
            ProvisionError::UnsupportedApiLevel { serial, sdk_int } => write!(
                f,
                "Device '{serial}' runs API {sdk_int}, outside Hisn supported range (API {MIN_SUPPORTED_API}-{MAX_SUPPORTED_API})."
            ),
            ProvisionError::CommandFailed { command, details } => {
                write!(f, "ADB command '{command}' failed: {details}")
            }
            ProvisionError::InvalidArguments(msg) => write!(f, "Invalid arguments: {msg}"),
        }
    }
}

impl std::error::Error for ProvisionError {}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ConnectedDevice {
    pub serial: String,
    pub state: String,
    pub model: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DevicePolicyState {
    pub is_hisn_device_owner: bool,
    pub safe_boot_disallowed: bool,
    pub add_user_disallowed: bool,
    pub add_managed_profile_disallowed: bool,
    pub add_private_profile_disallowed: bool,
}

impl DevicePolicyState {
    pub fn profile_isolation_enforced(&self, sdk_int: u32) -> bool {
        let base = self.add_user_disallowed && self.add_managed_profile_disallowed;
        if sdk_int >= 35 {
            base && self.add_private_profile_disallowed
        } else {
            base
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DeviceInspection {
    pub serial: String,
    pub manufacturer: String,
    pub model: String,
    pub android_release: String,
    pub sdk_int: u32,
    pub api_supported: bool,
    pub policy: DevicePolicyState,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ProvisionReport {
    pub serial: String,
    pub sdk_int: u32,
    pub dry_run: bool,
    pub executed_commands: Vec<String>,
}

pub fn is_supported_api(sdk_int: u32) -> bool {
    (MIN_SUPPORTED_API..=MAX_SUPPORTED_API).contains(&sdk_int)
}

pub fn validate_apk_path(apk: &str, require_exists: bool) -> Result<(), ProvisionError> {
    let trimmed = apk.trim();
    if trimmed.is_empty() {
        return Err(ProvisionError::InvalidArguments(
            "APK path must not be empty".to_string(),
        ));
    }
    if trimmed.starts_with('-') {
        return Err(ProvisionError::InvalidArguments(format!(
            "APK path '{apk}' must not start with '-' (use ./{trimmed} for filenames beginning with '-')"
        )));
    }
    let path = Path::new(apk);
    let is_apk = path
        .extension()
        .and_then(|e| e.to_str())
        .map(|ext| ext.eq_ignore_ascii_case("apk"))
        .unwrap_or(false);
    if !is_apk {
        return Err(ProvisionError::InvalidArguments(format!(
            "APK path '{apk}' must end with .apk"
        )));
    }
    if require_exists && !path.is_file() {
        return Err(ProvisionError::InvalidArguments(format!(
            "APK file not found: '{apk}'"
        )));
    }
    Ok(())
}

pub fn parse_adb_devices(output: &str) -> Vec<ConnectedDevice> {
    output
        .lines()
        .map(str::trim)
        .filter(|line| !line.is_empty() && !line.starts_with("List of devices") && !line.starts_with('*'))
        .filter_map(|line| {
            let mut parts = line.split_whitespace();
            let serial = parts.next()?.to_string();
            let state = parts.next()?.to_string();
            let model = parts
                .find_map(|token| token.strip_prefix("model:"))
                .map(ToString::to_string);
            Some(ConnectedDevice {
                serial,
                state,
                model,
            })
        })
        .collect()
}

pub fn select_device(
    devices: &[ConnectedDevice],
    requested_serial: Option<&str>,
) -> Result<ConnectedDevice, ProvisionError> {
    if devices.is_empty() {
        return Err(ProvisionError::NoDeviceConnected);
    }

    let chosen = match requested_serial {
        Some(serial) => devices
            .iter()
            .find(|d| d.serial == serial)
            .cloned()
            .ok_or_else(|| ProvisionError::SerialNotFound {
                serial: serial.to_string(),
                available: devices.iter().map(|d| d.serial.clone()).collect(),
            })?,
        None => {
            if devices.len() > 1 {
                let serials = devices.iter().map(|d| d.serial.clone()).collect();
                return Err(ProvisionError::MultipleDevicesRequireSerial(serials));
            }
            devices[0].clone()
        }
    };

    if chosen.state != "device" {
        return Err(ProvisionError::DeviceNotReady {
            serial: chosen.serial,
            state: chosen.state,
        });
    }

    Ok(chosen)
}

/// Evaluates whether `trimmed` explicitly sets `key` to `true` or `false`.
/// Returns `Some(true)` for `key`, `key=true`, `key: true`; `Some(false)` for `key=false`, `key: false`;
/// and `None` if `trimmed` does not refer to `key`.
fn parse_restriction_line(trimmed: &str, key: &str) -> Option<bool> {
    if trimmed == key {
        return Some(true);
    }
    if let Some(rest) = trimmed.strip_prefix(key) {
        let rest = rest.trim_start();
        if rest.is_empty() {
            return Some(true);
        }
        if let Some(val) = rest.strip_prefix('=').or_else(|| rest.strip_prefix(':')) {
            let v = val.trim();
            if v.eq_ignore_ascii_case("true") {
                return Some(true);
            }
            if v.eq_ignore_ascii_case("false") {
                return Some(false);
            }
        }
    }
    None
}

fn contains_exact_component(line: &str, component: &str) -> bool {
    let mut start = 0;
    while let Some(idx) = line[start..].find(component) {
        let abs_start = start + idx;
        let abs_end = abs_start + component.len();
        let before_ok = abs_start == 0
            || matches!(
                line.as_bytes()[abs_start - 1],
                b' ' | b'\t' | b'=' | b'{' | b'(' | b':' | b','
            );
        let after_ok = abs_end == line.len()
            || matches!(
                line.as_bytes()[abs_end],
                b' ' | b'\t' | b'}' | b')' | b',' | b';'
            );
        if before_ok && after_ok {
            return true;
        }
        start = abs_end;
    }
    false
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum RestrictionScope {
    None,
    /// `Global restrictions:`, `Device Owner restrictions:`, `Effective restrictions:`,
    /// `User restrictions:`, or `userRestrictions:` — explicit `=false` overrides prior `true`.
    AuthoritativeGlobalOrEffective,
    /// `Local restrictions:` — additive (`=true` enables), but `=false` cannot wipe
    /// an active `Global` / `Device Owner` restriction.
    LocalAdditiveOnly,
}

fn apply_restriction_value(target: &mut bool, val: bool, scope: RestrictionScope) {
    match scope {
        RestrictionScope::LocalAdditiveOnly => {
            if val {
                *target = true;
            }
        }
        RestrictionScope::AuthoritativeGlobalOrEffective | RestrictionScope::None => {
            *target = val;
        }
    }
}

/// Strictly parses `dumpsys device_policy` output across Android 8.0-15 (API 26-35) without false positives:
/// - `is_hisn_device_owner` is true ONLY if `FORTRESS_ADMIN_COMPONENT` appears with exact boundaries
///   inside the `Device Owner:` section (not as a regular Device Admin or Profile Owner).
/// - Supports AOSP `User restrictions:`, `Effective restrictions:`, `Device Owner restrictions:`,
///   `Global restrictions:`, `Local restrictions:`, and `userRestrictions:`.
/// - Resets `current_user_is_primary = true` upon entering `Device Owner:` so an earlier `User 10:`
///   section never suppresses Device Owner global restrictions.
/// - Preserves global Device Owner restrictions if a later `Local restrictions:` block reports `=false`,
///   while still honoring explicit `=false` overrides in `Effective restrictions:` / `Global restrictions:`.
pub fn parse_device_policy_dump(dump: &str) -> DevicePolicyState {
    let mut is_owner = false;
    let mut safe_boot = false;
    let mut add_user = false;
    let mut add_managed_profile = false;
    let mut add_private_profile = false;

    let mut in_device_owner_section = false;
    let mut device_owner_indent: usize = 0;
    let mut restriction_scope = RestrictionScope::None;
    let mut restriction_indent: usize = 0;
    let mut current_user_is_primary = true;

    for raw_line in dump.lines() {
        let trimmed = raw_line.trim();
        if trimmed.is_empty() {
            continue;
        }
        let indent = raw_line.len() - raw_line.trim_start().len();

        // Detect exit from Device Owner section when indentation returns to section header level
        if in_device_owner_section && indent <= device_owner_indent && !trimmed.starts_with("Device Owner:") {
            in_device_owner_section = false;
        }

        // Detect exit from restriction block
        if restriction_scope != RestrictionScope::None && indent <= restriction_indent {
            restriction_scope = RestrictionScope::None;
        }

        if trimmed.starts_with("Device Owner:") {
            in_device_owner_section = true;
            device_owner_indent = indent;
            // Device Owner applies to User 0 / device-wide regardless of any earlier secondary user block.
            current_user_is_primary = true;
            if contains_exact_component(trimmed, FORTRESS_ADMIN_COMPONENT) {
                is_owner = true;
            }
            continue;
        }

        // Track user sections (e.g. "User 0:", "Enabled Device Admins (User 0, ...):", "User 10:")
        if !in_device_owner_section {
            if let Some(idx) = trimmed.find("User ") {
                let after = &trimmed[idx + 5..];
                let digits: String = after.chars().take_while(|c| c.is_ascii_digit()).collect();
                if let Ok(uid) = digits.parse::<u32>() {
                    current_user_is_primary = uid == 0;
                }
            }
        }

        if in_device_owner_section && contains_exact_component(trimmed, FORTRESS_ADMIN_COMPONENT) {
            is_owner = true;
        }

        // Enter restriction block for Device Owner or primary user (User 0)
        let header_scope = if trimmed.starts_with("Local restrictions:") {
            Some(RestrictionScope::LocalAdditiveOnly)
        } else if trimmed.starts_with("User restrictions:")
            || trimmed.starts_with("Effective restrictions:")
            || trimmed.starts_with("Device Owner restrictions:")
            || trimmed.starts_with("Global restrictions:")
            || trimmed.starts_with("userRestrictions:")
        {
            Some(RestrictionScope::AuthoritativeGlobalOrEffective)
        } else {
            None
        };

        if let Some(scope) = header_scope {
            if in_device_owner_section || current_user_is_primary {
                restriction_scope = scope;
                restriction_indent = indent;
            }
            continue;
        }

        if restriction_scope != RestrictionScope::None
            || (in_device_owner_section && current_user_is_primary)
        {
            if let Some(val) = parse_restriction_line(trimmed, "no_safe_boot") {
                apply_restriction_value(&mut safe_boot, val, restriction_scope);
            }
            if let Some(val) = parse_restriction_line(trimmed, "no_add_user") {
                apply_restriction_value(&mut add_user, val, restriction_scope);
            }
            if let Some(val) = parse_restriction_line(trimmed, "no_add_managed_profile") {
                apply_restriction_value(&mut add_managed_profile, val, restriction_scope);
            }
            if let Some(val) = parse_restriction_line(trimmed, "no_add_private_profile") {
                apply_restriction_value(&mut add_private_profile, val, restriction_scope);
            }
        }
    }

    DevicePolicyState {
        is_hisn_device_owner: is_owner,
        safe_boot_disallowed: safe_boot,
        add_user_disallowed: add_user,
        add_managed_profile_disallowed: add_managed_profile,
        add_private_profile_disallowed: add_private_profile,
    }
}

fn read_prop<R: AdbRunner>(runner: &R, serial: &str, prop: &str) -> Result<String, ProvisionError> {
    let out = runner.run(&["-s", serial, "shell", "getprop", prop])?;
    if !out.success() {
        return Err(ProvisionError::CommandFailed {
            command: format!("adb -s {serial} shell getprop {prop}"),
            details: out.stderr.trim().to_string(),
        });
    }
    Ok(out.stdout.trim().to_string())
}

pub fn inspect_device<R: AdbRunner>(
    runner: &R,
    requested_serial: Option<&str>,
) -> Result<DeviceInspection, ProvisionError> {
    let list_out = runner.run(&["devices", "-l"])?;
    if !list_out.success() {
        return Err(ProvisionError::CommandFailed {
            command: "adb devices -l".to_string(),
            details: list_out.stderr.trim().to_string(),
        });
    }

    let devices = parse_adb_devices(&list_out.stdout);
    let device = select_device(&devices, requested_serial)?;

    let sdk_raw = read_prop(runner, &device.serial, "ro.build.version.sdk")?;
    let sdk_int: u32 = sdk_raw.parse().map_err(|_| ProvisionError::CommandFailed {
        command: format!("adb -s {} shell getprop ro.build.version.sdk", device.serial),
        details: format!("unexpected SDK value '{sdk_raw}'"),
    })?;

    let manufacturer = read_prop(runner, &device.serial, "ro.product.manufacturer")?;
    let model = read_prop(runner, &device.serial, "ro.product.model")?;
    let android_release = read_prop(runner, &device.serial, "ro.build.version.release")?;

    let dump_out = runner.run(&["-s", &device.serial, "shell", "dumpsys", "device_policy"])?;
    if !dump_out.success() {
        return Err(ProvisionError::CommandFailed {
            command: format!("adb -s {} shell dumpsys device_policy", device.serial),
            details: format!("{} {}", dump_out.stdout.trim(), dump_out.stderr.trim())
                .trim()
                .to_string(),
        });
    }
    let policy = parse_device_policy_dump(&dump_out.stdout);

    Ok(DeviceInspection {
        serial: device.serial,
        manufacturer,
        model,
        android_release,
        sdk_int,
        api_supported: is_supported_api(sdk_int),
        policy,
    })
}

fn is_adb_install_success(out: &AdbOutput) -> bool {
    if !out.success() {
        return false;
    }
    let combined = format!("{}\n{}", out.stdout, out.stderr);
    let has_error = combined.contains("Failure [")
        || combined.contains("Error:")
        || combined.contains("Exception");
    combined.contains("Success") && !has_error
}

fn is_dpm_set_owner_success(out: &AdbOutput) -> bool {
    if !out.success() {
        return false;
    }
    let combined = format!("{}\n{}", out.stdout, out.stderr);
    let has_error = combined.contains("Exception")
        || combined.contains("Error:")
        || combined.contains("Not allowed to set the device owner");
    let has_success = combined.contains("Success:");
    has_success && !has_error
}

pub fn provision_device<R: AdbRunner>(
    runner: &R,
    requested_serial: Option<&str>,
    apk_path: Option<&str>,
    dry_run: bool,
) -> Result<ProvisionReport, ProvisionError> {
    if let Some(apk) = apk_path {
        validate_apk_path(apk, !dry_run)?;
    }

    let inspection = inspect_device(runner, requested_serial)?;
    if !inspection.api_supported {
        return Err(ProvisionError::UnsupportedApiLevel {
            serial: inspection.serial,
            sdk_int: inspection.sdk_int,
        });
    }

    let mut commands = Vec::new();
    let mut apk_installed = false;

    if let Some(apk) = apk_path {
        let install_cmd = format!("adb -s {} install -r {}", inspection.serial, apk);
        commands.push(install_cmd.clone());
        if !dry_run {
            let out = runner.run(&["-s", &inspection.serial, "install", "-r", apk])?;
            if !is_adb_install_success(&out) {
                let combined = format!("{} {}", out.stdout.trim(), out.stderr.trim())
                    .trim()
                    .to_string();
                return Err(ProvisionError::CommandFailed {
                    command: install_cmd,
                    details: if combined.is_empty() {
                        "adb install did not report Success".to_string()
                    } else {
                        combined
                    },
                });
            }
            apk_installed = true;
        }
    }

    // Idempotent: skip `dpm set-device-owner` if Hisn is already the active Device Owner.
    if !inspection.policy.is_hisn_device_owner {
        let dpm_cmd = format!(
            "adb -s {} shell dpm set-device-owner {}",
            inspection.serial, FORTRESS_ADMIN_COMPONENT
        );
        commands.push(dpm_cmd.clone());

        if !dry_run {
            let out = runner.run(&[
                "-s",
                &inspection.serial,
                "shell",
                "dpm",
                "set-device-owner",
                FORTRESS_ADMIN_COMPONENT,
            ])?;
            if !is_dpm_set_owner_success(&out) {
                let raw_details = format!("{} {}", out.stdout.trim(), out.stderr.trim())
                    .trim()
                    .to_string();
                let partial_note = if apk_installed {
                    " (Note: APK was installed on the device before dpm failed.)"
                } else {
                    ""
                };
                return Err(ProvisionError::CommandFailed {
                    command: dpm_cmd,
                    details: if raw_details.is_empty() {
                        format!(
                            "dpm did not report Success; ensure no accounts or secondary users exist on the device.{partial_note}"
                        )
                    } else {
                        format!("{raw_details}{partial_note}")
                    },
                });
            }
        }
    }

    Ok(ProvisionReport {
        serial: inspection.serial,
        sdk_int: inspection.sdk_int,
        dry_run,
        executed_commands: commands,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;
    use std::collections::HashMap;
    use std::fs;
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicUsize, Ordering};

    static TEMP_APK_SEQ: AtomicUsize = AtomicUsize::new(0);

    struct TempApkFile {
        path: PathBuf,
    }

    impl TempApkFile {
        fn new(bytes: &[u8]) -> Self {
            let seq = TEMP_APK_SEQ.fetch_add(1, Ordering::Relaxed);
            let path = std::env::temp_dir().join(format!(
                "hisn_test_{}_{}.apk",
                std::process::id(),
                seq
            ));
            fs::write(&path, bytes).expect("temp apk write should succeed");
            Self { path }
        }

        fn as_str(&self) -> &str {
            self.path.to_str().expect("temp apk path must be UTF-8")
        }
    }

    impl Drop for TempApkFile {
        fn drop(&mut self) {
            let _ = fs::remove_file(&self.path);
        }
    }

    struct MockAdbRunner {
        responses: HashMap<String, AdbOutput>,
        calls: RefCell<Vec<String>>,
    }

    impl MockAdbRunner {
        fn new(responses: HashMap<String, AdbOutput>) -> Self {
            Self {
                responses,
                calls: RefCell::new(Vec::new()),
            }
        }
    }

    impl AdbRunner for MockAdbRunner {
        fn run(&self, args: &[&str]) -> Result<AdbOutput, ProvisionError> {
            let key = args.join(" ");
            self.calls.borrow_mut().push(key.clone());
            self.responses
                .get(&key)
                .cloned()
                .ok_or_else(|| ProvisionError::CommandFailed {
                    command: key,
                    details: "unexpected mock call".to_string(),
                })
        }
    }

    fn ok(stdout: &str) -> AdbOutput {
        AdbOutput {
            status_code: 0,
            stdout: stdout.to_string(),
            stderr: String::new(),
        }
    }

    fn base_device_responses(serial: &str, sdk: &str, dump: &str) -> HashMap<String, AdbOutput> {
        let mut map = HashMap::new();
        map.insert(
            "devices -l".to_string(),
            ok(&format!("List of devices attached\n{serial} device model:Pixel\n")),
        );
        map.insert(
            format!("-s {serial} shell getprop ro.build.version.sdk"),
            ok(&format!("{sdk}\n")),
        );
        map.insert(
            format!("-s {serial} shell getprop ro.product.manufacturer"),
            ok("Google\n"),
        );
        map.insert(
            format!("-s {serial} shell getprop ro.product.model"),
            ok("Pixel\n"),
        );
        map.insert(
            format!("-s {serial} shell getprop ro.build.version.release"),
            ok("15\n"),
        );
        map.insert(
            format!("-s {serial} shell dumpsys device_policy"),
            ok(dump),
        );
        map
    }

    #[test]
    fn api_range_enforces_26_to_35() {
        assert!(!is_supported_api(25));
        assert!(is_supported_api(26));
        assert!(is_supported_api(29));
        assert!(is_supported_api(35));
        assert!(!is_supported_api(36));
    }

    #[test]
    fn parses_adb_devices_and_handles_no_device_serial_not_found_multiple_and_unauthorized() {
        let raw = "\
List of devices attached
emulator-5554          device product:sdk_gphone model:Pixel_7
R58N12345              unauthorized transport_id:2
";
        let devices = parse_adb_devices(raw);
        assert_eq!(devices.len(), 2);

        assert_eq!(
            select_device(&[], None),
            Err(ProvisionError::NoDeviceConnected)
        );
        assert!(matches!(
            select_device(&devices, Some("MISSING-SERIAL")),
            Err(ProvisionError::SerialNotFound { .. })
        ));
        assert!(matches!(
            select_device(&devices, None),
            Err(ProvisionError::MultipleDevicesRequireSerial(_))
        ));
        assert!(matches!(
            select_device(&devices, Some("R58N12345")),
            Err(ProvisionError::DeviceNotReady { .. })
        ));
        assert_eq!(
            select_device(&devices, Some("emulator-5554")).unwrap().serial,
            "emulator-5554"
        );
    }

    #[test]
    fn dumpsys_parser_handles_aosp_global_restrictions_user10_preceding_and_false_overrides() {
        // User 10 appears BEFORE Device Owner, followed by Global restrictions and an Effective =false override.
        let dump = format!(
            "\
  Enabled Device Admins (User 10, provisioningState: 0):
    {FORTRESS_ADMIN_COMPONENT}:
      User restrictions:
        no_safe_boot
  Device Owner:
    admin=ComponentInfo{{{FORTRESS_ADMIN_COMPONENT}}}
    Global restrictions:
      no_safe_boot
      no_add_user
      no_add_managed_profile
      no_add_private_profile
    Effective restrictions:
      no_safe_boot=false
"
        );
        let parsed = parse_device_policy_dump(&dump);
        assert!(parsed.is_hisn_device_owner);
        assert!(!parsed.safe_boot_disallowed, "Effective =false must override earlier true");
        assert!(parsed.add_user_disallowed);
        assert!(parsed.add_managed_profile_disallowed);
        assert!(parsed.add_private_profile_disallowed);
        assert!(parsed.profile_isolation_enforced(35));
    }

    #[test]
    fn dumpsys_parser_rejects_false_positives_for_regular_admin_or_substring_component() {
        let fake_dump = format!(
            "\
  Enabled Device Admins (User 0, provisioningState: 0):
    {FORTRESS_ADMIN_COMPONENT}:
  Device Owner:
    admin=ComponentInfo{{{FORTRESS_ADMIN_COMPONENT}Extra}}
"
        );
        let parsed = parse_device_policy_dump(&fake_dump);
        assert!(!parsed.is_hisn_device_owner);
    }

    #[test]
    fn parse_dump_preserves_global_restriction_when_local_restrictions_reports_false() {
        let dump = format!(
            "\
  Device Owner:
    admin=ComponentInfo{{{FORTRESS_ADMIN_COMPONENT}}}
    Global restrictions:
      no_safe_boot=true
      no_add_user=true
      no_add_managed_profile=true
  User 0:
    Local restrictions:
      no_safe_boot=false
      no_add_user=false
"
        );
        let parsed = parse_device_policy_dump(&dump);
        assert!(parsed.is_hisn_device_owner);
        assert!(
            parsed.safe_boot_disallowed,
            "Local restrictions=false must not wipe Global/Device Owner restriction"
        );
        assert!(parsed.add_user_disallowed);
        assert!(parsed.add_managed_profile_disallowed);
    }

    #[test]
    fn inspect_device_propagates_dumpsys_failure_instead_of_swallowing() {
        let mut map = base_device_responses("EMU29", "29", "");
        map.insert(
            "-s EMU29 shell dumpsys device_policy".to_string(),
            AdbOutput {
                status_code: 1,
                stdout: String::new(),
                stderr: "service device_policy not found".to_string(),
            },
        );
        let runner = MockAdbRunner::new(map);
        let err = inspect_device(&runner, Some("EMU29")).unwrap_err();
        assert!(matches!(err, ProvisionError::CommandFailed { .. }));
    }

    #[test]
    fn provision_dry_run_executes_no_mutating_adb_commands_and_allows_unbuilt_apk() {
        let map = base_device_responses("EMU29", "29", "Current Device Policy Manager state:\n");
        let runner = MockAdbRunner::new(map);

        let report = provision_device(
            &runner,
            Some("EMU29"),
            Some("nonexistent/hisn-fortress-release.apk"),
            true,
        )
        .expect("dry-run should succeed without requiring APK on disk");

        assert!(report.dry_run);
        assert_eq!(report.executed_commands.len(), 2);
        let calls = runner.calls.borrow();
        assert!(!calls.iter().any(|c| c.contains("install")));
        assert!(!calls.iter().any(|c| c.contains("dpm set-device-owner")));
        assert!(!calls.iter().any(|c| c.contains("pm grant")));
    }

    #[test]
    fn provision_real_run_sets_device_owner_without_pm_grant_and_is_idempotent() {
        // 1. Fresh device: sets Device Owner (no WRITE_SECURE_SETTINGS pm grant required)
        let mut map = base_device_responses("EMU29", "29", "Current Device Policy Manager state:\n");
        map.insert(
            format!("-s EMU29 shell dpm set-device-owner {FORTRESS_ADMIN_COMPONENT}"),
            ok(&format!("Success: Device owner set to package {FORTRESS_ADMIN_COMPONENT}\n")),
        );
        let runner = MockAdbRunner::new(map);
        let report = provision_device(&runner, Some("EMU29"), None, false).unwrap();
        assert_eq!(report.executed_commands.len(), 1);
        let calls = runner.calls.borrow();
        assert!(calls.iter().any(|c| c.contains("dpm set-device-owner")));
        assert!(!calls.iter().any(|c| c.contains("pm grant")));

        // 2. Already Device Owner without --apk: idempotent re-run executes 0 mutating commands
        let owned_dump = format!("  Device Owner:\n    admin=ComponentInfo{{{FORTRESS_ADMIN_COMPONENT}}}\n");
        let map2 = base_device_responses("EMU29", "29", &owned_dump);
        let runner2 = MockAdbRunner::new(map2);
        let report2 = provision_device(&runner2, Some("EMU29"), None, false).unwrap();
        assert_eq!(report2.executed_commands.len(), 0);
        assert!(!runner2.calls.borrow().iter().any(|c| c.contains("dpm set-device-owner")));
    }

    #[test]
    fn provision_detects_adb_install_failure_and_partial_dpm_failure_with_real_apk_file() {
        let tmp_apk = TempApkFile::new(b"PK\x03\x04");
        let apk_str = tmp_apk.as_str();

        // 1. adb install fails with exit code 0 + Failure [...]
        let mut map = base_device_responses("EMU29", "29", "Current Device Policy Manager state:\n");
        map.insert(
            format!("-s EMU29 install -r {apk_str}"),
            ok("Performing Streamed Install\nFailure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]\n"),
        );
        let runner = MockAdbRunner::new(map);
        let err = provision_device(&runner, Some("EMU29"), Some(apk_str), false).unwrap_err();
        assert!(matches!(err, ProvisionError::CommandFailed { .. }));

        // 2. adb install succeeds, then dpm fails -> error clarifies APK was already installed
        let mut map2 = base_device_responses("EMU29", "29", "Current Device Policy Manager state:\n");
        map2.insert(format!("-s EMU29 install -r {apk_str}"), ok("Success\n"));
        map2.insert(
            format!("-s EMU29 shell dpm set-device-owner {FORTRESS_ADMIN_COMPONENT}"),
            ok("java.lang.IllegalStateException: accounts present\n"),
        );
        let runner2 = MockAdbRunner::new(map2);
        let err2 = provision_device(&runner2, Some("EMU29"), Some(apk_str), false).unwrap_err();
        match err2 {
            ProvisionError::CommandFailed { details, .. } => {
                assert!(details.contains("APK was installed"));
            }
            other => panic!("expected CommandFailed, got {other:?}"),
        }
    }

    #[test]
    fn validate_apk_path_checks_extension_prefix_and_existence_when_required() {
        assert!(matches!(
            validate_apk_path("   ", false),
            Err(ProvisionError::InvalidArguments(_))
        ));
        assert!(matches!(
            validate_apk_path("-t.apk", false),
            Err(ProvisionError::InvalidArguments(_))
        ));
        assert!(matches!(
            validate_apk_path("app.zip", false),
            Err(ProvisionError::InvalidArguments(_))
        ));
        assert!(matches!(
            validate_apk_path("definitely_missing_hisn.apk", true),
            Err(ProvisionError::InvalidArguments(_))
        ));
    }
}
