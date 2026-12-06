use hisn_provisioner::{
    inspect_device, provision_device, validate_apk_path, AdbRunner, ProvisionError,
    SystemAdbRunner, MAX_SUPPORTED_API, MIN_SUPPORTED_API,
};
use std::env;
use std::process::ExitCode;

#[derive(Debug, Default, PartialEq, Eq)]
struct ParsedFlags {
    serial: Option<String>,
    apk: Option<String>,
    dry_run: bool,
}

fn print_usage() {
    println!(
        "Hisn Provisioner CLI v{} (Android API {}-{})",
        env!("CARGO_PKG_VERSION"),
        MIN_SUPPORTED_API,
        MAX_SUPPORTED_API
    );
    println!();
    println!("USAGE:");
    println!("  hisn-provisioner doctor [--serial <id>]");
    println!("  hisn-provisioner provision [--serial <id>] [--apk <path>] [--dry-run]");
    println!("  hisn-provisioner verify [--serial <id>]");
    println!("  hisn-provisioner --help | --version");
}

fn parse_flags(
    args: &[String],
    allow_apk: bool,
    allow_dry_run: bool,
) -> Result<ParsedFlags, ProvisionError> {
    let mut parsed = ParsedFlags::default();
    let mut i = 0;

    while i < args.len() {
        match args[i].as_str() {
            "--serial" => {
                if parsed.serial.is_some() {
                    return Err(ProvisionError::InvalidArguments(
                        "Duplicate flag: --serial".to_string(),
                    ));
                }
                let val = args.get(i + 1).ok_or_else(|| {
                    ProvisionError::InvalidArguments("Missing value for --serial".to_string())
                })?;
                if val.trim().is_empty() || val.trim_start().starts_with('-') {
                    return Err(ProvisionError::InvalidArguments(format!(
                        "Invalid value '{val}' for --serial"
                    )));
                }
                parsed.serial = Some(val.trim().to_string());
                i += 2;
            }
            "--apk" if allow_apk => {
                if parsed.apk.is_some() {
                    return Err(ProvisionError::InvalidArguments(
                        "Duplicate flag: --apk".to_string(),
                    ));
                }
                let val = args.get(i + 1).ok_or_else(|| {
                    ProvisionError::InvalidArguments("Missing value for --apk".to_string())
                })?;
                if val.trim().is_empty() || val.trim_start().starts_with('-') {
                    return Err(ProvisionError::InvalidArguments(format!(
                        "Invalid value '{val}' for --apk (use ./{file} if filename starts with '-')",
                        file = val.trim()
                    )));
                }
                parsed.apk = Some(val.clone());
                i += 2;
            }
            "--dry-run" if allow_dry_run => {
                if parsed.dry_run {
                    return Err(ProvisionError::InvalidArguments(
                        "Duplicate flag: --dry-run".to_string(),
                    ));
                }
                parsed.dry_run = true;
                i += 1;
            }
            unknown => {
                return Err(ProvisionError::InvalidArguments(format!(
                    "Unknown or unexpected argument '{unknown}'. Run 'hisn-provisioner --help'."
                )));
            }
        }
    }

    Ok(parsed)
}

