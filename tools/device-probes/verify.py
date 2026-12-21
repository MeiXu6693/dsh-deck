"""Run one explicitly requested, already installed Deck development suite."""
import argparse
import hashlib
from pathlib import Path
import re
import subprocess
import sys

APP = "com.meixu6693.dshdeck.dev"
TEST = APP + ".test"
RUNNER = TEST + "/androidx.test.runner.AndroidJUnitRunner"
SUITES = {
    "runtime": ("InstalledRuntimeDeviceTest", []),
    "sandbox": ("AndroidUseSandboxDeviceTest", ["-e", "cuaSandbox", "1"]),
}


def check_results(output, suite):
    """Android may exit zero for a crash, skip or failing test. Check every result."""
    started, completed = set(), set()
    status = {}
    for line in output.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, _, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            status[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = int(line.split()[-1])
            name = status.get("test")
            if code != 2:  # App-specific progress frames carry no test identity.
                if status.get("class") != suite or not name or code not in (0, 1):
                    raise ValueError("unexpected, failed or skipped test")
                if code == 1:
                    if name in started:
                        raise ValueError("duplicate test")
                    started.add(name)
                elif name in started and name not in completed:
                    completed.add(name)
                else:
                    raise ValueError("unexpected test result")
            status.clear()
    count = len(started)
    if (not count or completed != started or "INSTRUMENTATION_CODE: -1" not in output.splitlines()
            or not re.search(rf"(?m)^OK \({count} tests?\)$", output)):
        raise ValueError("incomplete instrumentation run")
    return sorted(completed)


def run(*args, timeout=45):
    return subprocess.run(args, check=True, capture_output=True, text=True, timeout=timeout).stdout.strip()


def check_apk(device, package, apk):
    signature = run("apksigner", "verify", "--print-certs", apk)
    signers = re.findall(r"(?m)^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$", signature)
    if not signers:
        raise ValueError(f"cannot verify {package} signing identity")
    remote = run(*device, "pm", "path", package).removeprefix("package:")
    if not re.fullmatch(r"/data/app/[A-Za-z0-9~_./+=-]+/base\.apk", remote):
        raise ValueError(f"expected a single installed APK for {package}")
    with apk.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    if run(*device, "sha256sum", remote).split()[:1] != [digest]:
        raise ValueError(f"installed {package} differs from supplied APK")
    print(package, digest)
    return sorted(signers)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("suite", choices=SUITES)
    parser.add_argument("app", type=Path)
    parser.add_argument("tests", type=Path)
    args = parser.parse_args()
    if not args.serial.strip():
        parser.error("specify one authorized device")
    device = ("adb", "-s", args.serial, "shell", "-n")
    if check_apk(device, APP, args.app) != check_apk(device, TEST, args.tests):
        raise ValueError("development and test signing identities differ")
    target = f"instrumentation:{RUNNER} (target={APP})"
    if target not in run(*device, "pm", "list", "instrumentation", APP).splitlines():
        raise ValueError("unexpected instrumentation target")
    name, flags = SUITES[args.suite]
    suite = "com.meixu6693.dshdeck.cap.sandbox." + name
    result = run(*device, "am", "instrument", "-w", "-r", "-e", "class", suite, *flags, RUNNER, timeout=1200)
    for method in check_results(result, suite):
        print("PASS", method)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        # Android and the runtime may return sensitive identifiers or paths.
        sys.exit(f"Device checks failed ({type(error).__name__}). Check the selected device, APKs and suite.")
