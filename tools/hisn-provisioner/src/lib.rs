use std::fmt;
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
pub struct DeviceInspection {
    pub serial: String,
    pub manufacturer: String,
    pub model: String,
    pub android_release: String,
    pub sdk_int: u32,
    pub api_supported: bool,
    pub is_hisn_device_owner: bool,
    pub safe_boot_disallowed: bool,
    pub private_profile_disallowed: bool,
    pub managed_profile_or_user_disallowed: bool,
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

pub fn parse_device_policy_dump(dump: &str) -> (bool, bool, bool, bool) {
    let is_owner = dump.contains(FORTRESS_ADMIN_COMPONENT) || dump.contains(FORTRESS_PACKAGE);
    let safe_boot_disallowed = dump.contains("no_safe_boot");
    let private_profile_disallowed = dump.contains("no_add_private_profile");
    let managed_or_user_disallowed =
        dump.contains("no_add_managed_profile") || dump.contains("no_add_user");
    (
        is_owner,
        safe_boot_disallowed,
        private_profile_disallowed,
        managed_or_user_disallowed,
    )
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
    let (is_owner, safe_boot_disallowed, private_profile_disallowed, managed_or_user_disallowed) =
        if dump_out.success() {
            parse_device_policy_dump(&dump_out.stdout)
        } else {
            (false, false, false, false)
        };

    Ok(DeviceInspection {
        serial: device.serial,
        manufacturer,
        model,
        android_release,
        sdk_int,
        api_supported: is_supported_api(sdk_int),
        is_hisn_device_owner: is_owner,
        safe_boot_disallowed,
        private_profile_disallowed,
        managed_profile_or_user_disallowed: managed_or_user_disallowed,
    })
}

pub fn provision_device<R: AdbRunner>(
    runner: &R,
    requested_serial: Option<&str>,
    apk_path: Option<&str>,
    dry_run: bool,
) -> Result<ProvisionReport, ProvisionError> {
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
            if !out.success() {
                return Err(ProvisionError::CommandFailed {
                    command: install_cmd,
                    details: format!("{} {}", out.stdout.trim(), out.stderr.trim())
                        .trim()
                        .to_string(),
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
        if !out.success() {
            return Err(ProvisionError::CommandFailed {
                command: dpm_cmd,
                details: format!("{} {}", out.stdout.trim(), out.stderr.trim())
                    .trim()
                    .to_string(),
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
    fn parses_adb_devices_and_handles_unauthorized() {
        let sample = "\
List of devices attached
emulator-5554          device product:sdk_gphone64 model:Pixel_8 transport_id:1
R58M12345AB            unauthorized transport_id:2
";
        let devices = parse_adb_devices(sample);
        assert_eq!(devices.len(), 2);
        assert_eq!(devices[0].serial, "emulator-5554");
        assert_eq!(devices[0].model.as_deref(), Some("Pixel_8"));
        assert_eq!(devices[1].state, "unauthorized");

        let err = select_device(&devices, Some("R58M12345AB")).unwrap_err();
        assert!(matches!(err, ProvisionError::DeviceNotReady { .. }));
    }

    #[test]
    fn inspects_android_15_device_with_safe_boot_and_private_space_locked() {
        let mut responses = HashMap::new();
        responses.insert(
            "devices -l".to_string(),
            ok("List of devices attached\nSER123 device model:Pixel_9\n"),
        );
        responses.insert("-s SER123 shell getprop ro.build.version.sdk".to_string(), ok("35\n"));
        responses.insert(
            "-s SER123 shell getprop ro.product.manufacturer".to_string(),
            ok("Google\n"),
        );
        responses.insert(
            "-s SER123 shell getprop ro.product.model".to_string(),
            ok("Pixel 9\n"),
        );
        responses.insert(
            "-s SER123 shell getprop ro.build.version.release".to_string(),
            ok("15\n"),
        );
        responses.insert(
            "-s SER123 shell dumpsys device_policy".to_string(),
            ok(&format!(
                "Device Owner: admin={FORTRESS_ADMIN_COMPONENT}\n  no_safe_boot\n  no_add_private_profile\n"
            )),
        );

        let runner = MockAdbRunner::new(responses);
        let report = inspect_device(&runner, None).expect("inspection should succeed");

        assert_eq!(report.sdk_int, 35);
        assert!(report.api_supported);
        assert!(report.is_hisn_device_owner);
        assert!(report.safe_boot_disallowed);
        assert!(report.private_profile_disallowed);
    }

    #[test]
    fn provision_rejects_unsupported_api_25() {
        let mut responses = HashMap::new();
        responses.insert(
            "devices -l".to_string(),
            ok("List of devices attached\nOLD25 device model:OldPhone\n"),
        );
        responses.insert("-s OLD25 shell getprop ro.build.version.sdk".to_string(), ok("25\n"));
        responses.insert(
            "-s OLD25 shell getprop ro.product.manufacturer".to_string(),
            ok("Legacy\n"),
        );
        responses.insert(
            "-s OLD25 shell getprop ro.product.model".to_string(),
            ok("OldPhone\n"),
        );
        responses.insert(
            "-s OLD25 shell getprop ro.build.version.release".to_string(),
            ok("7.1.1\n"),
        );
        responses.insert("-s OLD25 shell dumpsys device_policy".to_string(), ok(""));

        let runner = MockAdbRunner::new(responses);
        let err = provision_device(&runner, None, None, false).unwrap_err();
        assert_eq!(
            err,
            ProvisionError::UnsupportedApiLevel {
                serial: "OLD25".to_string(),
                sdk_int: 25
            }
        );
    }

    #[test]
    fn provision_dry_run_plans_install_and_device_owner_without_mutating() {
        let mut responses = HashMap::new();
        responses.insert(
            "devices -l".to_string(),
            ok("List of devices attached\nDEV26 device model:Galaxy\n"),
        );
        responses.insert("-s DEV26 shell getprop ro.build.version.sdk".to_string(), ok("26\n"));
        responses.insert(
            "-s DEV26 shell getprop ro.product.manufacturer".to_string(),
            ok("Samsung\n"),
        );
        responses.insert(
            "-s DEV26 shell getprop ro.product.model".to_string(),
            ok("Galaxy S8\n"),
        );
        responses.insert(
            "-s DEV26 shell getprop ro.build.version.release".to_string(),
            ok("8.0.0\n"),
        );
        responses.insert("-s DEV26 shell dumpsys device_policy".to_string(), ok(""));

        let runner = MockAdbRunner::new(responses);
        let report = provision_device(&runner, None, Some("app-fortress-debug.apk"), true)
            .expect("dry run should succeed");

        assert!(report.dry_run);
        assert_eq!(report.executed_commands.len(), 2);
        assert!(report.executed_commands[0].contains("install -r app-fortress-debug.apk"));
        assert!(report.executed_commands[1].contains("dpm set-device-owner"));
        assert!(!runner
            .calls
            .borrow()
            .iter()
            .any(|call| call.contains("set-device-owner")));
    }
}