fn run_cli_with_runner<R: AdbRunner>(
    args: &[String],
    runner: &R,
    require_apk_exists: bool,
) -> Result<(), ProvisionError> {
    let Some(cmd) = args.first().map(String::as_str) else {
        print_usage();
        return Ok(());
    };

    match cmd {
        "--help" | "-h" | "help" => {
            print_usage();
            Ok(())
        }
        "--version" | "-V" => {
            println!("hisn-provisioner {}", env!("CARGO_PKG_VERSION"));
            Ok(())
        }
        "doctor" => {
            let flags = parse_flags(&args[1..], false, false)?;
            let ver = runner.run(&["version"])?;
            if !ver.success() {
                return Err(ProvisionError::CommandFailed {
                    command: "adb version".to_string(),
                    details: format!("{} {}", ver.stdout.trim(), ver.stderr.trim())
                        .trim()
                        .to_string(),
                });
            }
            if let Some(first_line) = ver.stdout.lines().next() {
                println!("ADB: {first_line}");
            }
            let report = inspect_device(runner, flags.serial.as_deref())?;
            println!("Device: {} {} ({})", report.manufacturer, report.model, report.serial);
            println!(
                "Android: {} (API {}) — {}",
                report.android_release,
                report.sdk_int,
                if report.api_supported { "SUPPORTED" } else { "UNSUPPORTED" }
            );
            println!(
                "Hisn Device Owner: {}",
                if report.policy.is_hisn_device_owner { "ACTIVE" } else { "NOT ACTIVE" }
            );
            println!(
                "DISALLOW_SAFE_BOOT: {}",
                if report.policy.safe_boot_disallowed { "ENFORCED" } else { "NOT ENFORCED" }
            );
            println!(
                "Profile Isolation (API {}): {}",
                report.sdk_int,
                if report.policy.profile_isolation_enforced(report.sdk_int) {
                    "ENFORCED"
                } else {
                    "NOT ENFORCED"
                }
            );
            Ok(())
        }
        "provision" => {
            let flags = parse_flags(&args[1..], true, true)?;
            if let Some(apk) = flags.apk.as_deref() {
                // Only require APK existence on disk during real execution (not --dry-run).
                validate_apk_path(apk, require_apk_exists && !flags.dry_run)?;
            }
            let report = provision_device(
                runner,
                flags.serial.as_deref(),
                flags.apk.as_deref(),
                flags.dry_run,
            )?;
            println!(
                "{} for device {} (API {}):",
                if report.dry_run { "Dry-run plan" } else { "Provisioned" },
                report.serial,
                report.sdk_int
            );
            for cmd in report.executed_commands {
                println!("  -> {cmd}");
            }
            Ok(())
        }
        "verify" => {
            let flags = parse_flags(&args[1..], false, false)?;
            let report = inspect_device(runner, flags.serial.as_deref())?;
            let isolation_ok = report.policy.profile_isolation_enforced(report.sdk_int);
            if report.api_supported
                && report.policy.is_hisn_device_owner
                && report.policy.safe_boot_disallowed
                && isolation_ok
            {
                println!(
                    "PASS: Fortress Device Owner, Safe Boot lock, and profile isolation are active on {}.",
                    report.serial
                );
                Ok(())
            } else {
                Err(ProvisionError::CommandFailed {
                    command: "verify".to_string(),
                    details: format!(
                        "api_supported={}, device_owner={}, safe_boot_locked={}, profile_isolation={}",
                        report.api_supported,
                        report.policy.is_hisn_device_owner,
                        report.policy.safe_boot_disallowed,
                        isolation_ok
                    ),
                })
            }
        }
        other => Err(ProvisionError::InvalidArguments(format!(
            "Unknown subcommand '{other}'. Run 'hisn-provisioner --help'."
        ))),
    }
}

