use std::fmt;
use std::path::Path;
use std::process::Command;

pub const MIN_SUPPORTED_API: u32 = 26;
pub const MAX_SUPPORTED_API: u32 = 35;
pub const FORTRESS_PACKAGE: &str = "org.hisn.app.fortress";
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
            .ok_or(ProvisionError::NoDeviceConnected)?,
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

fn line_enforces_restriction(trimmed: &str, key: &str) -> bool {
    if trimmed == key {
        return true;
    }
    if let Some(rest) = trimmed.strip_prefix(key) {
        let rest = rest.trim_start();
        if rest.is_empty() {
            return true;
        }
        if let Some(val) = rest.strip_prefix('=') {
            return val.trim().eq_ignore_ascii_case("true");
        }
        if let Some(val) = rest.strip_prefix(':') {
            return val.trim().eq_ignore_ascii_case("true");
        }
    }
    false
}

/// Strictly parses `dumpsys device_policy` output without false positives:
/// - `is_hisn_device_owner` is true ONLY if `FORTRESS_ADMIN_COMPONENT` appears in the `Device Owner:` section
///   (not merely as a regular Device Admin or Profile Owner).
/// - User restrictions are matched ONLY within User 0 / Device Owner restriction sections and never when `=false`.
pub fn parse_device_policy_dump(dump: &str) -> DevicePolicyState {
    let mut is_owner = false;
    let mut safe_boot = false;
    let mut add_user = false;
    let mut add_managed_profile = false;
    let mut add_private_profile = false;

    let mut in_device_owner_section = false;
    let mut device_owner_indent: usize = 0;
    let mut in_restriction_block = false;
    let mut restriction_indent: usize = 0;
    let mut current_user_is_primary = true;

    for raw_line in dump.lines() {
        let trimmed = raw_line.trim();
        if trimmed.is_empty() {
            continue;
        }
        let indent = raw_line.len() - raw_line.trim_start().len();

        // Track user sections (e.g. "User 0:", "Enabled Device Admins (User 0, ...):", "User 10:")
        if let Some(idx) = trimmed.find("User ") {
            let after = &trimmed[idx + 5..];
            let digits: String = after.chars().take_while(|c| c.is_ascii_digit()).collect();
            if let Ok(uid) = digits.parse::<u32>() {
                current_user_is_primary = uid == 0;
            }
        }

        // Detect exit from Device Owner section when indentation returns to section header level
        if in_device_owner_section && indent <= device_owner_indent && !trimmed.starts_with("Device Owner:") {
            in_device_owner_section = false;
        }

        // Detect exit from restriction block
        if in_restriction_block && indent <= restriction_indent {
            in_restriction_block = false;
        }

        if trimmed.starts_with("Device Owner:") {
            in_device_owner_section = true;
            device_owner_indent = indent;
            if trimmed.contains(FORTRESS_ADMIN_COMPONENT) {
                is_owner = true;
            }
            continue;
        }

        if in_device_owner_section && trimmed.contains(FORTRESS_ADMIN_COMPONENT) {
            is_owner = true;
        }

        // Enter restriction block for Device Owner or primary user (User 0)
        let is_restriction_header = trimmed.starts_with("User restrictions:")
            || trimmed.starts_with("Effective restrictions:")
            || trimmed.starts_with("Device Owner restrictions:")
            || trimmed.starts_with("userRestrictions:");

        if is_restriction_header && (in_device_owner_section || current_user_is_primary) {
            in_restriction_block = true;
            restriction_indent = indent;
            continue;
        }

        if in_restriction_block || (in_device_owner_section && current_user_is_primary) {
            if line_enforces_restriction(trimmed, "no_safe_boot") {
                safe_boot = true;
            }
            if line_enforces_restriction(trimmed, "no_add_user") {
                add_user = true;
            }
            if line_enforces_restriction(trimmed, "no_add_managed_profile") {
                add_managed_profile = true;
            }
            if line_enforces_restriction(trimmed, "no_add_private_profile") {
                add_private_profile = true;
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
        validate_apk_path(apk, false)?;
    }

    let inspection = inspect_device(runner, requested_serial)?;
    if !inspection.api_supported {
        return Err(ProvisionError::UnsupportedApiLevel {
            serial: inspection.serial,
            sdk_int: inspection.sdk_int,
        });
    }

    let mut commands = Vec::new();

    if let Some(apk) = apk_path {
        let install_cmd = format!("adb -s {} install -r {}", inspection.serial, apk);
        commands.push(install_cmd.clone());
        if !dry_run {
            let out = runner.run(&["-s", &inspection.serial, "install", "-r", apk])?;
            let combined = format!("{} {}", out.stdout.trim(), out.stderr.trim())
                .trim()
                .to_string();
            if !out.success() || combined.contains("Failure [") {
                return Err(ProvisionError::CommandFailed {
                    command: install_cmd,
                    details: combined,
                });
            }
        }
    }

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
            let details = format!("{} {}", out.stdout.trim(), out.stderr.trim())
                .trim()
                .to_string();
            return Err(ProvisionError::CommandFailed {
                command: dpm_cmd,
                details: if details.is_empty() {
                    "dpm did not report Success; ensure no accounts or secondary users exist on the device.".to_string()
                } else {
                    details
                },
            });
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

    fn fail(stderr: &str) -> AdbOutput {
        AdbOutput {
            status_code: 1,
            stdout: String::new(),
            stderr: stderr.to_string(),
        }
    }

    #[test]
    fn api_range_enforces_26_to_35() {
        assert!(!is_supported_api(25));
        assert!(is_supported_api(26));
        assert!(is_supported_api(29));
        assert!(is_supported_api(33));
        assert!(is_supported_api(35));
        assert!(!is_supported_api(36));
    }

    #[test]
    fn parses_adb_devices_and_handles_no_device_multiple_and_unauthorized() {
        assert_eq!(
            select_device(&[], None).unwrap_err(),
            ProvisionError::NoDeviceConnected
        );

        let sample = "\
List of devices attached
emulator-5554          device product:sdk_gphone64 model:Pixel_8 transport_id:1
R58M12345AB            unauthorized transport_id:2
";
        let devices = parse_adb_devices(sample);
        assert_eq!(devices.len(), 2);
        assert!(matches!(
            select_device(&devices, None).unwrap_err(),
            ProvisionError::MultipleDevicesRequireSerial(_)
        ));
        assert!(matches!(
            select_device(&devices, Some("R58M12345AB")).unwrap_err(),
            ProvisionError::DeviceNotReady { .. }
        ));
    }

    #[test]
    fn dumpsys_parser_rejects_false_positives_for_regular_admin_or_false_flags() {
        let regular_admin_dump = format!(
            "\
Current Device Policy Manager state:
  Enabled Device Admins (User 0, provisioningState: 0):
    {FORTRESS_ADMIN_COMPONENT}:
      policies=0
  Device Owner:
    (none)
  User 0:
    User restrictions:
      no_safe_boot=false
      no_add_user
  User 10:
    User restrictions:
      no_safe_boot
      no_add_managed_profile
"
        );

        let parsed = parse_device_policy_dump(&regular_admin_dump);
        assert!(!parsed.is_hisn_device_owner);
        assert!(!parsed.safe_boot_disallowed);
        assert!(parsed.add_user_disallowed);
        assert!(!parsed.add_managed_profile_disallowed);
        assert!(!parsed.profile_isolation_enforced(29));
    }

    #[test]
    fn inspects_android_15_device_with_full_fortress_policies() {
        let mut responses = HashMap::new();
        responses.insert(
            "devices -l".to_string(),
            ok("List of devices attached\nSER123 device model:Pixel_9\n"),
        );
        responses.insert("-s SER123 shell getprop ro.build.version.sdk".to_string(), ok("35\n"));
        responses.insert("-s SER123 shell getprop ro.product.manufacturer".to_string(), ok("Google\n"));
        responses.insert("-s SER123 shell getprop ro.product.model".to_string(), ok("Pixel 9\n"));
        responses.insert("-s SER123 shell getprop ro.build.version.release".to_string(), ok("15\n"));
        responses.insert(
            "-s SER123 shell dumpsys device_policy".to_string(),
            ok(&format!(
                "\
Current Device Policy Manager state:
  Device Owner:
    admin=ComponentInfo{{{FORTRESS_ADMIN_COMPONENT}}}
    User restrictions:
      no_safe_boot
      no_add_user
      no_add_managed_profile
      no_add_private_profile
"
            )),
        );

        let runner = MockAdbRunner::new(responses);
        let report = inspect_device(&runner, None).expect("inspection should succeed");

        assert_eq!(report.sdk_int, 35);
        assert!(report.api_supported);
        assert!(report.policy.is_hisn_device_owner);
        assert!(report.policy.safe_boot_disallowed);
        assert!(report.policy.profile_isolation_enforced(35));
    }

    #[test]
    fn inspect_device_propagates_dumpsys_failure_instead_of_swallowing() {
        let mut responses = HashMap::new();
        responses.insert("devices -l".to_string(), ok("List of devices attached\nDEV1 device\n"));
        responses.insert("-s DEV1 shell getprop ro.build.version.sdk".to_string(), ok("29\n"));
        responses.insert("-s DEV1 shell getprop ro.product.manufacturer".to_string(), ok("Google\n"));
        responses.insert("-s DEV1 shell getprop ro.product.model".to_string(), ok("Pixel\n"));
        responses.insert("-s DEV1 shell getprop ro.build.version.release".to_string(), ok("10\n"));
        responses.insert("-s DEV1 shell dumpsys device_policy".to_string(), fail("error: device offline"));

        let runner = MockAdbRunner::new(responses);
        let err = inspect_device(&runner, None).unwrap_err();
        assert!(matches!(err, ProvisionError::CommandFailed { .. }));
    }

    #[test]
    fn provision_detects_silent_dpm_failure_with_exit_code_zero() {
        let mut responses = HashMap::new();
        responses.insert("devices -l".to_string(), ok("List of devices attached\nDEV26 device\n"));
        responses.insert("-s DEV26 shell getprop ro.build.version.sdk".to_string(), ok("26\n"));
        responses.insert("-s DEV26 shell getprop ro.product.manufacturer".to_string(), ok("Samsung\n"));
        responses.insert("-s DEV26 shell getprop ro.product.model".to_string(), ok("S8\n"));
        responses.insert("-s DEV26 shell getprop ro.build.version.release".to_string(), ok("8.0.0\n"));
        responses.insert("-s DEV26 shell dumpsys device_policy".to_string(), ok(""));
        responses.insert(
            format!("-s DEV26 shell dpm set-device-owner {FORTRESS_ADMIN_COMPONENT}"),
            ok("java.lang.IllegalStateException: Not allowed to set the device owner because there are already some accounts on the device"),
        );

        let runner = MockAdbRunner::new(responses);
        let err = provision_device(&runner, None, None, false).unwrap_err();
        assert!(matches!(err, ProvisionError::CommandFailed { .. }));
    }

    #[test]
    fn provision_real_run_succeeds_when_dpm_reports_success() {
        let mut responses = HashMap::new();
        responses.insert("devices -l".to_string(), ok("List of devices attached\nDEV29 device\n"));
        responses.insert("-s DEV29 shell getprop ro.build.version.sdk".to_string(), ok("29\n"));
        responses.insert("-s DEV29 shell getprop ro.product.manufacturer".to_string(), ok("Google\n"));
        responses.insert("-s DEV29 shell getprop ro.product.model".to_string(), ok("Pixel\n"));
        responses.insert("-s DEV29 shell getprop ro.build.version.release".to_string(), ok("10\n"));
        responses.insert("-s DEV29 shell dumpsys device_policy".to_string(), ok(""));
        responses.insert(
            "-s DEV29 install -r app-fortress-debug.apk".to_string(),
            ok("Success\n"),
        );
        responses.insert(
            format!("-s DEV29 shell dpm set-device-owner {FORTRESS_ADMIN_COMPONENT}"),
            ok(&format!(
                "Success: Device owner set to package ComponentInfo{{{FORTRESS_ADMIN_COMPONENT}}}\n"
            )),
        );

        let runner = MockAdbRunner::new(responses);
        let report = provision_device(&runner, None, Some("app-fortress-debug.apk"), false)
            .expect("provision should succeed");
        assert!(!report.dry_run);
        assert_eq!(report.executed_commands.len(), 2);
    }

    #[test]
    fn provision_rejects_non_apk_extension() {
        let runner = MockAdbRunner::new(HashMap::new());
        let err = provision_device(&runner, None, Some("malicious.txt"), true).unwrap_err();
        assert!(matches!(err, ProvisionError::InvalidArguments(_)));
    }
}
