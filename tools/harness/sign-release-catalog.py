#!/usr/bin/env python3
"""Sign a release catalog after verifying the exact Android candidate artifacts and test records."""

import argparse
import base64
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from urllib.parse import urlsplit
import zipfile


def sha256(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def require(condition, message):
    if not condition:
        raise ValueError(message)


def find_status(log, key):
    values = re.findall(rf"^INSTRUMENTATION_STATUS: {key}=([^\n]+)$", log, re.MULTILINE)
    require(len(values) == 1, f"Expected one device evidence value for {key}")
    return values[0]


def device_evidence(logs, apk_digest, test_digest, runtime, expected_sdk):
    recorded = dict(reversed(row.split()) for row in (logs / "verified-sha256.txt").read_text().splitlines())
    for name, digest in (("target-apk", apk_digest), ("test-apk", test_digest),
                         ("runtime-payload", runtime["payloadSha256"])):
        require(recorded.get(name) == digest, f"Device suite verified a different {name}")
    device = dict(row.split("=", maxsplit=1) for row in (logs / "verified-device.txt").read_text().splitlines())
    sdk = int(device["sdk"])
    require(device.get("abi") == "arm64-v8a" and sdk >= 26 and (expected_sdk is None or sdk == expected_sdk),
            "Release spec does not match the tested device")
    expectations = {"HarnessShareGrantDeviceTest": 2, "HarnessSharedSessionDeviceTest": 5, "HarnessHostDeviceTest": 3}
    for name, count in expectations.items():
        result = (logs / (name + ".log")).read_text()
        require(re.search(rf"^OK \({count} tests\)$", result, re.MULTILINE), f"{name} did not pass all cases")
        require("FAILURES!!!" not in result, f"{name} logged a failure")
    host = (logs / "HarnessHostDeviceTest.log").read_text()
    require(find_status(host, "dshShell") == "Executed", "Confined DSH shell did not execute")
    require(find_status(host, "verifiedPayloadSha256") == runtime["payloadSha256"], "Wrong active runtime digest")
    require(find_status(host, "verifiedRuntimeVersion") == runtime["version"], "Wrong active runtime version")
    return sdk, host


def verified_release(spec, base, apk_analyzer, public_key, public_der, staging):
    apk = base / spec["apk"]
    bundle = base / spec["runtimeZip"]
    build = json.loads((base / spec["runtimeBuildInfo"]).read_text())
    apk_digest = sha256(apk)
    require(sha256(bundle) == build["bundleSha256"], "Runtime bundle does not match its build metadata")
    require(bundle.stat().st_size == build["bundleBytes"], "Runtime bundle size changed")
    with zipfile.ZipFile(bundle) as archive:
        require(archive.namelist() == ["runtime.zip", "runtime.sig"], "Unexpected signed runtime entries")
        staged_payload = staging / "payload.zip"
        staged_signature = staging / "payload.sig"
        with archive.open("runtime.zip") as payload, staged_payload.open("wb") as output:
            shutil.copyfileobj(payload, output, 1 << 20)
        staged_signature.write_bytes(archive.read("runtime.sig"))
    payload_digest = sha256(staged_payload)
    require(payload_digest == build["payloadSha256"], "Runtime payload does not match its build metadata")
    require(staged_signature.stat().st_size == 384, "Expected an RSA-3072 runtime signature")
    subprocess.run(["openssl", "dgst", "-sha256", "-verify", str(public_key),
                    "-signature", str(staged_signature), str(staged_payload)], check=True, stdout=subprocess.DEVNULL)
    staged_payload.unlink()
    encoded_key = base64.b64encode(public_der.read_bytes())
    with zipfile.ZipFile(apk) as archive:
        require(any(encoded_key in archive.read(name) for name in archive.namelist()
                    if re.fullmatch(r"classes[0-9]*\.dex", name)), "APK has a different runtime signature key")
    target = dict(version=build["runtimeVersion"], payloadSha256=payload_digest)
    test_digest = sha256(base / spec["testApk"])
    sdk, host = device_evidence(base / spec["deviceLogs"], apk_digest, test_digest, target, spec.get("verifiedAndroidSdk"))
    if spec.get("freshInstall", False):
        require(find_status(host, "initializedSignedRuntime") == "true", "Device did not verify a fresh runtime install")
    compatible = []
    for path in spec.get("migrationDeviceLogs", []):
        _, migration = device_evidence(base / path, apk_digest, test_digest, target, sdk)
        require(find_status(migration, "migratedExistingSchedule") == "true", "Migration did not recover an existing schedule")
        source = dict(version=find_status(migration, "migratedFromRuntimeVersion"),
                      payloadSha256=find_status(migration, "migratedFromPayloadSha256"))
        require(re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?", source["version"]), "Invalid source version")
        require(re.fullmatch(r"[a-f0-9]{64}", source["payloadSha256"]) and source != target, "Invalid source payload")
        require(source not in compatible, "Duplicate source migration evidence")
        compatible.append(source)
    package = subprocess.check_output([apk_analyzer, "manifest", "application-id", str(apk)], text=True).strip()
    require(package == "com.meixu6693.dshdeck.harness", "Unexpected app package")
    version = int(subprocess.check_output([apk_analyzer, "manifest", "version-code", str(apk)], text=True).strip())
    manifest_min = int(subprocess.check_output([apk_analyzer, "manifest", "min-sdk", str(apk)], text=True).strip())
    url = urlsplit(spec["bundleUrl"])
    require(url.scheme == "https" and url.netloc == "github.com" and not url.query and not url.fragment and
            url.path.startswith("/MeiXu6693/dsh-deck/releases/download/") and url.path.endswith(".zip"),
            "Runtime asset is outside the Harness release repository")
    require(build["channel"] in ("latest", "alpha"), "Invalid Harness channel")
    return dict(
        channel=build["channel"], runtimeVersion=build["runtimeVersion"], bundleUrl=spec["bundleUrl"],
        payloadSha256=payload_digest, bundleSha256=build["bundleSha256"], bundleBytes=build["bundleBytes"], apkSha256=apk_digest,
        apkVersionCode=version, abi="arm64-v8a", minSdk=max(manifest_min, sdk),
        freshInstall=spec.get("freshInstall", False), compatibleFrom=compatible,
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--spec", type=Path, required=True)
    parser.add_argument("--key", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--apkanalyzer", default="apkanalyzer")
    args = parser.parse_args()
    spec = json.loads(args.spec.read_text())
    require(isinstance(spec, list) and 0 < len(spec) <= 150, "Provide at least one verified release")
    with tempfile.TemporaryDirectory() as temp:
        staging = Path(temp)
        public_key = staging / "public.pem"
        public_der = staging / "public.der"
        subprocess.run(["openssl", "pkey", "-in", str(args.key), "-pubout", "-out", str(public_key)], check=True)
        subprocess.run(["openssl", "pkey", "-pubin", "-in", str(public_key),
                        "-outform", "DER", "-out", str(public_der)], check=True)
        entries = [verified_release(item, args.spec.parent, args.apkanalyzer, public_key, public_der, staging) for item in spec]
        catalog = staging / "catalog.json"
        signature = staging / "catalog.sig"
        catalog.write_text(json.dumps(dict(schema=2, entries=entries), separators=(",", ":")) + "\n")
        subprocess.run(["openssl", "dgst", "-sha256", "-sign", str(args.key), "-out", str(signature), str(catalog)], check=True)
        require(signature.stat().st_size == 384, "Expected an RSA-3072 catalog signing key")
        with zipfile.ZipFile(args.out, "w", zipfile.ZIP_DEFLATED) as archive:
            archive.write(catalog, catalog.name)
            archive.write(signature, signature.name)


if __name__ == "__main__":
    main()
