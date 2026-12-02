use hisn_provisioner::{
    inspect_device, provision_device, AdbRunner, ProvisionError, SystemAdbRunner,
    MAX_SUPPORTED_API, MIN_SUPPORTED_API,
};
use std::env;
use std::process::ExitCode;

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

fn parse_flag_value(args: &[String], flag: &str) -> Result<Option<String>, ProvisionError> {
    let mut i = 0;
    while i < args.len() {
        if args[i] == flag {
            let val = args
                .get(i + 1)
                .ok_or_else(|| ProvisionError::InvalidArguments(format!("Missing value for {flag}")))?;
            return Ok(Some(val.clone()));
        }
        i += 1;
    }
    Ok(None)
}

fn run_cli(args: &[String]) -> Result<(), ProvisionError> {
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
            let runner = SystemAdbRunner::new();
            let ver = runner.run(&["version"])?;
            if let Some(first_line) = ver.stdout.lines().next() {
                println!("ADB: {first_line}");
            }
            let serial = parse_flag_value(&args[1..], "--serial")?;
            let report = inspect_device(&runner, serial.as_deref())?;
            println!("Device: {} {} ({})", report.manufacturer, report.model, report.serial);
            println!(
                "Android: {} (API {}) — {}",
                report.android_release,
                report.sdk_int,
                if report.api_supported { "SUPPORTED" } else { "UNSUPPORTED" }
            );
            println!(
                "Hisn Device Owner: {}",
                if report.is_hisn_device_owner { "ACTIVE" } else { "NOT ACTIVE" }
            );
            println!(
                "DISALLOW_SAFE_BOOT: {}",
                if report.safe_boot_disallowed { "ENFORCED" } else { "NOT ENFORCED" }
            );
            if report.sdk_int >= 35 {
                println!(
                    "DISALLOW_ADD_PRIVATE_PROFILE (API 35): {}",
                    if report.private_profile_disallowed { "ENFORCED" } else { "NOT ENFORCED" }
                );
            } else {
                println!(
                    "DISALLOW_ADD_MANAGED_PROFILE / USER (API 26-34): {}",
                    if report.managed_profile_or_user_disallowed { "ENFORCED" } else { "NOT ENFORCED" }
                );
            }
            Ok(())
        }
        "provision" => {
            let runner = SystemAdbRunner::new();
            let serial = parse_flag_value(&args[1..], "--serial")?;
            let apk = parse_flag_value(&args[1..], "--apk")?;
            let dry_run = args[1..].iter().any(|a| a == "--dry-run");
            let report = provision_device(&runner, serial.as_deref(), apk.as_deref(), dry_run)?;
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
            let runner = SystemAdbRunner::new();
            let serial = parse_flag_value(&args[1..], "--serial")?;
            let report = inspect_device(&runner, serial.as_deref())?;
            let isolation_ok = if report.sdk_int >= 35 {
                report.private_profile_disallowed
            } else {
                report.managed_profile_or_user_disallowed
            };
            if report.api_supported && report.is_hisn_device_owner && report.safe_boot_disallowed && isolation_ok {
                println!("PASS: Fortress Device Owner, Safe Boot lock, and profile isolation are active on {}.", report.serial);
                Ok(())
            } else {
                Err(ProvisionError::CommandFailed {
                    command: "verify".to_string(),
                    details: format!(
                        "api_supported={}, device_owner={}, safe_boot_locked={}, profile_isolation={}",
                        report.api_supported,
                        report.is_hisn_device_owner,
                        report.safe_boot_disallowed,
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
    match run_cli(&args) {
        Ok(()) => ExitCode::SUCCESS,
        Err(err) => {
            eprintln!("Error: {err}");
            ExitCode::FAILURE
        }
    }
}