fn main() -> ExitCode {
    let args: Vec<String> = env::args().skip(1).collect();
    let runner = SystemAdbRunner::new();
    match run_cli_with_runner(&args, &runner, true) {
        Ok(()) => ExitCode::SUCCESS,
        Err(err) => {
            eprintln!("Error: {err}");
            ExitCode::FAILURE
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use hisn_provisioner::{AdbOutput, FORTRESS_ADMIN_COMPONENT};
    use std::collections::HashMap;

    struct StubRunner(HashMap<String, AdbOutput>);

    impl AdbRunner for StubRunner {
        fn run(&self, args: &[&str]) -> Result<AdbOutput, ProvisionError> {
            let key = args.join(" ");
            self.0
                .get(&key)
                .cloned()
                .ok_or_else(|| ProvisionError::CommandFailed {
                    command: key,
                    details: "unexpected stub call".to_string(),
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

    fn s(items: &[&str]) -> Vec<String> {
        items.iter().map(|v| (*v).to_string()).collect()
    }

    #[test]
    fn rejects_unknown_flag_typo_like_dryrun_and_blank_flag_values() {
        let runner = StubRunner(HashMap::new());
        let err = run_cli_with_runner(&s(&["provision", "--dryrun"]), &runner, false).unwrap_err();
        assert!(matches!(err, ProvisionError::InvalidArguments(_)));

        let blank_serial = run_cli_with_runner(&s(&["doctor", "--serial", "   "]), &runner, false)
            .unwrap_err();
        assert!(matches!(blank_serial, ProvisionError::InvalidArguments(_)));

        let blank_apk = run_cli_with_runner(&s(&["provision", "--apk", ""]), &runner, false)
            .unwrap_err();
        assert!(matches!(blank_apk, ProvisionError::InvalidArguments(_)));
    }

    #[test]
    fn rejects_flag_as_value_and_duplicate_flags() {
        let runner = StubRunner(HashMap::new());
        let err1 = run_cli_with_runner(&s(&["provision", "--serial", "--dry-run"]), &runner, false)
            .unwrap_err();
        assert!(matches!(err1, ProvisionError::InvalidArguments(_)));

        let err2 = run_cli_with_runner(
            &s(&["doctor", "--serial", "A", "--serial", "B"]),
            &runner,
            false,
        )
        .unwrap_err();
        assert!(matches!(err2, ProvisionError::InvalidArguments(_)));

        let injected_apk = run_cli_with_runner(
            &s(&["provision", "--apk", "-t.apk"]),
            &runner,
            false,
        )
        .unwrap_err();
        assert!(matches!(injected_apk, ProvisionError::InvalidArguments(_)));

        let spaced_injected_apk = run_cli_with_runner(
            &s(&["provision", "--apk", "  --grant-runtime-permissions.apk"]),
            &runner,
            false,
        )
        .unwrap_err();
        assert!(matches!(spaced_injected_apk, ProvisionError::InvalidArguments(_)));
    }

    #[test]
    fn doctor_fails_when_adb_version_returns_nonzero_exit_code() {
        let mut map = HashMap::new();
        map.insert(
            "version".to_string(),
            AdbOutput {
                status_code: 1,
                stdout: String::new(),
                stderr: "adb broken".to_string(),
            },
        );
        let runner = StubRunner(map);
        let err = run_cli_with_runner(&s(&["doctor"]), &runner, true).unwrap_err();
        assert!(matches!(err, ProvisionError::CommandFailed { .. }));
    }

    #[test]
    fn provision_dry_run_allows_nonexistent_apk_even_when_require_apk_exists_is_true() {
        let mut map = HashMap::new();
        map.insert("devices -l".to_string(), ok("List of devices attached\nP29 device\n"));
        map.insert("-s P29 shell getprop ro.build.version.sdk".to_string(), ok("29\n"));
        map.insert("-s P29 shell getprop ro.product.manufacturer".to_string(), ok("Google\n"));
        map.insert("-s P29 shell getprop ro.product.model".to_string(), ok("Pixel\n"));
        map.insert("-s P29 shell getprop ro.build.version.release".to_string(), ok("10\n"));
        map.insert("-s P29 shell dumpsys device_policy".to_string(), ok("Current state:\n"));
        let runner = StubRunner(map);

        run_cli_with_runner(
            &s(&["provision", "--apk", "unbuilt/fortress.apk", "--dry-run"]),
            &runner,
            true,
        )
        .expect("dry-run should preview plan without requiring APK file on disk");
    }

    #[test]
    fn verify_passes_only_when_all_policies_are_enforced_for_api_35() {
        let mut map = HashMap::new();
        map.insert("devices -l".to_string(), ok("List of devices attached\nP35 device\n"));
        map.insert("-s P35 shell getprop ro.build.version.sdk".to_string(), ok("35\n"));
        map.insert("-s P35 shell getprop ro.product.manufacturer".to_string(), ok("Google\n"));
        map.insert("-s P35 shell getprop ro.product.model".to_string(), ok("Pixel 9\n"));
        map.insert("-s P35 shell getprop ro.build.version.release".to_string(), ok("15\n"));
        map.insert(
            "-s P35 shell dumpsys device_policy".to_string(),
            ok(&format!(
                "  Device Owner:\n    admin=ComponentInfo{{{FORTRESS_ADMIN_COMPONENT}}}\n    Global restrictions:\n      no_safe_boot\n      no_add_user\n      no_add_managed_profile\n      no_add_private_profile\n"
            )),
        );

        let runner = StubRunner(map);
        run_cli_with_runner(&s(&["verify"]), &runner, false)
            .expect("verify should pass on fully locked API 35");
    }

    #[test]
    fn verify_fails_on_api_35_when_managed_or_private_profile_restriction_is_missing() {
        let mut map = HashMap::new();
        map.insert("devices -l".to_string(), ok("List of devices attached\nP35 device\n"));
        map.insert("-s P35 shell getprop ro.build.version.sdk".to_string(), ok("35\n"));
        map.insert("-s P35 shell getprop ro.product.manufacturer".to_string(), ok("Google\n"));
        map.insert("-s P35 shell getprop ro.product.model".to_string(), ok("Pixel 9\n"));
        map.insert("-s P35 shell getprop ro.build.version.release".to_string(), ok("15\n"));
        map.insert(
            "-s P35 shell dumpsys device_policy".to_string(),
            ok(&format!(
                "  Device Owner:\n    admin=ComponentInfo{{{FORTRESS_ADMIN_COMPONENT}}}\n    Global restrictions:\n      no_safe_boot\n      no_add_user\n      no_add_managed_profile\n"
            )),
        );

        let runner = StubRunner(map);
        let err = run_cli_with_runner(&s(&["verify"]), &runner, false).unwrap_err();
        assert!(matches!(err, ProvisionError::CommandFailed { .. }));
    }
}
